package com.gaofeng.repair.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gaofeng.common.ratelimit.RedisRateLimiter;
import com.gaofeng.repair.access.domain.Member;
import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.agent.api.dto.AgentDtos.*;
import com.gaofeng.repair.agent.config.AgentProperties;
import com.gaofeng.repair.agent.domain.*;
import com.gaofeng.repair.agent.mapper.AgentMapper;
import com.gaofeng.repair.common.RepairException;
import com.gaofeng.repair.ticket.service.TicketAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Agent 会话管理、消息异步分发、限流与断流控制。
 */
@Service
@RequiredArgsConstructor
public class AgentSessionService {

    private final AgentProperties properties;
    private final AgentMapper mapper;
    private final RepairAccess access;
    private final TicketAccess ticketAccess;
    private final AgentTokenService tokenService;
    private final AgentSseHub sseHub;
    private final PythonAgentClient pythonClient;
    private final RedisRateLimiter rateLimiter;
    private final ObjectMapper json;

    private final ExecutorService streamExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public void requireEnabled() {
        if (!properties.isEnabled()) {
            throw new RepairException(404, "AGENT_DISABLED", "AI 助手功能未启用");
        }
    }

    @Transactional
    public AgentSessionResponse createSession(long actor, CreateSessionRequest req) {
        requireEnabled();
        access.active(actor);
        Long ticketId = req == null ? null : req.ticketId();
        if (ticketId != null) {
            ticketAccess.visible(actor, ticketId);
        }
        AgentSession session = new AgentSession();
        session.setId(UUID.randomUUID().toString());
        session.setUserId(actor);
        session.setTicketId(ticketId);
        session.setStatus(AgentSessionStatus.ACTIVE);
        session.setTraceId(UUID.randomUUID().toString());
        session.setCreatedAt(Instant.now());
        session.setLastActiveAt(Instant.now());
        mapper.insertSession(session);
        return toSessionResponse(session);
    }

    @Transactional(readOnly = true)
    public AgentSessionDetailResponse getSession(long actor, String sessionId) {
        requireEnabled();
        AgentSession session = requireOwnedSession(actor, sessionId);
        List<AgentMessageView> messages = mapper.messages(sessionId).stream()
                .map(m -> new AgentMessageView(m.getId(), m.getSeq(), m.getRole(), m.getContent(), m.getCreatedAt()))
                .toList();
        List<AgentProposalView> proposals = mapper.proposalsForSession(sessionId).stream()
                .map(p -> new AgentProposalView(p.getId(), p.getKind(), p.getTicketId(), p.getConfidence(), p.getStatus(), p.getExpiresAt(), parseJson(p.getPayloadJson())))
                .toList();
        return new AgentSessionDetailResponse(toSessionResponse(session), messages, proposals);
    }

    public SseEmitter subscribeEvents(long actor, String sessionId, String lastEventId) {
        requireEnabled();
        AgentSession session = requireOwnedSession(actor, sessionId);
        if (session.getStatus() == AgentSessionStatus.CLOSED) {
            throw new RepairException(409, "SESSION_CLOSED", "会话已关闭");
        }
        return sseHub.subscribe(sessionId, lastEventId);
    }

