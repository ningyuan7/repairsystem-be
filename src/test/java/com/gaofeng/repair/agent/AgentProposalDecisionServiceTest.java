package com.gaofeng.repair.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gaofeng.repair.access.domain.Member;
import com.gaofeng.repair.access.domain.Role;
import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.agent.api.dto.AgentDtos.DecideProposalRequest;
import com.gaofeng.repair.agent.api.dto.AgentDtos.DecideProposalResponse;
import com.gaofeng.repair.agent.config.AgentProperties;
import com.gaofeng.repair.agent.domain.*;
import com.gaofeng.repair.agent.mapper.AgentMapper;
import com.gaofeng.repair.agent.service.AgentProposalDecisionService;
import com.gaofeng.repair.agent.service.AgentSseHub;
import com.gaofeng.repair.agent.service.PythonAgentClient;
import com.gaofeng.repair.common.RepairException;
import com.gaofeng.repair.ticket.api.dto.TicketDtos.Command;
import com.gaofeng.repair.ticket.api.dto.TicketDtos.CommandResult;
import com.gaofeng.repair.ticket.api.dto.TicketDtos.ResolutionPlan;
import com.gaofeng.repair.ticket.domain.Ticket;
import com.gaofeng.repair.ticket.domain.TicketStatus;
import com.gaofeng.repair.ticket.mapper.TicketMapper;
import com.gaofeng.repair.ticket.service.TicketService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 验证第 4 步（B2）人工确认（HITL）：同事务执行现有业务 Service、幂等、过期、会话关闭与前置条件校验。
 */
class AgentProposalDecisionServiceTest {

    private AgentProperties properties;
    private AgentMapper agentMapper;
    private RepairAccess repairAccess;
    private TicketMapper ticketMapper;
    private TicketService ticketService;
    private PythonAgentClient pythonClient;
    private AgentSseHub sseHub;
    private AgentProposalDecisionService service;
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void setUp() {
        properties = new AgentProperties();
        properties.setEnabled(true);
        agentMapper = mock(AgentMapper.class);
        repairAccess = mock(RepairAccess.class);
        ticketMapper = mock(TicketMapper.class);
        ticketService = mock(TicketService.class);
        pythonClient = mock(PythonAgentClient.class);
        sseHub = mock(AgentSseHub.class);
        service = new AgentProposalDecisionService(
                properties,
                agentMapper,
                repairAccess,
                ticketMapper,
                ticketService,
                pythonClient,
                sseHub,
                json
        );
    }

    @Test
    void acceptReviewProposalShouldInvokeTicketApproveAndRecordDecision() throws Exception {
        stubHqMember(1L);
        AgentSession session = session("sess-1", 1L, AgentSessionStatus.AWAITING_DECISION);
        AgentProposal proposal = proposal(
                "prop-rev-1", "sess-1", 100L, "REVIEW", "PENDING",
                Instant.now().plusSeconds(1200),
                Map.of(
                        "proposal_id", "prop-rev-1",
                        "kind", "REVIEW",
                        "ticket_id", "100",
                        "summary", "建议配件维修",
                        "recommendation", Map.of("needProcurement", true, "plan", "PART_REPAIR", "priority", "URGENT")
                )
        );
        Ticket ticket = ticket(100L, "WX100", TicketStatus.SUBMITTED, 3, "NORMAL");

        when(agentMapper.proposal("prop-rev-1")).thenReturn(proposal);
        when(agentMapper.session("sess-1")).thenReturn(session);
        when(agentMapper.decisionByProposal("prop-rev-1")).thenReturn(null);
        when(ticketMapper.ticket(100L)).thenReturn(ticket);
        when(ticketService.command(eq(1L), eq(100L), eq("approve"), any(Command.class)))
                .thenReturn(new CommandResult(100L, "WX100", TicketStatus.WAITING_PROCUREMENT, 4));

        DecideProposalResponse resp = service.decide(1L, "prop-rev-1", new DecideProposalRequest("ACCEPT", null));

        assertEquals("prop-rev-1", resp.proposalId());
        assertEquals("ACCEPT", resp.decision());
        assertEquals("WX100:v4", resp.businessRef());

        ArgumentCaptor<Command> cmdCap = ArgumentCaptor.forClass(Command.class);
        verify(ticketService).command(eq(1L), eq(100L), eq("approve"), cmdCap.capture());
        assertEquals(3, cmdCap.getValue().expectedVersion());
        assertEquals(true, cmdCap.getValue().procurementRequired());
        assertEquals(ResolutionPlan.PART_REPAIR, cmdCap.getValue().resolutionPlan());
        verify(agentMapper).insertDecision(any(AgentDecision.class));
        verify(agentMapper).updateProposalStatus("prop-rev-1", "ACCEPTED");
        verify(agentMapper).updateSessionStatus("sess-1", "ACTIVE");
    }

