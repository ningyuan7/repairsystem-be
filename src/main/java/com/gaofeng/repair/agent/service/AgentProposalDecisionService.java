package com.gaofeng.repair.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.agent.api.dto.AgentDtos.DecideProposalRequest;
import com.gaofeng.repair.agent.api.dto.AgentDtos.DecideProposalResponse;
import com.gaofeng.repair.agent.config.AgentProperties;
import com.gaofeng.repair.agent.domain.*;
import com.gaofeng.repair.agent.mapper.AgentMapper;
import com.gaofeng.repair.common.RepairException;
import com.gaofeng.repair.ticket.api.dto.TicketDtos.Command;
import com.gaofeng.repair.ticket.api.dto.TicketDtos.CommandResult;
import com.gaofeng.repair.ticket.api.dto.TicketDtos.Priority;
import com.gaofeng.repair.ticket.api.dto.TicketDtos.ResolutionPlan;
import com.gaofeng.repair.ticket.domain.Ticket;
import com.gaofeng.repair.ticket.mapper.TicketMapper;
import com.gaofeng.repair.ticket.service.TicketService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 人工确认（HITL）决策服务：
 * 采纳时在同一事务内以当前用户身份调用现有审核/派单 Service，保证业务状态、事件、通知、审计与人工操作完全一致。
 */
@Service
@RequiredArgsConstructor
public class AgentProposalDecisionService {

    private final AgentProperties properties;
    private final AgentMapper agentMapper;
    private final RepairAccess repairAccess;
    private final TicketMapper ticketMapper;
    private final TicketService ticketService;
    private final PythonAgentClient pythonClient;
    private final AgentSseHub sseHub;
    private final ObjectMapper json;

    private final ExecutorService resumeExecutor = Executors.newVirtualThreadPerTaskExecutor();

