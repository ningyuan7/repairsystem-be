package com.gaofeng.repair.aftersales.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gaofeng.repair.access.service.AccessService;
import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.aftersales.api.dto.AfterSalesDtos.*;
import com.gaofeng.repair.aftersales.domain.*;
import com.gaofeng.repair.aftersales.mapper.AfterSalesMapper;
import com.gaofeng.repair.aftersales.service.WarrantyCalculator.WarrantyEvaluation;
import com.gaofeng.repair.aftersales.service.WarrantyCalculator.WarrantyRule;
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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;

/**
 * 售后单状态机、保修期判定、本地事务冲正（不改历史）与事务性 Outbox。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AfterSalesService {

    private final AfterSalesMapper mapper;
    private final TicketAccess ticketAccess;
    private final TicketMapper ticketMapper;
    private final ProcurementMapper procurementMapper;
    private final AssetMapper assetMapper;
    private final RepairAccess access;
    private final AccessService audit;
    private final ObjectMapper json;

    @Value("${repair.workers.enabled:true}")
    private boolean workersEnabled = true;

    @Value("${repair.after-sales.outbox-batch-size:50}")
    private int outboxBatchSize = 50;

    @Transactional(readOnly = true)
    public WarrantyView evaluateTicketWarranty(long actor, long ticketId, Instant atTime) {
        Ticket ticket = ticketAccess.visible(actor, ticketId);
        return evaluateWarrantyForTicket(ticket, atTime == null ? Instant.now() : atTime);
    }

    public WarrantyView evaluateWarrantyForTicket(Ticket ticket, Instant now) {
        String category = ticket.getCategoryName() != null ? ticket.getCategoryName() : ticket.getReportedCategory();
        WarrantyPolicy policy = category == null ? null : mapper.latestPolicy(category.strip());
        WarrantyRule rule = policy == null ? null : new WarrantyRule(policy.getCategoryCode(), policy.getPartsDays(), policy.getLaborDays());
        Instant startAt = ticket.getCompletedAt();
        WarrantyEvaluation ev = WarrantyCalculator.evaluate(category, startAt, now, WarrantyCalculator.DEFAULT_ZONE, rule);
        return new WarrantyView(
                ev.categoryCode(), ev.partsDays(), ev.laborDays(),
                ev.partsExpiresAt(), ev.laborExpiresAt(),
                ev.partsInWarranty(), ev.laborInWarranty(), ev.inWarranty()
        );
    }

    @Transactional
    public AfterSalesOrderView create(long actor, CreateAfterSalesInput input) {
        Ticket ticket = ticketAccess.visible(actor, input.sourceTicketId());
        if (ticket.getStatus() != TicketStatus.COMPLETED) {
            throw new RepairException(409, "TICKET_NOT_COMPLETED", "仅已验收完成的工单可发起售后申请");
        }
        PurchaseOrder activePo = input.sourcePurchaseOrderId() != null
                ? procurementMapper.order(input.sourcePurchaseOrderId())
                : procurementMapper.active(ticket.getId());

        Long assetId = input.sourceAssetId() != null
                ? input.sourceAssetId()
                : (ticket.getReplacementAssetId() != null ? ticket.getReplacementAssetId() : ticket.getAssetId());

        WarrantyView warranty = evaluateWarrantyForTicket(ticket, Instant.now());

        AfterSalesOrder order = new AfterSalesOrder();
        order.setType(input.type());
        order.setSourceTicketId(ticket.getId());
        order.setSourcePurchaseOrderId(activePo == null ? null : activePo.getId());
        order.setSourceAssetId(assetId);
        order.setStatus(AfterSalesStatus.OPEN);
        order.setInWarranty(warranty.inWarranty());
        order.setReason(input.reason().strip());
        order.setCreatedBy(actor);
        mapper.insertOrder(order);

        if (input.purchaseItemId() != null || assetId != null) {
            AfterSalesItem item = new AfterSalesItem();
            item.setOrderId(order.getId());
            item.setPurchaseItemId(input.purchaseItemId());
            item.setAssetId(assetId);
            item.setQty(input.qty() == null ? 1 : input.qty());
            item.setDisposition(input.type().name());
            try {
                mapper.insertItem(item);
            } catch (DuplicateKeyException ex) {
                throw new RepairException(409, "ACTIVE_AFTERSALES_EXISTS", "该采购明细已有进行中的售后单");
            }
        }

        audit.audit(actor, "AFTERSALES_CREATE", "AFTERSALES", Long.toString(order.getId()),
                Map.of("type", order.getType().name(), "ticketId", ticket.getId(), "inWarranty", warranty.inWarranty()));
        return detail(actor, order.getId());
    }

    @Transactional(readOnly = true)
    public List<AfterSalesOrderView> list(long actor, String status, Long ticketId) {
        List<AfterSalesOrder> rows = mapper.list(status, ticketId);
        List<AfterSalesOrderView> visible = new ArrayList<>();
        for (AfterSalesOrder o : rows) {
            try {
                ticketAccess.visible(actor, o.getSourceTicketId());
                visible.add(toView(o));
            } catch (RepairException ignored) {
            }
        }
        return visible;
    }

    @Transactional(readOnly = true)
    public AfterSalesOrderView detail(long actor, long id) {
        AfterSalesOrder order = mapper.order(id);
        if (order == null) {
            throw RepairException.missing();
        }
        ticketAccess.visible(actor, order.getSourceTicketId());
        return toView(order);
    }

    @Transactional
    public AfterSalesOrderView review(long actor, long id, VersionOnlyInput input) {
        access.hq(actor);
        AfterSalesOrder order = lockAndCheckVersion(id, input.expectedVersion());
        requireState(order, AfterSalesStatus.OPEN);
        order.setStatus(AfterSalesStatus.REVIEWING);
        saveOrder(order);
        return detail(actor, id);
    }

    @Transactional
    public AfterSalesOrderView approve(long actor, long id, VersionOnlyInput input) {
        access.hq(actor);
        AfterSalesOrder order = lockAndCheckVersion(id, input.expectedVersion());
        requireState(order, AfterSalesStatus.REVIEWING);
        order.setStatus(AfterSalesStatus.APPROVED);
        saveOrder(order);
        return detail(actor, id);
    }

    @Transactional
    public AfterSalesOrderView reject(long actor, long id, RejectInput input) {
        access.hq(actor);
        AfterSalesOrder order = lockAndCheckVersion(id, input.expectedVersion());
        requireState(order, AfterSalesStatus.REVIEWING);
        order.setStatus(AfterSalesStatus.REJECTED);
        order.setRejectReason(input.reason().strip());
        order.setClosedAt(Instant.now());
        saveOrder(order);
        mapper.markItemsClosed(id);
        return detail(actor, id);
    }

    @Transactional
    public AfterSalesOrderView startProgress(long actor, long id, VersionOnlyInput input) {
        access.hq(actor);
        AfterSalesOrder order = lockAndCheckVersion(id, input.expectedVersion());
        requireState(order, AfterSalesStatus.APPROVED);
        order.setStatus(AfterSalesStatus.IN_PROGRESS);
        saveOrder(order);
        return detail(actor, id);
    }

    @Transactional
    public AfterSalesOrderView close(long actor, long id, CloseInput input) {
        access.hq(actor);
        AfterSalesOrder order = lockAndCheckVersion(id, input.expectedVersion());
        if (order.getType() == AfterSalesType.RETURN) {
            requireState(order, AfterSalesStatus.APPROVED, AfterSalesStatus.IN_PROGRESS);
        } else {
            requireState(order, AfterSalesStatus.IN_PROGRESS, AfterSalesStatus.APPROVED);
        }

        Ticket ticket = ticketMapper.ticket(order.getSourceTicketId());
        if (ticket == null) {
            throw RepairException.missing();
        }
        String note = input.note() == null ? "" : input.note().strip();

        if (order.getType() == AfterSalesType.RETURN) {
            executeReturnReversals(order, ticket, note);
        } else if (order.getType() == AfterSalesType.EXCHANGE) {
            executeExchangeReversal(order, ticket, note);
        }

        order.setStatus(AfterSalesStatus.CLOSED);
        order.setCloseNote(note);
        order.setClosedAt(Instant.now());
        saveOrder(order);
        mapper.markItemsClosed(id);

        // 同事务写入 Outbox，消费者按 event_id 幂等消费
        OutboxEvent outbox = new OutboxEvent();
        outbox.setId(UUID.randomUUID().toString());
        outbox.setAggregateType("AFTER_SALES");
        outbox.setAggregateId(Long.toString(id));
        outbox.setEventType("AFTER_SALES_CLOSED_" + order.getType().name());
        outbox.setPayload(safeJson(Map.of(
                "afterSalesOrderId", id,
                "ticketId", ticket.getId(),
                "type", order.getType().name(),
                "closedBy", actor
        )));
        mapper.insertOutboxEvent(outbox);

        audit.audit(actor, "AFTERSALES_CLOSE", "AFTERSALES", Long.toString(id),
                Map.of("type", order.getType().name(), "note", note));
        return detail(actor, id);
    }

    @Scheduled(fixedDelayString = "${repair.after-sales.outbox-poll-ms:30000}")
    public void processOutbox() {
        if (!workersEnabled) {
            return;
        }
        processOutboxBatch(outboxBatchSize);
    }

    public int processOutboxBatch(int limit) {
        return processOutboxBatch(limit, this::handleOutboxEvent);
    }

    public int processOutboxBatch(int limit, Consumer<OutboxEvent> eventConsumer) {
        List<OutboxEvent> pending = mapper.pendingOutboxEvents(Math.max(1, limit));
        if (pending == null || pending.isEmpty()) {
            return 0;
        }
        Consumer<OutboxEvent> consumer = eventConsumer != null ? eventConsumer : this::handleOutboxEvent;
        int processed = 0;
        Set<String> seenEventIds = new HashSet<>();
        for (OutboxEvent ev : pending) {
            if (ev == null || ev.getId() == null || ev.getId().isBlank()) {
                continue;
            }
            if (!seenEventIds.add(ev.getId())) {
                log.debug("AfterSales outbox duplicate eventId skipped in batch eventId={}", ev.getId());
                continue;
            }
            try {
                validateOutboxPayload(ev);
                if (mapper.markOutboxProcessed(ev.getId()) == 1) {
                    consumer.accept(ev);
                    processed++;
                    log.info("AfterSales outbox consumed eventId={} type={} aggregateId={}",
                            ev.getId(), ev.getEventType(), ev.getAggregateId());
                } else {
                    log.debug("AfterSales outbox already processed eventId={}", ev.getId());
                }
            } catch (Exception ex) {
                log.warn("AfterSales outbox consume failed eventId={} type={} err={}",
                        ev.getId(), ev.getEventType(), ex.getMessage());
            }
        }
        return processed;
    }

    private void validateOutboxPayload(OutboxEvent ev) throws Exception {
        if (ev.getPayload() != null && !ev.getPayload().isBlank()) {
            json.readTree(ev.getPayload());
        }
    }

    protected void handleOutboxEvent(OutboxEvent ev) {
        // 默认消费动作已完成 payload 合法性校验与幂等状态落库，保留扩展点供下游订阅消费。
    }

    @Scheduled(cron = "0 30 2 * * *", zone = "Asia/Shanghai")
    @Transactional(readOnly = true)
    public void scheduledReconcileConsistency() {
        List<Long> badAssets = mapper.findInconsistentReturnAssets();
        List<Long> missingCosts = mapper.findClosedReturnsWithoutCostReversal();
        if (!badAssets.isEmpty() || !missingCosts.isEmpty()) {
            log.warn("AfterSales daily reconcile mismatch inconsistentAssets={} missingCostReversals={}",
                    badAssets, missingCosts);
        } else {
            log.info("AfterSales daily reconcile passed");
        }
    }

    @Transactional(readOnly = true)
    public ReconcileConsistencyReport reconcileConsistency(long actor) {
        access.hq(actor);
        List<Long> badAssets = mapper.findInconsistentReturnAssets();
        List<Long> missingCosts = mapper.findClosedReturnsWithoutCostReversal();
        return new ReconcileConsistencyReport(badAssets.isEmpty() && missingCosts.isEmpty(), badAssets, missingCosts);
    }

    private void executeReturnReversals(AfterSalesOrder order, Ticket ticket, String reason) {
        // 1. 仅冲正替换产生的新资产（ACTIVE -> RETIRED），原资产保持 RETIRED 绝不恢复
        Long targetAssetId = ticket.getReplacementAssetId();
        if (targetAssetId != null && mapper.assetReversalsByOrder(order.getId()).isEmpty()) {
            Asset newAsset = assetMapper.lockAsset(targetAssetId);
            if (newAsset != null && !"RETIRED".equals(newAsset.getLifecycle())) {
                String from = newAsset.getLifecycle();
                newAsset.setLifecycle("RETIRED");
                if (assetMapper.updateAsset(newAsset) != 1) {
                    throw new RepairException(409, "VERSION_CONFLICT", "替换资产状态已变更，请重试");
                }

                AssetReversal rev = new AssetReversal();
                rev.setAssetId(targetAssetId);
                rev.setFromState(from);
                rev.setToState("RETIRED");
                rev.setAfterSalesOrderId(order.getId());
                rev.setReason("RETURNED: " + (reason.isEmpty() ? order.getReason() : reason));
                mapper.insertAssetReversal(rev);
            }
        }

        // 2. 冲正已确认采购金额与人工/其他费用（只追加负向记录，绝不删改历史表）
        if (mapper.costReversalsByOrder(order.getId()).isEmpty()) {
            if (order.getSourcePurchaseOrderId() != null) {
                PurchaseOrder po = procurementMapper.order(order.getSourcePurchaseOrderId());
                if (po != null && po.getStatus() != PurchaseStatus.DRAFT && po.getStatus() != PurchaseStatus.CANCELLED
                        && po.getConfirmedTotal() != null && po.getConfirmedTotal().signum() > 0) {
                    CostReversal rev = new CostReversal();
                    rev.setOriginalTicketId(ticket.getId());
                    rev.setOriginalPurchaseOrderId(po.getId());
                    rev.setCostType("PURCHASE");
                    rev.setAfterSalesOrderId(order.getId());
                    rev.setAmount(po.getConfirmedTotal().negate().setScale(2, RoundingMode.HALF_UP));
                    rev.setReason("售后退货冲正采购费用");
                    mapper.insertCostReversal(rev);
                }
            }
            Cost cost = procurementMapper.cost(ticket.getId());
            if (cost != null) {
                BigDecimal laborAndOther = zeroIfNull(cost.getLaborAmount()).add(zeroIfNull(cost.getOtherAmount()));
                if (laborAndOther.signum() > 0) {
                    CostReversal rev = new CostReversal();
                    rev.setOriginalTicketId(ticket.getId());
                    rev.setOriginalPurchaseOrderId(order.getSourcePurchaseOrderId());
                    rev.setCostType("LABOR");
                    rev.setAfterSalesOrderId(order.getId());
                    rev.setAmount(laborAndOther.negate().setScale(2, RoundingMode.HALF_UP));
                    rev.setReason("售后退货冲正已确认人工及其他费用");
                    mapper.insertCostReversal(rev);
                }
            }
        }
    }

    private void executeExchangeReversal(AfterSalesOrder order, Ticket ticket, String reason) {
        Long assetId = order.getSourceAssetId();
        if (assetId != null && mapper.assetReversalsByOrder(order.getId()).isEmpty()) {
            Asset asset = assetMapper.lockAsset(assetId);
            if (asset != null && !"RETIRED".equals(asset.getLifecycle())) {
                String from = asset.getLifecycle();
                asset.setLifecycle("RETIRED");
                if (assetMapper.updateAsset(asset) != 1) {
                    throw new RepairException(409, "VERSION_CONFLICT", "售后资产状态已变更，请重试");
                }

                AssetReversal rev = new AssetReversal();
                rev.setAssetId(assetId);
                rev.setFromState(from);
                rev.setToState("RETIRED");
                rev.setAfterSalesOrderId(order.getId());
                rev.setReason("EXCHANGED: " + (reason.isEmpty() ? order.getReason() : reason));
                mapper.insertAssetReversal(rev);
            }
        }
    }

    private AfterSalesOrder lockAndCheckVersion(long id, int expectedVersion) {
        AfterSalesOrder order = mapper.lockOrder(id);
        if (order == null) {
            throw RepairException.missing();
        }
        RepairException.version(expectedVersion, order.getVersion());
        return order;
    }

    private void saveOrder(AfterSalesOrder order) {
        if (mapper.updateOrder(order) != 1) {
            throw new RepairException(409, "VERSION_CONFLICT", "售后单已更新，请刷新后重试");
        }
        order.setVersion(order.getVersion() + 1);
    }

    private static void requireState(AfterSalesOrder order, AfterSalesStatus... allowed) {
        if (Arrays.stream(allowed).noneMatch(s -> s == order.getStatus())) {
            throw new RepairException(409, "INVALID_TRANSITION", "当前售后单状态不允许此操作");
        }
    }

    private AfterSalesOrderView toView(AfterSalesOrder o) {
        List<CostReversalView> costs = mapper.costReversalsByOrder(o.getId()).stream()
                .map(c -> new CostReversalView(c.getId(), c.getCostType(), money(c.getAmount()), c.getReason(), c.getCreatedAt()))
                .toList();
        List<AssetReversalView> assets = mapper.assetReversalsByOrder(o.getId()).stream()
                .map(a -> new AssetReversalView(a.getId(), a.getAssetId(), a.getFromState(), a.getToState(), a.getReason(), a.getCreatedAt()))
                .toList();
        return new AfterSalesOrderView(
                o.getId(), o.getType().name(), o.getSourceTicketId(), o.getSourcePurchaseOrderId(),
                o.getSourceAssetId(), o.getStatus().name(), o.isInWarranty(), o.getReason(),
                o.getRejectReason(), o.getCloseNote(), o.getCreatedBy(), o.getCreatedAt(),
                o.getClosedAt(), o.getVersion(), costs, assets
        );
    }

    private static BigDecimal zeroIfNull(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String money(BigDecimal v) {
        return zeroIfNull(v).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private String safeJson(Object obj) {
        try {
            return json.writeValueAsString(obj);
        } catch (Exception ex) {
            return "{}";
        }
    }
}
