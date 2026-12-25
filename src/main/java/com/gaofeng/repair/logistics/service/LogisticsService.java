package com.gaofeng.repair.logistics.service;

import com.gaofeng.repair.access.service.AccessService;
import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.common.RepairException;
import com.gaofeng.repair.logistics.api.dto.LogisticsDtos.*;
import com.gaofeng.repair.logistics.domain.*;
import com.gaofeng.repair.logistics.mapper.LogisticsMapper;
import com.gaofeng.repair.logistics.service.ShipmentProjectionEngine.ParcelProjection;
import com.gaofeng.repair.logistics.service.ShipmentProjectionEngine.ProjectionAlert;
import com.gaofeng.repair.logistics.service.ShipmentProjectionEngine.ProjectionResult;
import com.gaofeng.repair.logistics.service.ShipmentProjectionEngine.ReconcileAlert;
import com.gaofeng.repair.logistics.simulator.CarrierAdapter;
import com.gaofeng.repair.logistics.simulator.SimulatedCarrierRegistry;
import com.gaofeng.repair.procurement.api.dto.ProcurementDtos.OrderResult;
import com.gaofeng.repair.procurement.domain.PurchaseOrder;
import com.gaofeng.repair.procurement.domain.PurchaseStatus;
import com.gaofeng.repair.procurement.service.ProcurementService;
import com.gaofeng.repair.procurement.service.PurchaseAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

@Service
@RequiredArgsConstructor
public class LogisticsService {

    private final LogisticsMapper mapper;
    private final ShipmentProjectionEngine projectionEngine;
    private final SimulatedCarrierRegistry carrierRegistry;
    private final PurchaseAccess purchaseAccess;
    private final ProcurementService procurementService;
    private final RepairAccess access;
    private final AccessService audit;

    @Transactional
    public ShipmentDetailView createShipment(long actor, long purchaseOrderId, CreateShipmentInput input) {
        PurchaseOrder order = purchaseAccess.hq(actor, purchaseOrderId);
        if (order.getStatus() != PurchaseStatus.ORDERED && order.getStatus() != PurchaseStatus.PARTIALLY_RECEIVED) {
            throw new RepairException(409, "INVALID_PURCHASE_STATUS", "仅已下单或部分到货的采购单可创建运单");
        }
        Shipment shipment = new Shipment();
        shipment.setDirection(ShipmentDirection.FORWARD);
        shipment.setPurchaseOrderId(purchaseOrderId);
        shipment.setCarrierCode(input.carrierCode());
        shipment.setWaybillNo(input.waybillNo().strip());
        shipment.setParcelCount(input.parcelCount());
        shipment.setState(NormalizedState.CREATED);
        shipment.setProjectedState(NormalizedState.CREATED);
        shipment.setEta(input.eta());
        try {
            mapper.insertShipment(shipment);
        } catch (DuplicateKeyException ex) {
            throw new RepairException(409, "WAYBILL_EXISTS", "该承运商运单号已存在");
        }
        for (int seq = 1; seq <= input.parcelCount(); seq++) {
            ShipmentParcel parcel = new ShipmentParcel();
            parcel.setShipmentId(shipment.getId());
            parcel.setSeq(seq);
            parcel.setState(NormalizedState.CREATED);
            mapper.insertParcel(parcel);
        }
        audit.audit(actor, "SHIPMENT_CREATE", "SHIPMENT", Long.toString(shipment.getId()),
                Map.of("purchaseOrderId", purchaseOrderId, "carrierCode", input.carrierCode().name(), "waybillNo", shipment.getWaybillNo()));
        return detail(actor, shipment.getId());
    }

    @Transactional(readOnly = true)
    public List<ShipmentSummaryView> shipmentsForPurchaseOrder(long actor, long purchaseOrderId) {
        purchaseAccess.visible(actor, purchaseOrderId);
        return mapper.shipmentsForPurchaseOrder(purchaseOrderId).stream()
                .map(this::summaryView)
                .toList();
    }

