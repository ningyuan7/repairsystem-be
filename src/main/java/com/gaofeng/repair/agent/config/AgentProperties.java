package com.gaofeng.repair.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "repair.agent")
public class AgentProperties {
    private boolean enabled = false;
    private String baseUrl = "";
    private String sharedSecret = "";
    private int tokenTtlSeconds = 300;
    private int maxSteps = 8;
    private int timeoutSeconds = 60;
    private int perMinuteLimit = 5;
    private int dailyLimit = 100;
    private int redisDatabase = 9;
    private boolean shadow = false;
}