    @Transactional
    public DecideProposalResponse decide(long actor, String proposalId, DecideProposalRequest request) {
        if (!properties.isEnabled()) {
            throw new RepairException(404, "AGENT_DISABLED", "AI 助手功能未启用");
        }
        repairAccess.active(actor);

        String decision = normalizeDecision(request == null ? null : request.decision());
        String reason = request == null || request.reason() == null || request.reason().isBlank()
                ? null
                : request.reason().strip();

        AgentProposal proposal = agentMapper.proposal(proposalId);
        if (proposal == null || proposal.isShadow()) {
            throw RepairException.missing();
        }
        AgentSession session = agentMapper.session(proposal.getSessionId());
        if (session == null || !Long.valueOf(actor).equals(session.getUserId())) {
            throw RepairException.missing();
        }

        // 幂等：一条建议只能被决策一次，重复提交直接返回已决策结果
        AgentDecision existing = agentMapper.decisionByProposal(proposalId);
        if (existing != null) {
            return new DecideProposalResponse(
                    existing.getProposalId(),
                    existing.getDecision(),
                    existing.getReason(),
                    existing.getDecidedAt(),
                    existing.getBusinessRef()
            );
        }

        // 会话已关闭或已过期时，建议不可采纳
        if (session.getStatus() == AgentSessionStatus.CLOSED || session.getStatus() == AgentSessionStatus.EXPIRED) {
            throw new RepairException(409, "SESSION_CLOSED", "会话已关闭，建议不可再执行");
        }

        // 30 分钟无操作过期：置 EXPIRED，绝不执行
        Instant now = Instant.now();
        if ("EXPIRED".equals(proposal.getStatus())
                || (proposal.getExpiresAt() != null && proposal.getExpiresAt().isBefore(now))) {
            agentMapper.updateProposalStatus(proposalId, "EXPIRED");
            throw new RepairException(409, "PROPOSAL_EXPIRED", "建议已过期，请重新生成");
        }

        String businessRef = null;
        if ("ACCEPT".equals(decision)) {
            businessRef = executeBusinessAction(actor, proposal);
        }

        AgentDecision record = new AgentDecision();
        record.setId(UUID.randomUUID().toString());
        record.setProposalId(proposalId);
        record.setDecidedBy(actor);
        record.setDecision(decision);
        record.setReason(reason);
        record.setDecidedAt(now);
        record.setBusinessRef(businessRef);

        try {
            agentMapper.insertDecision(record);
        } catch (DuplicateKeyException dup) {
            AgentDecision concurrent = agentMapper.decisionByProposal(proposalId);
            if (concurrent != null) {
                return new DecideProposalResponse(
                        concurrent.getProposalId(),
                        concurrent.getDecision(),
                        concurrent.getReason(),
                        concurrent.getDecidedAt(),
                        concurrent.getBusinessRef()
                );
            }
            throw dup;
        }

        agentMapper.updateProposalStatus(proposalId, "ACCEPT".equals(decision) ? "ACCEPTED" : "REJECTED");
        agentMapper.updateSessionStatus(session.getId(), AgentSessionStatus.ACTIVE.name());

        // 事务提交后再异步通知 Python 图恢复收尾并经 SSE 推送给前端，避免回滚后误恢复
        String traceId = session.getTraceId() != null ? session.getTraceId() : UUID.randomUUID().toString();
        Runnable dispatchResume = () -> resumeExecutor.submit(
                () -> resumePythonGraph(session.getId(), traceId, proposalId, decision, reason)
        );
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatchResume.run();
                }
            });
        } else {
            dispatchResume.run();
        }

        return new DecideProposalResponse(proposalId, decision, reason, now, businessRef);
    }

    private String executeBusinessAction(long actor, AgentProposal proposal) {
        JsonNode payload = parsePayload(proposal.getPayloadJson());
        JsonNode rec = payload.path("recommendation");

        return switch (proposal.getKind()) {
            case "REVIEW" -> {
                Ticket ticket = ticketMapper.ticket(proposal.getTicketId());
                if (ticket == null) {
                    throw RepairException.missing();
                }
                ResolutionPlan plan = parsePlan(rec.path("plan").asText(""));
                boolean needProc = rec.has("needProcurement")
                        ? rec.path("needProcurement").asBoolean()
                        : plan != ResolutionPlan.REPAIR;
                Priority priority = parsePriority(rec.path("priority").asText(ticket.getPriority()));

                Command cmd = new Command(
                        ticket.getVersion(),
                        null,
                        "采纳 AI 审核建议（proposal=" + proposal.getId() + "）",
                        needProc,
                        plan,
                        priority,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null
                );
                CommandResult res = ticketService.command(actor, ticket.getId(), "approve", cmd);
                yield res.ticketNo() + ":v" + res.version();
            }
            case "DISPATCH" -> {
                Ticket ticket = ticketMapper.ticket(proposal.getTicketId());
                if (ticket == null) {
                    throw RepairException.missing();
                }
                String engineerId = rec.path("engineerId").isMissingNode() || rec.path("engineerId").isNull()
                        ? null
                        : rec.path("engineerId").asText("").strip();
                if (engineerId == null || engineerId.isEmpty()) {
                    throw RepairException.invalid("该派单建议未指定具体工程师，请在原表单手动派单");
                }
                Command cmd = new Command(
                        ticket.getVersion(),
                        null,
                        "采纳 AI 派单建议（proposal=" + proposal.getId() + "）",
                        null,
                        null,
                        null,
                        engineerId,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null
                );
                CommandResult res = ticketService.command(actor, ticket.getId(), "assign", cmd);
                yield res.ticketNo() + ":v" + res.version();
            }
            case "LOGISTICS_EXCEPTION", "AFTER_SALES" ->
                    proposal.getKind() + ":" + proposal.getTicketId();
            default -> throw RepairException.invalid("不支持的建议类型: " + proposal.getKind());
        };
    }

    private void resumePythonGraph(String sessionId, String traceId, String proposalId, String decision, String reason) {
        StringBuilder reply = new StringBuilder();
        pythonClient.streamResume(sessionId, traceId, proposalId, decision, reason, (eventType, data) -> {
            if ("token".equals(eventType) && data.has("text")) {
                reply.append(data.path("text").asText(""));
            }
            sseHub.publish(sessionId, eventType, data);
        });
        if (!reply.isEmpty()) {
            try {
                Integer maxSeq = agentMapper.maxMessageSeq(sessionId);
                AgentMessage msg = new AgentMessage();
                msg.setId(UUID.randomUUID().toString());
                msg.setSessionId(sessionId);
                msg.setSeq((maxSeq == null ? 0 : maxSeq) + 1);
                msg.setRole("ASSISTANT");
                msg.setContent(reply.toString());
                agentMapper.insertMessage(msg);
            } catch (Exception ignored) {
            }
        }
    }

    private JsonNode parsePayload(String raw) {
        try {
            return raw == null || raw.isBlank() ? json.createObjectNode() : json.readTree(raw);
        } catch (Exception ex) {
            throw RepairException.invalid("建议内容格式异常");
        }
    }

    private static String normalizeDecision(String raw) {
        if (raw == null) {
            throw RepairException.invalid("decision 必须为 ACCEPT 或 REJECT");
        }
        String norm = raw.strip().toUpperCase(Locale.ROOT);
        if (!"ACCEPT".equals(norm) && !"REJECT".equals(norm)) {
            throw RepairException.invalid("decision 必须为 ACCEPT 或 REJECT");
        }
        return norm;
    }

    private static ResolutionPlan parsePlan(String raw) {
        try {
            return ResolutionPlan.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (Exception ex) {
            throw RepairException.invalid("建议中的处理方案非法: " + raw);
        }
    }

    private static Priority parsePriority(String raw) {
        try {
            return raw == null || raw.isBlank() ? Priority.NORMAL : Priority.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (Exception ex) {
            return Priority.NORMAL;
        }
    }
}
