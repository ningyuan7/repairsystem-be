package com.gaofeng.repair.aftersales;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gaofeng.repair.access.service.AccessService;
import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.aftersales.api.dto.AfterSalesDtos.CloseInput;
import com.gaofeng.repair.aftersales.domain.*;
import com.gaofeng.repair.aftersales.mapper.AfterSalesMapper;
import com.gaofeng.repair.aftersales.service.AfterSalesService;
import com.gaofeng.repair.asset.domain.Asset;
import com.gaofeng.repair.asset.mapper.AssetMapper;
import com.gaofeng.repair.common.RepairException;
import com.gaofeng.repair.procurement.domain.Cost;
import com.gaofeng.repair.procurement.domain.PurchaseOrder;
import com.gaofeng.repair.procurement.domain.PurchaseStatus;
import com.gaofeng.repair.procurement.mapper.ProcurementMapper;
import com.gaofeng.repair.ticket.domain.Ticket;
import com.gaofeng.repair.ticket.domain.TicketStatus;
import com.gaofeng.repair.ticket.mapper.TicketMapper;
import com.gaofeng.repair.ticket.service.TicketAccess;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 第 6 步（A2）售后冲正、幂等、并发乐观锁与对账测试。
 */
class AfterSalesServiceTest {

    private AfterSalesMapper mapper;
    private TicketAccess ticketAccess;
    private TicketMapper ticketMapper;
    private ProcurementMapper procurementMapper;
    private AssetMapper assetMapper;
    private RepairAccess repairAccess;
    private AccessService audit;
    private AfterSalesService service;

    @BeforeEach
    void setUp() {
        mapper = mock(AfterSalesMapper.class);
        ticketAccess = mock(TicketAccess.class);
        ticketMapper = mock(TicketMapper.class);
        procurementMapper = mock(ProcurementMapper.class);
        assetMapper = mock(AssetMapper.class);
        repairAccess = mock(RepairAccess.class);
        audit = mock(AccessService.class);
        service = new AfterSalesService(
                mapper,
                ticketAccess,
                ticketMapper,
                procurementMapper,
                assetMapper,
                repairAccess,
                audit,
                new ObjectMapper()
        );
    }

    @Test
    void returnCloseShouldRetireReplacementAssetAppendNegativeCostReversalsAndWriteOutbox() {
        AfterSalesOrder order = new AfterSalesOrder();
        order.setId(501L);
        order.setType(AfterSalesType.RETURN);
        order.setStatus(AfterSalesStatus.APPROVED);
        order.setSourceTicketId(100L);
        order.setSourcePurchaseOrderId(200L);
        order.setSourceAssetId(301L);
        order.setVersion(2);

        Ticket ticket = new Ticket();
        ticket.setId(100L);
        ticket.setStatus(TicketStatus.COMPLETED);
        ticket.setAssetId(300L); // 原资产（已 RETIRED，不得恢复）
        ticket.setReplacementAssetId(301L); // 替换新资产（需冲正退役）

        Asset newAsset = new Asset();
        newAsset.setId(301L);
        newAsset.setLifecycle("ACTIVE");

        PurchaseOrder po = new PurchaseOrder();
        po.setId(200L);
        po.setTicketId(100L);
        po.setStatus(PurchaseStatus.RECEIVED);
        po.setConfirmedTotal(new BigDecimal("2400.00"));

        Cost cost = new Cost();
        cost.setTicketId(100L);
        cost.setLaborAmount(new BigDecimal("300.00"));
        cost.setOtherAmount(new BigDecimal("50.00"));

        when(mapper.lockOrder(501L)).thenReturn(order);
        when(ticketMapper.ticket(100L)).thenReturn(ticket);
        when(assetMapper.lockAsset(301L)).thenReturn(newAsset);
        when(assetMapper.updateAsset(newAsset)).thenReturn(1);
        when(procurementMapper.order(200L)).thenReturn(po);
        when(procurementMapper.cost(100L)).thenReturn(cost);
        when(mapper.costReversalsByOrder(501L)).thenReturn(List.of());
        when(mapper.assetReversalsByOrder(501L)).thenReturn(List.of());
        when(mapper.updateOrder(any())).thenReturn(1);
        when(mapper.order(501L)).thenReturn(order);
        when(mapper.items(501L)).thenReturn(List.of());
        when(ticketAccess.visible(1L, 100L)).thenReturn(ticket);

        service.close(1L, 501L, new CloseInput(2, "退货验收通过，冲正新资产与费用"));

        // 1. 新资产置为 RETIRED，并记 asset_reversal；原资产 300 不被触碰
        assertEquals("RETIRED", newAsset.getLifecycle());
        verify(assetMapper).updateAsset(newAsset);
        verify(assetMapper, never()).lockAsset(300L);
        ArgumentCaptor<AssetReversal> assetRevCap = ArgumentCaptor.forClass(AssetReversal.class);
        verify(mapper).insertAssetReversal(assetRevCap.capture());
        assertEquals(301L, assetRevCap.getValue().getAssetId());
        assertEquals("ACTIVE", assetRevCap.getValue().getFromState());
        assertEquals("RETIRED", assetRevCap.getValue().getToState());

        // 2. 费用只追加负向 cost_reversal，不删改原采购/费用表
        ArgumentCaptor<CostReversal> costRevCap = ArgumentCaptor.forClass(CostReversal.class);
        verify(mapper, times(2)).insertCostReversal(costRevCap.capture());
        List<CostReversal> revs = costRevCap.getAllValues();
        assertTrue(revs.stream().anyMatch(r -> "PURCHASE".equals(r.getCostType()) && new BigDecimal("-2400.00").compareTo(r.getAmount()) == 0));
        assertTrue(revs.stream().anyMatch(r -> "LABOR".equals(r.getCostType()) && new BigDecimal("-350.00").compareTo(r.getAmount()) == 0));
        verify(procurementMapper, never()).updateOrder(any());
        verify(procurementMapper, never()).updateCost(any());

        // 3. 终态工单不重开
        verify(ticketMapper, never()).update(any());

        // 4. 事务性 Outbox 写入
        verify(mapper, times(1)).insertOutboxEvent(any(OutboxEvent.class));
    }

