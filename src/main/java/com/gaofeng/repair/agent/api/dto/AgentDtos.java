package com.gaofeng.repair.agent.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class AgentDtos {
    private AgentDtos() {}

    public record CreateSessionRequest(Long ticketId) {}

    public record AgentSessionResponse(
            String id,
            Long ticketId,
            String status,
            String traceId,
            Instant createdAt,
            Instant lastActiveAt
    ) {}

    public record AgentMessageView(
            String id,
            int seq,
            String role,
            String content,
            Instant createdAt
    ) {}

    public record AgentProposalView(
            @JsonProperty("proposal_id") String proposalId,
            String kind,
            @JsonProperty("ticket_id") Long ticketId,
            String confidence,
            String status,
            @JsonProperty("expires_at") Instant expiresAt,
            Object payload
    ) {}

    public record AgentSessionDetailResponse(
            AgentSessionResponse session,
            List<AgentMessageView> messages,
            List<AgentProposalView> proposals
    ) {}

    public record SendMessageRequest(
            @NotBlank @Size(max = 2000) String content
    ) {}

    public record MessageAcceptedResponse(
            String messageId,
            String traceId
    ) {}

    public record DecideProposalRequest(
            @NotBlank String decision,
            @Size(max = 500) String reason
    ) {}

    public record DecideProposalResponse(
            String proposalId,
            String decision,
            String reason,
            Instant decidedAt,
            String businessRef
    ) {}

    public record ToolInvokeRequest(
            @JsonProperty("trace_id") String traceId,
            @JsonProperty("call_id") String callId,
            Map<String, Object> arguments
    ) {}

    public record ToolInvokeMeta(
            @JsonProperty("duration_ms") long durationMs,
            int rows
    ) {}

    public record ToolError(
            String code,
            String message
    ) {}

    public record ToolInvokeResponse(
            boolean ok,
            Object data,
            Boolean truncated,
            @JsonProperty("next_cursor") String nextCursor,
            ToolInvokeMeta meta,
            ToolError error
    ) {
        public static ToolInvokeResponse success(Object data, boolean truncated, String nextCursor, long durationMs, int rows) {
            return new ToolInvokeResponse(true, data, truncated, nextCursor, new ToolInvokeMeta(durationMs, rows), null);
        }

        public static ToolInvokeResponse failure(String code, String message) {
            return new ToolInvokeResponse(false, null, null, null, null, new ToolError(code, message));
        }
    }
}