    @Test
    void acceptDispatchProposalShouldInvokeTicketAssign() throws Exception {
        stubHqMember(1L);
        AgentSession session = session("sess-2", 1L, AgentSessionStatus.AWAITING_DECISION);
        AgentProposal proposal = proposal(
                "prop-dsp-1", "sess-2", 101L, "DISPATCH", "PENDING",
                Instant.now().plusSeconds(1200),
                Map.of(
                        "proposal_id", "prop-dsp-1",
                        "kind", "DISPATCH",
                        "ticket_id", "101",
                        "summary", "建议派给工程师 22",
                        "recommendation", Map.of("engineerId", 22)
                )
        );
        Ticket ticket = ticket(101L, "WX101", TicketStatus.READY_FOR_DISPATCH, 5, "NORMAL");

        when(agentMapper.proposal("prop-dsp-1")).thenReturn(proposal);
        when(agentMapper.session("sess-2")).thenReturn(session);
        when(agentMapper.decisionByProposal("prop-dsp-1")).thenReturn(null);
        when(ticketMapper.ticket(101L)).thenReturn(ticket);
        when(ticketService.command(eq(1L), eq(101L), eq("assign"), any(Command.class)))
                .thenReturn(new CommandResult(101L, "WX101", TicketStatus.ASSIGNED, 6));

        DecideProposalResponse resp = service.decide(1L, "prop-dsp-1", new DecideProposalRequest("ACCEPT", null));

        assertEquals("WX101:v6", resp.businessRef());
        ArgumentCaptor<Command> cmdCap = ArgumentCaptor.forClass(Command.class);
        verify(ticketService).command(eq(1L), eq(101L), eq("assign"), cmdCap.capture());
        assertEquals("22", cmdCap.getValue().engineerId());
    }

    @Test
    void rejectProposalShouldRecordReasonAndNotMutateTicket() throws Exception {
        stubHqMember(1L);
        AgentSession session = session("sess-3", 1L, AgentSessionStatus.AWAITING_DECISION);
        AgentProposal proposal = proposal(
                "prop-rej-1", "sess-3", 102L, "REVIEW", "PENDING",
                Instant.now().plusSeconds(1200),
                Map.of("proposal_id", "prop-rej-1", "recommendation", Map.of("plan", "REPAIR"))
        );

        when(agentMapper.proposal("prop-rej-1")).thenReturn(proposal);
        when(agentMapper.session("sess-3")).thenReturn(session);
        when(agentMapper.decisionByProposal("prop-rej-1")).thenReturn(null);

        DecideProposalResponse resp = service.decide(1L, "prop-rej-1", new DecideProposalRequest("REJECT", "现场情况需要改派"));

        assertEquals("REJECT", resp.decision());
        assertEquals("现场情况需要改派", resp.reason());
        assertNull(resp.businessRef());
        verify(ticketService, never()).command(anyLong(), anyLong(), anyString(), any());
        verify(agentMapper).updateProposalStatus("prop-rej-1", "REJECTED");
    }

    @Test
    void duplicateDecisionShouldReturnExistingResultIdempotently() throws Exception {
        stubHqMember(1L);
        AgentSession session = session("sess-4", 1L, AgentSessionStatus.ACTIVE);
        AgentProposal proposal = proposal(
                "prop-dup-1", "sess-4", 103L, "REVIEW", "ACCEPTED",
                Instant.now().plusSeconds(1200),
                Map.of("proposal_id", "prop-dup-1")
        );
        AgentDecision existing = new AgentDecision();
        existing.setId("dec-1");
        existing.setProposalId("prop-dup-1");
        existing.setDecidedBy(1L);
        existing.setDecision("ACCEPT");
        existing.setDecidedAt(Instant.parse("2026-12-20T08:00:00Z"));
        existing.setBusinessRef("WX103:v2");

        when(agentMapper.proposal("prop-dup-1")).thenReturn(proposal);
        when(agentMapper.session("sess-4")).thenReturn(session);
        when(agentMapper.decisionByProposal("prop-dup-1")).thenReturn(existing);

        DecideProposalResponse resp = service.decide(1L, "prop-dup-1", new DecideProposalRequest("ACCEPT", null));

        assertEquals("ACCEPT", resp.decision());
        assertEquals("WX103:v2", resp.businessRef());
        verify(ticketService, never()).command(anyLong(), anyLong(), anyString(), any());
        verify(agentMapper, never()).insertDecision(any());
    }

