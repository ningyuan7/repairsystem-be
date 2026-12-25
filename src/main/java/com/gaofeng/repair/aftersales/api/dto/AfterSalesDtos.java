package com.gaofeng.repair.aftersales.api.dto;

import com.gaofeng.repair.aftersales.domain.AfterSalesType;
import jakarta.validation.constraints.*;

import java.time.Instant;
import java.util.List;

public final class AfterSalesDtos {
    private AfterSalesDtos() {}

    public record CreateAfterSalesInput(
            @NotNull AfterSalesType type,
            @NotNull Long sourceTicketId,
            Long sourcePurchaseOrderId,
            Long sourceAssetId,
            Long purchaseItemId,
            @Min(1) @Max(999) Integer qty,
            @NotBlank @Size(max = 500) String reason
    ) {}

    public record VersionOnlyInput(
            @NotNull @Min(0) Integer expectedVersion
    ) {}

    public record RejectInput(
            @NotNull @Min(0) Integer expectedVersion,
            @NotBlank @Size(max = 500) String reason
    ) {}

    public record CloseInput(
            @NotNull @Min(0) Integer expectedVersion,
            @Size(max = 500) String note
    ) {}

    public record CostReversalView(
            Long id,
            String costType,
            String amount,
            String reason,
            Instant createdAt
    ) {}

    public record AssetReversalView(
            Long id,
            Long assetId,
            String fromState,
            String toState,
            String reason,
            Instant createdAt
    ) {}

    public record AfterSalesOrderView(
            Long id,
            String type,
            Long sourceTicketId,
            Long sourcePurchaseOrderId,
            Long sourceAssetId,
            String status,
            boolean inWarranty,
            String reason,
            String rejectReason,
            String closeNote,
            Long createdBy,
            Instant createdAt,
            Instant closedAt,
            int version,
            List<CostReversalView> costReversals,
            List<AssetReversalView> assetReversals
    ) {}

    public record WarrantyView(
            String categoryCode,
            int partsDays,
            int laborDays,
            Instant partsExpiresAt,
            Instant laborExpiresAt,
            boolean partsInWarranty,
            boolean laborInWarranty,
            boolean inWarranty
    ) {}

    public record ReconcileConsistencyReport(
            boolean consistent,
            List<Long> inconsistentAssetIds,
            List<Long> missingCostReversalOrderIds
    ) {}
}