    @Transactional(readOnly = true)
    public ShipmentDetailView detail(long actor, long shipmentId) {
        Shipment shipment = requireVisibleShipment(actor, shipmentId);
        List<ParcelView> parcels = mapper.parcels(shipmentId).stream()
                .map(p -> new ParcelView(p.getId(), p.getSeq(), p.getState().name(), p.getDeliveredAt(), p.getReceivedBy()))
                .toList();
        List<EventView> events = mapper.events(shipmentId).stream()
                .map(e -> new EventView(e.getId(), e.getParcelSeq(), e.getCarrierCode().name(), e.getRawStatus(),
                        e.getNormalizedState().name(), e.getEventTime(), e.getIngestTime(), e.getLocation(),
                        e.isOutOfOrder(), e.isLate(), e.getReceivedBy()))
                .toList();
        List<OverrideView> overrides = mapper.overrides(shipmentId).stream()
                .map(o -> new OverrideView(o.getId(), o.getTargetState().name(), o.getOverriddenProjectedState().name(),
                        o.getReason(), o.getOperatorId(), o.getCreatedAt(), o.getRevokedAt()))
                .toList();
        List<AlertView> alerts = mapper.alerts(shipmentId).stream()
                .map(a -> new AlertView(a.getId(), a.getAlertType(), a.getSeverity(), a.getMessage(), a.getStatus(), a.getCreatedAt()))
                .toList();
        ArrivalDraft draft = mapper.arrivalDraftByShipment(shipmentId);
        return new ShipmentDetailView(summaryView(shipment), parcels, events, overrides, alerts, draft == null ? null : draftView(draft));
    }

    @Transactional
    public IngestResult pushEvents(long actor, long shipmentId, List<PushEventInput> inputs) {
        Shipment peek = requireVisibleShipment(actor, shipmentId);
        access.hq(actor);
        List<CarrierAdapter.RawEvent> rawEvents = inputs.stream()
                .map(i -> new CarrierAdapter.RawEvent(i.parcelSeq(), i.rawStatus(), i.eventTime(), i.location(), i.receivedBy()))
                .toList();
        return ingestRawEvents(peek.getId(), rawEvents, Instant.now());
    }

    @Transactional
    public IngestResult simulate(long actor, long shipmentId, String scenario) {
        Shipment peek = requireVisibleShipment(actor, shipmentId);
        access.hq(actor);
        List<CarrierAdapter.RawEvent> rawEvents = carrierRegistry.simulateScenario(
                peek.getCarrierCode(),
                peek.getWaybillNo(),
                peek.getParcelCount(),
                scenario,
                Instant.now().minusSeconds(21600)
        );
        return ingestRawEvents(peek.getId(), rawEvents, Instant.now());
    }

    @Transactional
    public IngestResult ingestRawEvents(long shipmentId, List<CarrierAdapter.RawEvent> rawEvents, Instant ingestNow) {
        Shipment shipment = mapper.lockShipment(shipmentId);
        if (shipment == null) {
            throw RepairException.missing();
        }
        Instant currentMaxEventTime = shipment.getLastEventTime();
        CarrierAdapter adapter = carrierRegistry.adapter(shipment.getCarrierCode());

        int inserted = 0;
        int duplicates = 0;
        for (CarrierAdapter.RawEvent raw : rawEvents) {
            int seq = Math.max(1, Math.min(shipment.getParcelCount(), raw.parcelSeq()));
            ShipmentParcel parcel = mapper.parcelBySeq(shipmentId, seq);
            String location = raw.location() == null ? "" : raw.location().strip();
            String idemKey = ShipmentProjectionEngine.idempotencyKey(
                    shipment.getCarrierCode().name(),
                    shipment.getWaybillNo(),
                    seq,
                    raw.rawStatus(),
                    raw.eventTime(),
                    location
            );
            NormalizedState normalized = resolveNormalizedState(shipment.getCarrierCode(), raw.rawStatus(), adapter);
            boolean outOfOrder = currentMaxEventTime != null && raw.eventTime() != null && raw.eventTime().isBefore(currentMaxEventTime);
            boolean late = ShipmentProjectionEngine.isLateEvent(raw.eventTime(), ingestNow);

            ShipmentEvent ev = new ShipmentEvent();
            ev.setShipmentId(shipmentId);
            ev.setParcelId(parcel == null ? null : parcel.getId());
            ev.setParcelSeq(seq);
            ev.setCarrierCode(shipment.getCarrierCode());
            ev.setRawStatus(raw.rawStatus().strip());
            ev.setEventTime(raw.eventTime());
            ev.setIngestTime(ingestNow);
            ev.setLocation(location);
            ev.setIdempotencyKey(idemKey);
            ev.setNormalizedState(normalized);
            ev.setMapVersion("v1");
            ev.setOutOfOrder(outOfOrder);
            ev.setLate(late);
            ev.setReceivedBy(raw.receivedBy());

            int rows = mapper.insertEventIgnore(ev);
            if (rows == 1) {
                inserted++;
                if (raw.eventTime() != null && (currentMaxEventTime == null || raw.eventTime().isAfter(currentMaxEventTime))) {
                    currentMaxEventTime = raw.eventTime();
                }
            } else {
                duplicates++;
            }
        }

        ProjectionResult proj = recomputeAndPersist(shipment);
        boolean draftCreated = false;
        if (proj.readyForArrivalDraft() && shipment.getPurchaseOrderId() != null && mapper.arrivalDraftByShipment(shipmentId) == null) {
            ArrivalDraft draft = new ArrivalDraft();
            draft.setShipmentId(shipmentId);
            draft.setPurchaseOrderId(shipment.getPurchaseOrderId());
            draft.setDeliveredAt(proj.lastEventTime() != null ? proj.lastEventTime() : ingestNow);
            String receiver = proj.parcelDetails().values().stream()
                    .map(ParcelProjection::receivedBy)
                    .filter(s -> s != null && !s.isBlank())
                    .findFirst()
                    .orElse("承运商签收人");
            draft.setReceivedBy(receiver);
            draft.setParcelCount(shipment.getParcelCount());
            draft.setNote("运单 " + shipment.getWaybillNo() + " 全部包裹已签收，等待人工核对确认到货");
            mapper.insertArrivalDraft(draft);
            draftCreated = draft.getId() != null;
        }

        return new IngestResult(
                rawEvents.size(),
                inserted,
                duplicates,
                proj.effectiveState().name(),
                proj.projectedState().name(),
                draftCreated
        );
    }

