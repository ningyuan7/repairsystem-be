package com.gaofeng.repair.agent.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class AgentSession {
    private String id;
    private Long userId;
    private Long ticketId;
    private AgentSessionStatus status;
    private String traceId;
    private Instant createdAt;
    private Instant lastActiveAt;
}
