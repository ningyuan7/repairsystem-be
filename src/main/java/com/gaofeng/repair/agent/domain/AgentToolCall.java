package com.gaofeng.repair.agent.domain;

import lombok.Data;
import java.time.Instant;

@Data
public class AgentToolCall {
    private String id;
    private String sessionId;
    private String traceId;
    private String toolName;
    private String argsDigest;
    private String status;
    private int durationMs;
    private int resultBytes;
    private Instant createdAt;
}