    @Transactional
    public ShipmentDetailView applyOverride(long actor, long shipmentId, OverrideInput input) {
        access.hq(actor);
        Shipment shipment = mapper.lockShipment(shipmentId);
        if (shipment == null) {
            throw RepairException.missing();
        }
        if (input.targetState() == NormalizedState.UNKNOWN) {
            throw RepairException.invalid("人工覆盖目标状态不能为 UNKNOWN");
        }
        ShipmentOverride existing = mapper.activeOverride(shipmentId);
        if (existing != null) {
            mapper.revokeOverride(existing.getId(), shipmentId);
        }
        ShipmentOverride override = new ShipmentOverride();
        override.setShipmentId(shipmentId);
        override.setTargetState(input.targetState());
        override.setOverriddenProjectedState(shipment.getProjectedState());
        override.setReason(input.reason().strip());
        override.setOperatorId(actor);
        mapper.insertOverride(override);
        recomputeAndPersist(shipment);
        audit.audit(actor, "SHIPMENT_OVERRIDE", "SHIPMENT", Long.toString(shipmentId),
                Map.of("targetState", input.targetState().name(), "reason", override.getReason()));
        return detail(actor, shipmentId);
    }

    @Transactional
    public ShipmentDetailView revokeOverride(long actor, long shipmentId, long overrideId) {
        access.hq(actor);
        Shipment shipment = mapper.lockShipment(shipmentId);
        if (shipment == null) {
            throw RepairException.missing();
        }
        if (mapper.revokeOverride(overrideId, shipmentId) != 1) {
            throw RepairException.missing();
        }
        recomputeAndPersist(shipment);
        audit.audit(actor, "SHIPMENT_OVERRIDE_REVOKE", "SHIPMENT", Long.toString(shipmentId),
                Map.of("overrideId", overrideId));
        return detail(actor, shipmentId);
    }

    @Scheduled(fixedDelay = 1800000L)
    @Transactional
    public void scheduledReconcile() {
        reconcileAllStale(Instant.now());
    }

    @Transactional
    public ReconcileSummary reconcileManual(long actor) {
        access.hq(actor);
        return reconcileAllStale(Instant.now());
    }

    @Transactional
    public ReconcileSummary reconcileAllStale(Instant now) {
        Instant watermark = now.minus(ShipmentProjectionEngine.STALE_WATERMARK);
        List<Shipment> stale = mapper.staleNonTerminalShipments(watermark);
        int backfilled = 0;
        int alertsCreated = 0;
        for (Shipment s : stale) {
            CarrierAdapter adapter = carrierRegistry.adapter(s.getCarrierCode());
            List<CarrierAdapter.RawEvent> pulled = adapter.pullEvents(s.getWaybillNo(), null);
            if (!pulled.isEmpty()) {
                IngestResult res = ingestRawEvents(s.getId(), pulled, now);
                backfilled += res.insertedCount();
            }
            Shipment refreshed = mapper.shipment(s.getId());
            List<ShipmentEvent> events = mapper.events(s.getId());
            for (ReconcileAlert alert : projectionEngine.evaluateReconcileAlerts(refreshed, events, now)) {
                if (insertAlertIfNotOpen(s.getId(), alert.type(), alert.severity(), alert.message())) {
                    alertsCreated++;
                }
            }
        }
        return new ReconcileSummary(stale.size(), backfilled, alertsCreated);
    }

