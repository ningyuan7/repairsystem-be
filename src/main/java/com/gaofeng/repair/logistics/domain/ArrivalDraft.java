package com.gaofeng.repair.logistics.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class ArrivalDraft {
    private Long id;
    private Long shipmentId;
    private Long purchaseOrderId;
    private String status;
    private Instant deliveredAt;
    private String receivedBy;
    private int parcelCount;
    private String note;
    private Long confirmedReceiptId;
    private Long confirmedBy;
    private Instant confirmedAt;
    private Instant createdAt;
    private Instant updatedAt;
}
