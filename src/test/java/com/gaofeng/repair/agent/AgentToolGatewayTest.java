package com.gaofeng.repair.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gaofeng.repair.access.domain.Member;
import com.gaofeng.repair.access.domain.Role;
import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.aftersales.mapper.AfterSalesMapper;
import com.gaofeng.repair.aftersales.service.AfterSalesService;
import com.gaofeng.repair.agent.api.dto.AgentDtos.ToolInvokeRequest;
import com.gaofeng.repair.agent.api.dto.AgentDtos.ToolInvokeResponse;
import com.gaofeng.repair.agent.domain.AgentSession;
import com.gaofeng.repair.agent.domain.AgentSessionStatus;
import com.gaofeng.repair.agent.mapper.AgentMapper;
import com.gaofeng.repair.agent.service.AgentTokenService;
import com.gaofeng.repair.agent.service.AgentToolGatewayService;
import com.gaofeng.repair.common.RepairException;
import com.gaofeng.repair.logistics.mapper.LogisticsMapper;
import com.gaofeng.repair.procurement.api.dto.ProcurementDtos.MaterialLine;
import com.gaofeng.repair.procurement.domain.PurchaseOrder;
import com.gaofeng.repair.procurement.domain.PurchaseStatus;
import com.gaofeng.repair.procurement.mapper.ProcurementMapper;
import com.gaofeng.repair.ticket.domain.Ticket;
import com.gaofeng.repair.ticket.domain.TicketStatus;
import com.gaofeng.repair.ticket.mapper.TicketMapper;
import com.gaofeng.repair.ticket.service.RepairMaterials;
import com.gaofeng.repair.ticket.service.TicketAccess;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 验证 7 个只读工具的权限边界、字段裁剪、错误码统一文案与审计落库。
 */
class AgentToolGatewayTest {

    private AgentTokenService tokenService;
    private AgentMapper agentMapper;
    private RepairAccess repairAccess;
    private TicketAccess ticketAccess;
    private TicketMapper ticketMapper;
    private ProcurementMapper procurementMapper;
    private RepairMaterials repairMaterials;
    private LogisticsMapper logisticsMapper;
    private AfterSalesMapper afterSalesMapper;
    private AfterSalesService afterSalesService;
    private AgentToolGatewayService gateway;

    @BeforeEach
    void setUp() {
        tokenService = new AgentTokenService("tool-gateway-test-secret", 300);
        agentMapper = mock(AgentMapper.class);
        repairAccess = mock(RepairAccess.class);
        ticketAccess = mock(TicketAccess.class);
        ticketMapper = mock(TicketMapper.class);
        procurementMapper = mock(ProcurementMapper.class);
        repairMaterials = mock(RepairMaterials.class);
        logisticsMapper = mock(LogisticsMapper.class);
        afterSalesMapper = mock(AfterSalesMapper.class);
        afterSalesService = mock(AfterSalesService.class);
        gateway = new AgentToolGatewayService(
                tokenService,
                agentMapper,
                repairAccess,
                ticketAccess,
                ticketMapper,
                procurementMapper,
                repairMaterials,
                logisticsMapper,
                afterSalesMapper,
                afterSalesService,
                new ObjectMapper()
        );
    }

    @Test
    void storeManagerShouldNotSeeProcurementPriceOrderNumberOrSupplier() {
        stubActiveSession("sess-store", 10L, Role.STORE_MANAGER);
        Ticket ticket = sampleTicket(100L, 1L);
        when(ticketAccess.visible(10L, 100L)).thenReturn(ticket);

        PurchaseOrder po = new PurchaseOrder();
        po.setId(55L);
        po.setTicketId(100L);
        po.setStatus(PurchaseStatus.ORDERED);
        po.setOrderNumber("PO-SECRET-888");
        po.setSupplier("绝密供应商");
        po.setConfirmedTotal(new BigDecimal("3280.00"));
        when(procurementMapper.active(100L)).thenReturn(po);
        when(procurementMapper.materialItems(55L)).thenReturn(List.of(
                new MaterialLine(1L, "PART", "温控器", "丹佛斯", "ERC-112", 1, 0)
        ));
        when(repairMaterials.ready(ticket)).thenReturn(false);

        String token = tokenService.issue("sess-store", 10L, Role.STORE_MANAGER, null);
        ToolInvokeResponse resp = gateway.invoke(
                "Bearer " + token,
                "get_procurement_status",
                new ToolInvokeRequest("trace-1", "call-1", Map.of("ticketId", "100"))
        );

        assertTrue(resp.ok());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.data();
        assertFalse(data.containsKey("orderNumber"), "门店不得看到外部订单号");
        assertFalse(data.containsKey("supplier"), "门店不得看到供应商");
        assertFalse(data.containsKey("confirmedTotal"), "门店不得看到采购金额");
        assertEquals(false, data.get("materialsReady"));
        verify(agentMapper, times(1)).insertToolCall(any());
    }

