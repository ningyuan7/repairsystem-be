package com.gaofeng.repair.logistics.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class Shipment {
    private Long id;
    private ShipmentDirection direction;
    private Long purchaseOrderId;
    private Long afterSalesOrderId;
    private CarrierCode carrierCode;
    private String waybillNo;
    private int parcelCount;
    private NormalizedState state;
    private NormalizedState projectedState;
    private Instant eta;
    private Instant lastEventTime;
    private int version;
    private Instant createdAt;
    private Instant updatedAt;
}
