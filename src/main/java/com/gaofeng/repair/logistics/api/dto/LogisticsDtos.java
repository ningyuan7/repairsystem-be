package com.gaofeng.repair.logistics.api.dto;

import com.gaofeng.repair.logistics.domain.CarrierCode;
import com.gaofeng.repair.logistics.domain.NormalizedState;
import com.gaofeng.repair.procurement.api.dto.ProcurementDtos.ReceiptInput;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.time.Instant;
import java.util.List;

public final class LogisticsDtos {
    private LogisticsDtos() {}

    public record CreateShipmentInput(
            @NotNull CarrierCode carrierCode,
            @NotBlank @Size(max = 128) String waybillNo,
            @NotNull @Min(1) @Max(99) Integer parcelCount,
            Instant eta
    ) {}

    public record PushEventInput(
            @NotNull @Min(1) @Max(99) Integer parcelSeq,
            @NotBlank @Size(max = 128) String rawStatus,
            @NotNull Instant eventTime,
            @Size(max = 255) String location,
            @Size(max = 128) String receivedBy
    ) {}

    public record SimulateInput(
            @NotBlank String scenario
    ) {}

    public record OverrideInput(
            @NotNull NormalizedState targetState,
            @NotBlank @Size(max = 500) String reason
    ) {}

    public record ConfirmDraftInput(
            @NotNull @Valid ReceiptInput receipt
    ) {}

    public record ParcelView(
            Long id,
            int seq,
            String state,
            Instant deliveredAt,
            String receivedBy
    ) {}

    public record EventView(
            Long id,
            int parcelSeq,
            String carrierCode,
            String rawStatus,
            String normalizedState,
            Instant eventTime,
            Instant ingestTime,
            String location,
            boolean outOfOrder,
            boolean late,
            String receivedBy
    ) {}

    public record OverrideView(
            Long id,
            String targetState,
            String overriddenProjectedState,
            String reason,
            Long operatorId,
            Instant createdAt,
            Instant revokedAt
    ) {}

    public record AlertView(
            Long id,
            String alertType,
            String severity,
            String message,
            String status,
            Instant createdAt
    ) {}

    public record ShipmentSummaryView(
            Long id,
            String direction,
            Long purchaseOrderId,
            String carrierCode,
            String waybillNo,
            int parcelCount,
            String state,
            String projectedState,
            Instant eta,
            Instant lastEventTime,
            int version,
            int openAlertCount
    ) {}

    public record ShipmentDetailView(
            ShipmentSummaryView shipment,
            List<ParcelView> parcels,
            List<EventView> events,
            List<OverrideView> overrides,
            List<AlertView> alerts,
            ArrivalDraftView arrivalDraft
    ) {}

    public record ArrivalDraftView(
            Long id,
            Long shipmentId,
            Long purchaseOrderId,
            String status,
            Instant deliveredAt,
            String receivedBy,
            int parcelCount,
            String note,
            Long confirmedReceiptId,
            Instant confirmedAt
    ) {}

    public record IngestResult(
            int receivedCount,
            int insertedCount,
            int duplicateCount,
            String effectiveState,
            String projectedState,
            boolean arrivalDraftCreated
    ) {}

    public record ReconcileSummary(
            int scannedShipments,
            int backfilledEvents,
            int generatedAlerts
    ) {}
}