    @Test
    void concurrentCloseWithStaleVersionShouldFailWithVersionConflict() {
        AfterSalesOrder order = new AfterSalesOrder();
        order.setId(502L);
        order.setType(AfterSalesType.RETURN);
        order.setStatus(AfterSalesStatus.APPROVED);
        order.setSourceTicketId(100L);
        order.setVersion(3);

        when(mapper.lockOrder(502L)).thenReturn(order);

        RepairException ex = assertThrows(RepairException.class,
                () -> service.close(1L, 502L, new CloseInput(2, "并发重试")));
        assertEquals("VERSION_CONFLICT", ex.getCode());
        verify(mapper, never()).insertCostReversal(any());
        verify(mapper, never()).insertAssetReversal(any());
    }

    @Test
    void reconcileShouldDetectRetiredAssetWithoutReversalRecord() {
        when(mapper.findInconsistentReturnAssets()).thenReturn(List.of(301L, 302L));
        when(mapper.findClosedReturnsWithoutCostReversal()).thenReturn(List.of(501L));

        var report = service.reconcileConsistency(1L);
        assertEquals(2, report.inconsistentAssetIds().size());
        assertEquals(1, report.missingCostReversalOrderIds().size());
        assertFalse(report.consistent());
    }

    @Test
    void processOutboxBatchShouldConsumePendingEventsIdempotently() {
        OutboxEvent e1 = new OutboxEvent();
        e1.setId("evt-1");
        e1.setAggregateType("AFTER_SALES");
        e1.setAggregateId("501");
        e1.setEventType("AFTER_SALES_CLOSED_RETURN");
        OutboxEvent e2 = new OutboxEvent();
        e2.setId("evt-2");
        e2.setAggregateType("AFTER_SALES");
        e2.setAggregateId("502");
        e2.setEventType("AFTER_SALES_CLOSED_EXCHANGE");

        when(mapper.pendingOutboxEvents(50)).thenReturn(List.of(e1, e2));
        when(mapper.markOutboxProcessed("evt-1")).thenReturn(1);
        when(mapper.markOutboxProcessed("evt-2")).thenReturn(0); // 已被并发消费者幂等消费

        int consumed = service.processOutboxBatch(50);
        assertEquals(1, consumed);
        verify(mapper).markOutboxProcessed("evt-1");
        verify(mapper).markOutboxProcessed("evt-2");
    }

