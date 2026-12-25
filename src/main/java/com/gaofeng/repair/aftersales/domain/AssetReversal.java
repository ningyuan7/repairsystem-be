package com.gaofeng.repair.aftersales.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class AssetReversal {
    private Long id;
    private Long assetId;
    private String fromState;
    private String toState;
    private Long afterSalesOrderId;
    private String reason;
    private Instant createdAt;
}
