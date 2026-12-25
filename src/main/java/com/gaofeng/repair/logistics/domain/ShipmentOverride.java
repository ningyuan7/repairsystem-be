package com.gaofeng.repair.logistics.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class ShipmentOverride {
    private Long id;
    private Long shipmentId;
    private NormalizedState targetState;
    private NormalizedState overriddenProjectedState;
    private String reason;
    private Long operatorId;
    private Instant createdAt;
    private Instant revokedAt;
}
