package com.gaofeng.repair.logistics.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class ShipmentParcel {
    private Long id;
    private Long shipmentId;
    private int seq;
    private NormalizedState state;
    private Instant deliveredAt;
    private String receivedBy;
    private Instant updatedAt;
}