    @Transactional
    public MessageAcceptedResponse sendMessage(long actor, String sessionId, SendMessageRequest req) {
        requireEnabled();
        Member member = access.active(actor);
        AgentSession session = requireOwnedSession(actor, sessionId);
        if (session.getStatus() == AgentSessionStatus.CLOSED || session.getStatus() == AgentSessionStatus.EXPIRED) {
            throw new RepairException(409, "SESSION_CLOSED", "会话已关闭，请新建会话");
        }

        // 参照 OCR 复用现有 RedisRateLimiter：每账号每分钟 5 次、每日 100 次
        rateLimiter.check("repair-agent-minute", Long.toString(actor), properties.getPerMinuteLimit(), Duration.ofMinutes(1));
        rateLimiter.check("repair-agent-day", Long.toString(actor), properties.getDailyLimit(), Duration.ofDays(1));

        Integer currentMax = mapper.maxMessageSeq(sessionId);
        int nextSeq = (currentMax == null ? 0 : currentMax) + 1;
        String messageId = UUID.randomUUID().toString();
        String traceId = UUID.randomUUID().toString();

        AgentMessage userMsg = new AgentMessage();
        userMsg.setId(messageId);
        userMsg.setSessionId(sessionId);
        userMsg.setSeq(nextSeq);
        userMsg.setRole("USER");
        userMsg.setContent(req.content().strip());
        mapper.insertMessage(userMsg);
        mapper.touchSession(sessionId);

        String agentToken = tokenService.issue(sessionId, actor, member.getRole(), null);
        boolean shadow = properties.isShadow();
        String trimmedContent = req.content().strip();

        Runnable dispatch = () -> streamExecutor.submit(
                () -> executePythonTurn(session, member, traceId, messageId, trimmedContent, agentToken, shadow)
        );
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch.run();
                }
            });
        } else {
            dispatch.run();
        }
        return new MessageAcceptedResponse(messageId, traceId);
    }

    @Transactional
    public void closeSession(long actor, String sessionId) {
        requireEnabled();
        AgentSession session = requireOwnedSession(actor, sessionId);
        mapper.updateSessionStatus(sessionId, AgentSessionStatus.CLOSED.name());
        sseHub.disconnectSession(sessionId);
        pythonClient.cancel(sessionId, session.getTraceId());
    }

    public void executePythonTurn(
            AgentSession session,
            Member member,
            String traceId,
            String messageId,
            String content,
            String agentToken,
            boolean shadow
    ) {
        StringBuilder assistantReply = new StringBuilder();
        pythonClient.streamMessage(
                session.getId(),
                traceId,
                messageId,
                member.getUserId(),
                member.getRole(),
                session.getTicketId(),
                content,
                agentToken,
                shadow,
                (eventType, data) -> {
                    if ("token".equals(eventType) && data.has("text")) {
                        assistantReply.append(data.path("text").asText(""));
                    }
                    if ("proposal".equals(eventType)) {
                        persistProposal(session.getId(), data, shadow);
                        if (shadow) {
                            // 影子模式只落库，不展示、不中断、不通知
                            return;
                        }
                    }
                    if ("awaiting_decision".equals(eventType)) {
                        if (shadow) {
                            return;
                        }
                        mapper.updateSessionStatus(session.getId(), AgentSessionStatus.AWAITING_DECISION.name());
                    }
                    sseHub.publish(session.getId(), eventType, data);
                }
        );

        if (!assistantReply.isEmpty()) {
            Integer maxSeq = mapper.maxMessageSeq(session.getId());
            AgentMessage replyMsg = new AgentMessage();
            replyMsg.setId(UUID.randomUUID().toString());
            replyMsg.setSessionId(session.getId());
            replyMsg.setSeq((maxSeq == null ? 0 : maxSeq) + 1);
            replyMsg.setRole("ASSISTANT");
            replyMsg.setContent(assistantReply.toString());
            mapper.insertMessage(replyMsg);
        }
    }

    private void persistProposal(String sessionId, com.fasterxml.jackson.databind.JsonNode data, boolean shadow) {
        try {
            AgentProposal proposal = new AgentProposal();
            proposal.setId(data.path("proposal_id").asText(UUID.randomUUID().toString()));
            proposal.setSessionId(sessionId);
            proposal.setTicketId(Long.parseLong(data.path("ticket_id").asText("0")));
            proposal.setKind(data.path("kind").asText("REVIEW"));
            proposal.setPayloadJson(json.writeValueAsString(data));
            proposal.setConfidence(data.path("confidence").asText("LOW"));
            proposal.setStatus("PENDING");
            proposal.setShadow(shadow);
            String expStr = data.path("expires_at").asText("");
            proposal.setExpiresAt(expStr.isBlank() ? Instant.now().plus(Duration.ofMinutes(30)) : Instant.parse(expStr));
            mapper.insertProposal(proposal);
        } catch (Exception ignored) {
        }
    }

    private AgentSession requireOwnedSession(long actor, String sessionId) {
        access.active(actor);
        AgentSession session = mapper.session(sessionId);
        if (session == null || !Long.valueOf(actor).equals(session.getUserId())) {
            throw RepairException.missing();
        }
        return session;
    }

    private AgentSessionResponse toSessionResponse(AgentSession s) {
        return new AgentSessionResponse(s.getId(), s.getTicketId(), s.getStatus().name(), s.getTraceId(), s.getCreatedAt(), s.getLastActiveAt());
    }

    private Object parseJson(String raw) {
        try {
            return raw == null ? Map.of() : json.readTree(raw);
        } catch (Exception ex) {
            return Map.of();
        }
    }
}
