package com.gaofeng.repair.aftersales.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class AfterSalesOrder {
    private Long id;
    private AfterSalesType type;
    private Long sourceTicketId;
    private Long sourcePurchaseOrderId;
    private Long sourceAssetId;
    private AfterSalesStatus status;
    private boolean inWarranty;
    private String reason;
    private String rejectReason;
    private String closeNote;
    private Long createdBy;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant closedAt;
    private int version;
}
