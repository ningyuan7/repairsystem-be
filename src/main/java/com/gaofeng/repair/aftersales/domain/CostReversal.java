package com.gaofeng.repair.aftersales.domain;

import lombok.Data;
import java.math.BigDecimal;
import java.time.Instant;

@Data
public class CostReversal {
    private Long id;
    private Long originalTicketId;
    private Long originalPurchaseOrderId;
    private String costType;
    private Long afterSalesOrderId;
    private BigDecimal amount;
    private String reason;
    private Instant createdAt;
}