    @Test
    void processOutboxShouldBeScheduledWithoutWholeBatchTransactionAndRespectWorkersToggle() throws Exception {
        Method scheduledMethod = AfterSalesService.class.getMethod("processOutbox");
        assertNotNull(scheduledMethod.getAnnotation(Scheduled.class), "processOutbox 必须标注 @Scheduled");
        assertNull(scheduledMethod.getAnnotation(Transactional.class),
                "processOutbox 不得使用整批 @Transactional，防止单条事件异常导致整批回滚");

        Method batchMethod = AfterSalesService.class.getMethod("processOutboxBatch", int.class);
        assertNull(batchMethod.getAnnotation(Transactional.class),
                "processOutboxBatch 不得使用整批 @Transactional，单条事件异常必须彼此隔离");

        ReflectionTestUtils.setField(service, "workersEnabled", false);
        service.processOutbox();
        verify(mapper, never()).pendingOutboxEvents(anyInt());
    }

    @Test
    void processOutboxBatchShouldReturnZeroOnEmptyQueue() {
        when(mapper.pendingOutboxEvents(50)).thenReturn(List.of());

        int consumed = service.processOutboxBatch(50);
        assertEquals(0, consumed);
        verify(mapper, never()).markOutboxProcessed(anyString());
    }

    @Test
    void processOutboxBatchShouldDeduplicateDuplicateEventIdWithoutDuplicateSideEffects() {
        OutboxEvent e1 = outboxEvent("evt-dup-1", "{\"afterSalesOrderId\":501}");
        OutboxEvent e1Duplicate = outboxEvent("evt-dup-1", "{\"afterSalesOrderId\":501}");
        OutboxEvent e2 = outboxEvent("evt-ok-2", "{\"afterSalesOrderId\":502}");

        when(mapper.pendingOutboxEvents(50)).thenReturn(List.of(e1, e1Duplicate, e2));
        when(mapper.markOutboxProcessed("evt-dup-1")).thenReturn(1);
        when(mapper.markOutboxProcessed("evt-ok-2")).thenReturn(1);

        int consumed = service.processOutboxBatch(50);
        assertEquals(2, consumed);
        verify(mapper, times(1)).markOutboxProcessed("evt-dup-1");
        verify(mapper, times(1)).markOutboxProcessed("evt-ok-2");

        // 模拟重复投递同一 event_id（数据库已为 PROCESSED，条件更新返回 0）
        when(mapper.pendingOutboxEvents(50)).thenReturn(List.of(e1));
        when(mapper.markOutboxProcessed("evt-dup-1")).thenReturn(0);
        assertEquals(0, service.processOutboxBatch(50));
    }

    @Test
    void processOutboxBatchShouldIsolateSingleEventFailuresAndContinueRemainingEvents() {
        OutboxEvent e1 = outboxEvent("evt-1", "{\"afterSalesOrderId\":601}");
        OutboxEvent e2InvalidPayload = outboxEvent("evt-bad-json", "{invalid-json");
        OutboxEvent e3DbError = outboxEvent("evt-db-err", "{\"afterSalesOrderId\":603}");
        OutboxEvent e4 = outboxEvent("evt-4", "{\"afterSalesOrderId\":604}");

        when(mapper.pendingOutboxEvents(50)).thenReturn(List.of(e1, e2InvalidPayload, e3DbError, e4));
        when(mapper.markOutboxProcessed("evt-1")).thenReturn(1);
        when(mapper.markOutboxProcessed("evt-db-err")).thenThrow(new RuntimeException("simulated db error"));
        when(mapper.markOutboxProcessed("evt-4")).thenReturn(1);

        int consumed = service.processOutboxBatch(50);
        assertEquals(2, consumed, "单条异常必须隔离，其余合法事件应继续成功消费");
        verify(mapper).markOutboxProcessed("evt-1");
        verify(mapper, never()).markOutboxProcessed("evt-bad-json");
        verify(mapper).markOutboxProcessed("evt-db-err");
        verify(mapper).markOutboxProcessed("evt-4");
    }

    private static OutboxEvent outboxEvent(String id, String payload) {
        OutboxEvent ev = new OutboxEvent();
        ev.setId(id);
        ev.setAggregateType("AFTER_SALES");
        ev.setAggregateId("501");
        ev.setEventType("AFTER_SALES_CLOSED_RETURN");
        ev.setPayload(payload);
        ev.setStatus("PENDING");
        return ev;
    }
}
