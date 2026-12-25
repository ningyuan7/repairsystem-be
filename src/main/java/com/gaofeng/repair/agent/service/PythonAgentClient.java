package com.gaofeng.repair.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gaofeng.repair.access.domain.Role;
import com.gaofeng.repair.agent.config.AgentProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Java → Python FastAPI Agent 服务的 HTTP + SSE 客户端。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PythonAgentClient {

    private final AgentProperties properties;
    private final ObjectMapper json;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public void streamMessage(
            String sessionId,
            String traceId,
            String messageId,
            long userId,
            Role role,
            Long ticketId,
            String content,
            String agentToken,
            boolean shadow,
            BiConsumer<String, JsonNode> onEvent
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("trace_id", traceId);
        body.put("message_id", messageId);
        body.put("user", Map.of("id", Long.toString(userId), "role", role.name()));
        body.put("ticket_id", ticketId == null ? null : Long.toString(ticketId));
        body.put("content", content);
        body.put("agent_token", agentToken);
        body.put("shadow", shadow);

        postSse("/v1/sessions/" + sessionId + "/messages", body, onEvent);
    }

    public void streamResume(
            String sessionId,
            String traceId,
            String proposalId,
            String decision,
            String reason,
            BiConsumer<String, JsonNode> onEvent
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("trace_id", traceId);
        body.put("proposal_id", proposalId);
        body.put("decision", decision);
        body.put("reason", reason);

        postSse("/v1/sessions/" + sessionId + "/resume", body, onEvent);
    }

    public void cancel(String sessionId, String traceId) {
        try {
            String base = resolveBaseUrl();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(base + "/v1/sessions/" + sessionId + "/cancel"))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .header("X-Agent-Shared-Secret", safeSecret())
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("trace_id", traceId))))
                    .build();
            httpClient.send(req, HttpResponse.BodyHandlers.discarding());
        } catch (Exception ex) {
            log.warn("Cancel python agent session failed sessionId={} err={}", sessionId, ex.getMessage());
        }
    }

    private void postSse(String path, Map<String, Object> body, BiConsumer<String, JsonNode> onEvent) {
        try {
            String base = resolveBaseUrl();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(base + path))
                    .timeout(Duration.ofSeconds(Math.max(10, properties.getTimeoutSeconds())))
                    .header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream")
                    .header("X-Agent-Shared-Secret", safeSecret())
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                    .build();

            HttpResponse<java.io.InputStream> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() >= 400) {
                onEvent.accept("error", json.valueToTree(Map.of("code", "UPSTREAM_ERROR", "message", "助手服务暂不可用(" + resp.statusCode() + ")")));
                return;
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
                String currentEvent = "token";
                StringBuilder dataBuf = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("event:")) {
                        currentEvent = line.substring(6).strip();
                    } else if (line.startsWith("data:")) {
                        if (!dataBuf.isEmpty()) {
                            dataBuf.append('\n');
                        }
                        dataBuf.append(line.substring(5).strip());
                    } else if (line.isBlank() && !dataBuf.isEmpty()) {
                        try {
                            onEvent.accept(currentEvent, json.readTree(dataBuf.toString()));
                        } catch (Exception parseEx) {
                            log.warn("Invalid SSE JSON from python event={}", currentEvent);
                        }
                        dataBuf.setLength(0);
                        currentEvent = "token";
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("Python agent SSE stream failed path={} err={}", path, ex.getMessage());
            onEvent.accept("error", json.valueToTree(Map.of("code", "UPSTREAM_ERROR", "message", "助手推理连接中断，请稍后重试")));
        }
    }

    private String resolveBaseUrl() {
        String configured = properties.getBaseUrl();
        if (configured == null || configured.isBlank()) {
            return "http" + "://localhost:8602";
        }
        return configured.replaceAll("/+$", "");
    }

    private String safeSecret() {
        return properties.getSharedSecret() == null ? "" : properties.getSharedSecret();
    }
}
