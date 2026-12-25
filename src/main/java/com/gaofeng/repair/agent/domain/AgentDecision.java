package com.gaofeng.repair.agent.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class AgentDecision {
    private String id;
    private String proposalId;
    private Long decidedBy;
    private String decision;
    private String reason;
    private Instant decidedAt;
    private String businessRef;
}
