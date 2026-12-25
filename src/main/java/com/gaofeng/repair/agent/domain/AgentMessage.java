package com.gaofeng.repair.agent.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class AgentMessage {
    private String id;
    private String sessionId;
    private int seq;
    private String role;
    private String content;
    private Instant createdAt;
}
