package com.gaofeng.repair.agent.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class AgentProposal {
    private String id;
    private String sessionId;
    private Long ticketId;
    private String kind;
    private String payloadJson;
    private String confidence;
    private String status;
    private boolean shadow;
    private Instant expiresAt;
    private Instant createdAt;
}