    @Test
    void expiredProposalShouldNotExecuteAndShouldMarkExpired() throws Exception {
        stubHqMember(1L);
        AgentSession session = session("sess-5", 1L, AgentSessionStatus.AWAITING_DECISION);
        AgentProposal proposal = proposal(
                "prop-exp-1", "sess-5", 104L, "REVIEW", "PENDING",
                Instant.now().minusSeconds(60),
                Map.of("proposal_id", "prop-exp-1")
        );

        when(agentMapper.proposal("prop-exp-1")).thenReturn(proposal);
        when(agentMapper.session("sess-5")).thenReturn(session);
        when(agentMapper.decisionByProposal("prop-exp-1")).thenReturn(null);

        RepairException ex = assertThrows(RepairException.class,
                () -> service.decide(1L, "prop-exp-1", new DecideProposalRequest("ACCEPT", null)));
        assertEquals("PROPOSAL_EXPIRED", ex.getCode());
        verify(agentMapper).updateProposalStatus("prop-exp-1", "EXPIRED");
        verify(ticketService, never()).command(anyLong(), anyLong(), anyString(), any());
    }

    @Test
    void closedSessionShouldRefuseProposalAcceptance() throws Exception {
        stubHqMember(1L);
        AgentSession session = session("sess-6", 1L, AgentSessionStatus.CLOSED);
        AgentProposal proposal = proposal(
                "prop-cls-1", "sess-6", 105L, "REVIEW", "PENDING",
                Instant.now().plusSeconds(1200),
                Map.of("proposal_id", "prop-cls-1")
        );

        when(agentMapper.proposal("prop-cls-1")).thenReturn(proposal);
        when(agentMapper.session("sess-6")).thenReturn(session);
        when(agentMapper.decisionByProposal("prop-cls-1")).thenReturn(null);

        RepairException ex = assertThrows(RepairException.class,
                () -> service.decide(1L, "prop-cls-1", new DecideProposalRequest("ACCEPT", null)));
        assertEquals("SESSION_CLOSED", ex.getCode());
        verify(ticketService, never()).command(anyLong(), anyLong(), anyString(), any());
    }

    @Test
    void preconditionChangedDuringWaitShouldPropagateBusinessError() throws Exception {
        stubHqMember(1L);
        AgentSession session = session("sess-7", 1L, AgentSessionStatus.AWAITING_DECISION);
        AgentProposal proposal = proposal(
                "prop-pre-1", "sess-7", 106L, "REVIEW", "PENDING",
                Instant.now().plusSeconds(1200),
                Map.of("proposal_id", "prop-pre-1", "recommendation", Map.of("needProcurement", false, "plan", "REPAIR"))
        );
        Ticket ticket = ticket(106L, "WX106", TicketStatus.ASSIGNED, 7, "NORMAL");

        when(agentMapper.proposal("prop-pre-1")).thenReturn(proposal);
        when(agentMapper.session("sess-7")).thenReturn(session);
        when(agentMapper.decisionByProposal("prop-pre-1")).thenReturn(null);
        when(ticketMapper.ticket(106L)).thenReturn(ticket);
        when(ticketService.command(eq(1L), eq(106L), eq("approve"), any(Command.class)))
                .thenThrow(new RepairException(409, "INVALID_TRANSITION", "当前工单状态不允许此操作"));

        RepairException ex = assertThrows(RepairException.class,
                () -> service.decide(1L, "prop-pre-1", new DecideProposalRequest("ACCEPT", null)));
        assertEquals("INVALID_TRANSITION", ex.getCode());
        verify(agentMapper, never()).insertDecision(any());
    }

    private void stubHqMember(long userId) {
        Member m = new Member();
        m.setUserId(userId);
        m.setRole(Role.HQ_ADMIN);
        m.setStatus("ACTIVE");
        when(repairAccess.active(userId)).thenReturn(m);
    }

    private AgentSession session(String id, long userId, AgentSessionStatus status) {
        AgentSession s = new AgentSession();
        s.setId(id);
        s.setUserId(userId);
        s.setStatus(status);
        s.setTraceId("trace-" + id);
        return s;
    }

    private AgentProposal proposal(
            String id, String sessionId, long ticketId, String kind, String status,
            Instant expiresAt, Map<String, Object> payload
    ) throws Exception {
        AgentProposal p = new AgentProposal();
        p.setId(id);
        p.setSessionId(sessionId);
        p.setTicketId(ticketId);
        p.setKind(kind);
        p.setStatus(status);
        p.setConfidence("MEDIUM");
        p.setExpiresAt(expiresAt);
        p.setPayloadJson(json.writeValueAsString(payload));
        return p;
    }

    private Ticket ticket(long id, String no, TicketStatus status, int version, String priority) {
        Ticket t = new Ticket();
        t.setId(id);
        t.setTicketNo(no);
        t.setStatus(status);
        t.setVersion(version);
        t.setPriority(priority);
        return t;
    }
}
