package com.gaofeng.repair.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gaofeng.common.ratelimit.RedisRateLimiter;
import com.gaofeng.repair.access.domain.Member;
import com.gaofeng.repair.access.domain.Role;
import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.agent.api.dto.AgentDtos.DecideProposalRequest;
import com.gaofeng.repair.agent.config.AgentProperties;
import com.gaofeng.repair.agent.domain.AgentProposal;
import com.gaofeng.repair.agent.domain.AgentSession;
import com.gaofeng.repair.agent.domain.AgentSessionStatus;
import com.gaofeng.repair.agent.mapper.AgentMapper;
import com.gaofeng.repair.agent.service.*;
import com.gaofeng.repair.common.RepairException;
import com.gaofeng.repair.ticket.mapper.TicketMapper;
import com.gaofeng.repair.ticket.service.TicketAccess;
import com.gaofeng.repair.ticket.service.TicketService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Map;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 第 8 步（C2）影子模式验证：
 * 1. shadow=true 时建议落库并标记 shadow=true；
 * 2. 不向前端 SSE 推送 proposal 或 awaiting_decision，也不把会话置为 AWAITING_DECISION；
 * 3. 影子建议不允许被人工决策接口采纳，也不计入正式采纳率。
 */
class AgentShadowModeTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void shadowTurnShouldPersistShadowProposalWithoutPushingOrInterrupting() throws Exception {
        AgentProperties props = new AgentProperties();
        props.setEnabled(true);
        props.setShadow(true);

        AgentMapper agentMapper = mock(AgentMapper.class);
        RepairAccess repairAccess = mock(RepairAccess.class);
        TicketAccess ticketAccess = mock(TicketAccess.class);
        AgentTokenService tokenService = new AgentTokenService("shadow-test-secret", 300);
        AgentSseHub sseHub = mock(AgentSseHub.class);
        PythonAgentClient pythonClient = mock(PythonAgentClient.class);
        RedisRateLimiter rateLimiter = mock(RedisRateLimiter.class);

        AgentSessionService sessionService = new AgentSessionService(
                props, agentMapper, repairAccess, ticketAccess, tokenService, sseHub, pythonClient, rateLimiter, json
        );

        AgentSession session = new AgentSession();
        session.setId("sess-shadow-1");
        session.setUserId(1L);
        session.setTicketId(100L);
        session.setStatus(AgentSessionStatus.ACTIVE);
        session.setTraceId("trace-shadow");

        Member hq = new Member();
        hq.setUserId(1L);
        hq.setRole(Role.HQ_ADMIN);
        hq.setStatus("ACTIVE");

        JsonNode proposalNode = json.valueToTree(Map.of(
                "proposal_id", "prop-shadow-1",
                "kind", "REVIEW",
                "ticket_id", "100",
                "summary", "影子审核建议",
                "confidence", "MEDIUM",
                "expires_at", Instant.now().plusSeconds(1800).toString()
        ));
        JsonNode awaitingNode = json.valueToTree(Map.of("proposal_id", "prop-shadow-1"));
        JsonNode doneNode = json.valueToTree(Map.of("seq", 3, "finish_reason", "stop"));

        doAnswer(inv -> {
            @SuppressWarnings("unchecked")
            BiConsumer<String, JsonNode> onEvent = inv.getArgument(9);
            onEvent.accept("proposal", proposalNode);
            onEvent.accept("awaiting_decision", awaitingNode);
            onEvent.accept("done", doneNode);
            return null;
        }).when(pythonClient).streamMessage(
                eq("sess-shadow-1"), anyString(), anyString(), eq(1L), eq(Role.HQ_ADMIN),
                eq(100L), anyString(), anyString(), eq(true), any()
        );

        sessionService.executePythonTurn(session, hq, "trace-shadow", "msg-1", "生成审核建议", "tok", true);

        // 1. 建议落库且 shadow=true
        ArgumentCaptor<AgentProposal> propCap = ArgumentCaptor.forClass(AgentProposal.class);
        verify(agentMapper).insertProposal(propCap.capture());
        assertTrue(propCap.getValue().isShadow());
        assertEquals("prop-shadow-1", propCap.getValue().getId());

        // 2. 不向 SSE 推送 proposal / awaiting_decision，也不中断会话
        verify(sseHub, never()).publish(eq("sess-shadow-1"), eq("proposal"), any());
        verify(sseHub, never()).publish(eq("sess-shadow-1"), eq("awaiting_decision"), any());
        verify(sseHub).publish(eq("sess-shadow-1"), eq("done"), any());
        verify(agentMapper, never()).updateSessionStatus(eq("sess-shadow-1"), eq("AWAITING_DECISION"));
    }

    @Test
    void shadowProposalShouldNotBeAcceptableViaDecisionEndpoint() {
        AgentProperties props = new AgentProperties();
        props.setEnabled(true);

        AgentMapper agentMapper = mock(AgentMapper.class);
        RepairAccess repairAccess = mock(RepairAccess.class);
        TicketMapper ticketMapper = mock(TicketMapper.class);
        TicketService ticketService = mock(TicketService.class);
        PythonAgentClient pythonClient = mock(PythonAgentClient.class);
        AgentSseHub sseHub = mock(AgentSseHub.class);

        AgentProposalDecisionService decisionService = new AgentProposalDecisionService(
                props, agentMapper, repairAccess, ticketMapper, ticketService, pythonClient, sseHub, json
        );

        AgentProposal shadowProposal = new AgentProposal();
        shadowProposal.setId("prop-shadow-only");
        shadowProposal.setSessionId("sess-shadow-2");
        shadowProposal.setTicketId(100L);
        shadowProposal.setKind("REVIEW");
        shadowProposal.setStatus("PENDING");
        shadowProposal.setShadow(true);
        shadowProposal.setExpiresAt(Instant.now().plusSeconds(1200));

        AgentSession session = new AgentSession();
        session.setId("sess-shadow-2");
        session.setUserId(1L);
        session.setStatus(AgentSessionStatus.ACTIVE);

        when(agentMapper.proposal("prop-shadow-only")).thenReturn(shadowProposal);
        when(agentMapper.session("sess-shadow-2")).thenReturn(session);

        RepairException ex = assertThrows(RepairException.class,
                () -> decisionService.decide(1L, "prop-shadow-only", new DecideProposalRequest("ACCEPT", null)));
        assertEquals("NOT_FOUND", ex.getCode());
        verify(ticketService, never()).command(anyLong(), anyLong(), anyString(), any());
    }
}
