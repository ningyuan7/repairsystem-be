package com.gaofeng.repair.logistics.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class ShipmentEvent {
    private Long id;
    private Long shipmentId;
    private Long parcelId;
    private int parcelSeq;
    private CarrierCode carrierCode;
    private String rawStatus;
    private Instant eventTime;
    private Instant ingestTime;
    private String location;
    private String idempotencyKey;
    private NormalizedState normalizedState;
    private String mapVersion;
    private boolean outOfOrder;
    private boolean late;
    private String receivedBy;
}
