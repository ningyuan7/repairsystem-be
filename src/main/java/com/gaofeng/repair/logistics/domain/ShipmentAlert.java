package com.gaofeng.repair.logistics.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class ShipmentAlert {
    private Long id;
    private Long shipmentId;
    private String alertType;
    private String severity;
    private String message;
    private String status;
    private Instant createdAt;
    private Instant resolvedAt;
    private Long resolvedBy;
}
