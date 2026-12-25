package com.gaofeng.repair.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gaofeng.repair.access.domain.Member;
import com.gaofeng.repair.access.domain.Role;
import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.aftersales.api.dto.AfterSalesDtos.WarrantyView;
import com.gaofeng.repair.aftersales.domain.*;
import com.gaofeng.repair.aftersales.mapper.AfterSalesMapper;
import com.gaofeng.repair.aftersales.service.AfterSalesService;
import com.gaofeng.repair.aftersales.service.WarrantyCalculator;
import com.gaofeng.repair.agent.api.dto.AgentDtos.ToolInvokeRequest;
import com.gaofeng.repair.agent.api.dto.AgentDtos.ToolInvokeResponse;
import com.gaofeng.repair.agent.domain.AgentSession;
import com.gaofeng.repair.agent.domain.AgentSessionStatus;
import com.gaofeng.repair.agent.mapper.AgentMapper;
import com.gaofeng.repair.agent.service.AgentTokenService;
import com.gaofeng.repair.agent.service.AgentToolGatewayService;
import com.gaofeng.repair.logistics.mapper.LogisticsMapper;
import com.gaofeng.repair.procurement.mapper.ProcurementMapper;
import com.gaofeng.repair.ticket.domain.Ticket;
import com.gaofeng.repair.ticket.domain.TicketStatus;
import com.gaofeng.repair.ticket.mapper.TicketMapper;
import com.gaofeng.repair.ticket.service.RepairMaterials;
import com.gaofeng.repair.ticket.service.TicketAccess;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 第 7 步（B3）跨四域工具测试：get_after_sales 权限裁剪 + get_warranty 与保修纯函数一致性。
 */
class AgentCrossDomainToolsTest {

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
        tokenService = new AgentTokenService("cross-domain-test-secret", 300);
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
    void storeManagerQueryingAfterSalesShouldNotSeeCostReversals() {
        stubSession("sess-store-afs", 10L, Role.STORE_MANAGER);
        Ticket ticket = completedTicket(100L, "冷柜");
        when(ticketAccess.visible(10L, 100L)).thenReturn(ticket);

        AfterSalesOrder order = sampleOrder(601L, 100L);
        when(afterSalesMapper.list(null, 100L)).thenReturn(List.of(order));
        when(afterSalesMapper.costReversalsByOrder(601L)).thenReturn(List.of(sampleCostReversal(601L)));
        when(afterSalesMapper.assetReversalsByOrder(601L)).thenReturn(List.of());

        String token = tokenService.issue("sess-store-afs", 10L, Role.STORE_MANAGER, null);
        ToolInvokeResponse resp = gateway.invoke(
                "Bearer " + token,
                "get_after_sales",
                new ToolInvokeRequest("trace-afs-1", "call-1", Map.of("ticketId", "100"))
        );

        assertTrue(resp.ok());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.data();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> orders = (List<Map<String, Object>>) data.get("orders");
        assertEquals(1, orders.size());
        assertFalse(orders.get(0).containsKey("costReversals"), "门店角色不得看到售后费用冲正金额");
    }

    @Test
    void hqAdminQueryingAfterSalesShouldSeeCostReversals() {
        stubSession("sess-hq-afs", 1L, Role.HQ_ADMIN);
        Ticket ticket = completedTicket(100L, "冷柜");
        when(ticketAccess.visible(1L, 100L)).thenReturn(ticket);

        AfterSalesOrder order = sampleOrder(601L, 100L);
        when(afterSalesMapper.order(601L)).thenReturn(order);
        when(afterSalesMapper.costReversalsByOrder(601L)).thenReturn(List.of(sampleCostReversal(601L)));
        when(afterSalesMapper.assetReversalsByOrder(601L)).thenReturn(List.of());

        String token = tokenService.issue("sess-hq-afs", 1L, Role.HQ_ADMIN, null);
        ToolInvokeResponse resp = gateway.invoke(
                "Bearer " + token,
                "get_after_sales",
                new ToolInvokeRequest("trace-afs-2", "call-2", Map.of("afterSalesOrderId", "601"))
        );

        assertTrue(resp.ok());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.data();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> orders = (List<Map<String, Object>>) data.get("orders");
        assertTrue(orders.get(0).containsKey("costReversals"));
    }

    @Test
    void getWarrantyShouldMatchPureWarrantyCalculatorWithAsOf() {
        Instant completedAt = ZonedDateTime.of(2026, 1, 1, 10, 0, 0, 0, WarrantyCalculator.DEFAULT_ZONE).toInstant();
        Instant asOf = ZonedDateTime.of(2026, 1, 31, 23, 59, 59, 0, WarrantyCalculator.DEFAULT_ZONE).toInstant();

        stubSession("sess-war-1", 1L, Role.HQ_ADMIN);
        Ticket ticket = completedTicket(105L, "照明");
        ticket.setCompletedAt(completedAt);
        when(ticketAccess.visible(1L, 105L)).thenReturn(ticket);

        var pure = WarrantyCalculator.evaluate("照明", completedAt, asOf, WarrantyCalculator.DEFAULT_ZONE, null);
        when(afterSalesService.evaluateWarrantyForTicket(ticket, asOf)).thenReturn(
                new WarrantyView(
                        pure.categoryCode(), pure.partsDays(), pure.laborDays(),
                        pure.partsExpiresAt(), pure.laborExpiresAt(),
                        pure.partsInWarranty(), pure.laborInWarranty(), pure.inWarranty()
                )
        );

        String token = tokenService.issue("sess-war-1", 1L, Role.HQ_ADMIN, asOf);
        ToolInvokeResponse resp = gateway.invoke(
                "Bearer " + token,
                "get_warranty",
                new ToolInvokeRequest("trace-war-1", "call-3", Map.of("ticketId", "105"))
        );

        assertTrue(resp.ok());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.data();
        assertEquals(pure.inWarranty(), data.get("inWarranty"));
        assertEquals(pure.partsDays(), data.get("partsDays"));
        assertEquals(pure.laborDays(), data.get("laborDays"));
    }

    private void stubSession(String sessionId, long userId, Role role) {
        AgentSession session = new AgentSession();
        session.setId(sessionId);
        session.setUserId(userId);
        session.setStatus(AgentSessionStatus.ACTIVE);
        when(agentMapper.session(sessionId)).thenReturn(session);

        Member m = new Member();
        m.setUserId(userId);
        m.setRole(role);
        m.setStatus("ACTIVE");
        when(repairAccess.active(userId)).thenReturn(m);
    }

    private Ticket completedTicket(long id, String category) {
        Ticket t = new Ticket();
        t.setId(id);
        t.setTicketNo("WX" + id);
        t.setStatus(TicketStatus.COMPLETED);
        t.setCategoryName(category);
        t.setCompletedAt(Instant.parse("2026-12-01T08:00:00Z"));
        return t;
    }

    private AfterSalesOrder sampleOrder(long id, long ticketId) {
        AfterSalesOrder o = new AfterSalesOrder();
        o.setId(id);
        o.setType(AfterSalesType.RETURN);
        o.setSourceTicketId(ticketId);
        o.setSourceAssetId(301L);
        o.setStatus(AfterSalesStatus.CLOSED);
        o.setInWarranty(true);
        return o;
    }

    private CostReversal sampleCostReversal(long orderId) {
        CostReversal cr = new CostReversal();
        cr.setId(1L);
        cr.setAfterSalesOrderId(orderId);
        cr.setCostType("PURCHASE");
        cr.setAmount(new BigDecimal("-2400.00"));
        cr.setReason("退货冲正");
        return cr;
    }
}