    @Transactional(readOnly = true)
    public List<ArrivalDraftView> listArrivalDrafts(long actor, String status) {
        List<ArrivalDraft> all = mapper.listArrivalDrafts(status);
        List<ArrivalDraftView> visible = new ArrayList<>();
        for (ArrivalDraft d : all) {
            try {
                purchaseAccess.visible(actor, d.getPurchaseOrderId());
                visible.add(draftView(d));
            } catch (RepairException ignored) {
                // 非可见门店的草稿直接过滤
            }
        }
        return visible;
    }

    @Transactional
    public OrderResult confirmArrivalDraft(long actor, long draftId, String idempotencyKey, ConfirmDraftInput input) {
        ArrivalDraft draft = mapper.arrivalDraft(draftId);
        if (draft == null) {
            throw RepairException.missing();
        }
        if (!"PENDING".equals(draft.getStatus())) {
            throw new RepairException(409, "DRAFT_ALREADY_PROCESSED", "该到货待确认草稿已处理");
        }
        OrderResult result = procurementService.receive(actor, draft.getPurchaseOrderId(), idempotencyKey, input.receipt());
        mapper.markArrivalDraftConfirmed(draftId, result.receiptId(), actor);
        return result;
    }

    private ProjectionResult recomputeAndPersist(Shipment shipment) {
        List<ShipmentEvent> events = mapper.events(shipment.getId());
        ShipmentOverride activeOverride = mapper.activeOverride(shipment.getId());
        ProjectionResult proj = projectionEngine.project(
                shipment.getParcelCount(),
                shipment.getDirection(),
                events,
                activeOverride
        );

        for (ParcelProjection p : proj.parcelDetails().values()) {
            ShipmentParcel row = new ShipmentParcel();
            row.setShipmentId(shipment.getId());
            row.setSeq(p.seq());
            row.setState(p.state());
            row.setDeliveredAt(p.deliveredAt());
            row.setReceivedBy(p.receivedBy());
            mapper.updateParcel(row);
        }

        shipment.setProjectedState(proj.projectedState());
        shipment.setState(proj.effectiveState());
        shipment.setLastEventTime(proj.lastEventTime());
        if (mapper.updateShipment(shipment) != 1) {
            throw new RepairException(409, "VERSION_CONFLICT", "运单状态已更新，请刷新后重试");
        }
        shipment.setVersion(shipment.getVersion() + 1);

        for (ProjectionAlert alert : proj.alerts()) {
            insertAlertIfNotOpen(shipment.getId(), alert.type(), alert.severity(), alert.message());
        }
        return proj;
    }

    private boolean insertAlertIfNotOpen(long shipmentId, String type, String severity, String message) {
        if (mapper.countOpenAlert(shipmentId, type) > 0) {
            return false;
        }
        ShipmentAlert row = new ShipmentAlert();
        row.setShipmentId(shipmentId);
        row.setAlertType(type);
        row.setSeverity(severity);
        row.setMessage(message);
        mapper.insertAlert(row);
        return true;
    }

    private NormalizedState resolveNormalizedState(CarrierCode carrierCode, String rawStatus, CarrierAdapter adapter) {
        String mapped = mapper.lookupNormalizedStatus(carrierCode.name(), rawStatus == null ? "" : rawStatus.strip());
        if (mapped != null && !mapped.isBlank()) {
            return NormalizedState.valueOf(mapped);
        }
        return adapter.normalize(rawStatus);
    }

    private Shipment requireVisibleShipment(long actor, long shipmentId) {
        Shipment shipment = mapper.shipment(shipmentId);
        if (shipment == null) {
            throw RepairException.missing();
        }
        if (shipment.getPurchaseOrderId() != null) {
            purchaseAccess.visible(actor, shipment.getPurchaseOrderId());
        } else {
            access.hq(actor);
        }
        return shipment;
    }

    private ShipmentSummaryView summaryView(Shipment s) {
        int openAlerts = (int) mapper.alerts(s.getId()).stream().filter(a -> "OPEN".equals(a.getStatus())).count();
        return new ShipmentSummaryView(
                s.getId(),
                s.getDirection().name(),
                s.getPurchaseOrderId(),
                s.getCarrierCode().name(),
                s.getWaybillNo(),
                s.getParcelCount(),
                s.getState().name(),
                s.getProjectedState().name(),
                s.getEta(),
                s.getLastEventTime(),
                s.getVersion(),
                openAlerts
        );
    }

    private ArrivalDraftView draftView(ArrivalDraft d) {
        return new ArrivalDraftView(
                d.getId(),
                d.getShipmentId(),
                d.getPurchaseOrderId(),
                d.getStatus(),
                d.getDeliveredAt(),
                d.getReceivedBy(),
                d.getParcelCount(),
                d.getNote(),
                d.getConfirmedReceiptId(),
                d.getConfirmedAt()
        );
    }
}
