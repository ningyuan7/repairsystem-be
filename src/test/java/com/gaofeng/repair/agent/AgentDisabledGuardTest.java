package com.gaofeng.repair.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gaofeng.common.ratelimit.RedisRateLimiter;
import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.agent.api.AgentInternalToolController;
import com.gaofeng.repair.agent.api.dto.AgentDtos.*;
import com.gaofeng.repair.agent.config.AgentProperties;
import com.gaofeng.repair.agent.mapper.AgentMapper;
import com.gaofeng.repair.agent.service.*;
import com.gaofeng.repair.common.RepairException;
import com.gaofeng.repair.ticket.mapper.TicketMapper;
import com.gaofeng.repair.ticket.service.TicketAccess;
import com.gaofeng.repair.ticket.service.TicketService;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 验证默认开关 REPAIR_AGENT_ENABLED=false 时，Agent 业务接口与内部工具网关均直接拒绝，
 * 且不触发任何原有业务表查询或限流/下游调用，保证对原系统零影响。
 */
class AgentDisabledGuardTest {

    @Test
    void agentPropertiesDisabledByDefault() {
        AgentProperties props = new AgentProperties();
        assertThat(props.isEnabled()).isFalse();
        assertThat(props.isShadow()).isFalse();
    }

    @Test
    void sessionAndDecisionAndInternalToolsRejectWhenDisabledWithoutTouchingDependencies() {
        AgentProperties props = new AgentProperties(); // enabled=false by default
        AgentMapper agentMapper = mock(AgentMapper.class);
        RepairAccess repairAccess = mock(RepairAccess.class);
        TicketAccess ticketAccess = mock(TicketAccess.class);
        AgentTokenService tokenService = mock(AgentTokenService.class);
        AgentSseHub sseHub = mock(AgentSseHub.class);
        PythonAgentClient pythonClient = mock(PythonAgentClient.class);
        RedisRateLimiter rateLimiter = mock(RedisRateLimiter.class);
        TicketMapper ticketMapper = mock(TicketMapper.class);
        TicketService ticketService = mock(TicketService.class);
        AgentToolGatewayService gatewayService = mock(AgentToolGatewayService.class);

        AgentSessionService sessionService = new AgentSessionService(
                props, agentMapper, repairAccess, ticketAccess, tokenService, sseHub, pythonClient, rateLimiter, new ObjectMapper()
        );
        AgentProposalDecisionService decisionService = new AgentProposalDecisionService(
                props, agentMapper, repairAccess, ticketMapper, ticketService, pythonClient, sseHub, new ObjectMapper()
        );
        AgentInternalToolController internalController = new AgentInternalToolController(props, gatewayService);

        assertThatThrownBy(() -> sessionService.createSession(1L, new CreateSessionRequest(10L)))
                .isInstanceOf(RepairException.class)
                .satisfies(ex -> {
                    RepairException re = (RepairException) ex;
                    assertThat(re.getStatus()).isEqualTo(404);
                    assertThat(re.getCode()).isEqualTo("AGENT_DISABLED");
                });
        assertThatThrownBy(() -> sessionService.getSession(1L, "s-1"))
                .isInstanceOf(RepairException.class)
                .hasMessageContaining("未启用");
        assertThatThrownBy(() -> sessionService.subscribeEvents(1L, "s-1", null))
                .isInstanceOf(RepairException.class)
                .hasMessageContaining("未启用");
        assertThatThrownBy(() -> sessionService.sendMessage(1L, "s-1", new SendMessageRequest("hello")))
                .isInstanceOf(RepairException.class)
                .hasMessageContaining("未启用");
        assertThatThrownBy(() -> sessionService.closeSession(1L, "s-1"))
                .isInstanceOf(RepairException.class)
                .hasMessageContaining("未启用");
        assertThatThrownBy(() -> decisionService.decide(1L, "p-1", new DecideProposalRequest("ACCEPT", "ok")))
                .isInstanceOf(RepairException.class)
                .satisfies(ex -> {
                    RepairException re = (RepairException) ex;
                    assertThat(re.getStatus()).isEqualTo(404);
                    assertThat(re.getCode()).isEqualTo("AGENT_DISABLED");
                });

        ToolInvokeResponse toolResp = internalController.invoke(
                "get_ticket",
                "Bearer dummy",
                new ToolInvokeRequest("t-1", "c-1", Map.of("ticketId", "1"))
        );
        assertThat(toolResp.ok()).isFalse();
        assertThat(toolResp.error()).isNotNull();
        assertThat(toolResp.error().code()).isEqualTo("FORBIDDEN");

        verifyNoInteractions(agentMapper, repairAccess, ticketAccess, tokenService, sseHub,
                pythonClient, rateLimiter, ticketMapper, ticketService, gatewayService);
    }
}