    @Test
    void hqAdminShouldSeeProcurementCommercialFields() {
        stubActiveSession("sess-hq", 1L, Role.HQ_ADMIN);
        Ticket ticket = sampleTicket(100L, 1L);
        when(ticketAccess.visible(1L, 100L)).thenReturn(ticket);

        PurchaseOrder po = new PurchaseOrder();
        po.setId(55L);
        po.setTicketId(100L);
        po.setStatus(PurchaseStatus.ORDERED);
        po.setOrderNumber("PO-HQ-888");
        po.setSupplier("华东冷链配件");
        po.setConfirmedTotal(new BigDecimal("3280.00"));
        when(procurementMapper.active(100L)).thenReturn(po);
        when(procurementMapper.materialItems(55L)).thenReturn(List.of());
        when(repairMaterials.ready(ticket)).thenReturn(true);

        String token = tokenService.issue("sess-hq", 1L, Role.HQ_ADMIN, null);
        ToolInvokeResponse resp = gateway.invoke(
                "Bearer " + token,
                "get_procurement_status",
                new ToolInvokeRequest("trace-2", "call-2", Map.of("ticketId", "100"))
        );

        assertTrue(resp.ok());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.data();
        assertEquals("PO-HQ-888", data.get("orderNumber"));
        assertEquals("华东冷链配件", data.get("supplier"));
        assertEquals("3280.00", data.get("confirmedTotal"));
    }

    @Test
    void nonHqCallingEngineerLoadShouldReturnUnifiedForbiddenMessage() {
        stubActiveSession("sess-store2", 10L, Role.STORE_MANAGER);
        String token = tokenService.issue("sess-store2", 10L, Role.STORE_MANAGER, null);

        ToolInvokeResponse resp = gateway.invoke(
                "Bearer " + token,
                "get_engineer_load",
                new ToolInvokeRequest("trace-3", "call-3", Map.of())
        );

        assertFalse(resp.ok());
        assertEquals("FORBIDDEN", resp.error().code());
        assertEquals("查不到或无权限", resp.error().message());
    }

    @Test
    void engineerQueryingUnassignedTicketShouldReturnUnifiedNotFoundMessage() {
        stubActiveSession("sess-eng", 20L, Role.ENGINEER);
        when(ticketAccess.visible(20L, 999L)).thenThrow(RepairException.missing());

        String token = tokenService.issue("sess-eng", 20L, Role.ENGINEER, null);
        ToolInvokeResponse resp = gateway.invoke(
                "Bearer " + token,
                "get_ticket",
                new ToolInvokeRequest("trace-4", "call-4", Map.of("ticketId", "999"))
        );

        assertFalse(resp.ok());
        assertEquals("NOT_FOUND", resp.error().code());
        assertEquals("查不到或无权限", resp.error().message());
    }

    @Test
    void passingAsOfInToolArgumentsShouldBeRejectedAsInvalidArgument() {
        stubActiveSession("sess-hq2", 1L, Role.HQ_ADMIN);
        String token = tokenService.issue("sess-hq2", 1L, Role.HQ_ADMIN, null);

        ToolInvokeResponse resp = gateway.invoke(
                "Bearer " + token,
                "get_ticket",
                new ToolInvokeRequest("trace-5", "call-5", Map.of("ticketId", "100", "asOf", "2026-12-01T00:00:00Z"))
        );

        assertFalse(resp.ok());
        assertEquals("INVALID_ARGUMENT", resp.error().code());
    }

    private void stubActiveSession(String sessionId, long userId, Role role) {
        AgentSession session = new AgentSession();
        session.setId(sessionId);
        session.setUserId(userId);
        session.setStatus(AgentSessionStatus.ACTIVE);
        when(agentMapper.session(sessionId)).thenReturn(session);

        Member member = new Member();
        member.setUserId(userId);
        member.setRole(role);
        member.setStatus("ACTIVE");
        when(repairAccess.active(userId)).thenReturn(member);
    }

    private Ticket sampleTicket(long id, long storeId) {
        Ticket t = new Ticket();
        t.setId(id);
        t.setTicketNo("T-20261217-0100");
        t.setStoreId(storeId);
        t.setStoreName("上海徐汇店");
        t.setStatus(TicketStatus.WAITING_PROCUREMENT);
        t.setProcurementRequired(true);
        return t;
    }
}
