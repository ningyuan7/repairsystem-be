package com.gaofeng.repair.aftersales.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class OutboxEvent {
    private String id;
    private String aggregateType;
    private String aggregateId;
    private String eventType;
    private String payload;
    private String status;
    private Instant createdAt;
    private Instant processedAt;
}
