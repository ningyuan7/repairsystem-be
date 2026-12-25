package com.gaofeng.repair.agent.api;

import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.agent.api.dto.AgentDtos.*;
import com.gaofeng.repair.agent.service.AgentProposalDecisionService;
import com.gaofeng.repair.agent.service.AgentSessionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 浏览器 ↔ Java 的 Agent 助手 REST + SSE 控制器（全部走现有会话鉴权，默认开关关闭）。
 */
@RestController
@RequestMapping("/api/v1/agent")
@RequiredArgsConstructor
public class AgentController {

    private final AgentSessionService sessionService;
    private final AgentProposalDecisionService proposalDecisionService;

    @PostMapping("/sessions")
    public ResponseEntity<AgentSessionResponse> createSession(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody(required = false) CreateSessionRequest body
    ) {
        return ResponseEntity.status(201).body(sessionService.createSession(RepairAccess.userId(jwt), body));
    }

    @GetMapping("/sessions/{id}")
    public AgentSessionDetailResponse getSession(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        return sessionService.getSession(RepairAccess.userId(jwt), id);
    }

    @GetMapping(value = "/sessions/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId
    ) {
        return sessionService.subscribeEvents(RepairAccess.userId(jwt), id, lastEventId);
    }

    @PostMapping("/sessions/{id}/messages")
    public ResponseEntity<MessageAcceptedResponse> sendMessage(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @Valid @RequestBody SendMessageRequest body
    ) {
        return ResponseEntity.accepted().body(sessionService.sendMessage(RepairAccess.userId(jwt), id, body));
    }

    @PostMapping("/proposals/{id}/decide")
    public DecideProposalResponse decideProposal(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @Valid @RequestBody DecideProposalRequest body
    ) {
        return proposalDecisionService.decide(RepairAccess.userId(jwt), id, body);
    }

    @DeleteMapping("/sessions/{id}")
    public ResponseEntity<Void> closeSession(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        sessionService.closeSession(RepairAccess.userId(jwt), id);
        return ResponseEntity.noContent().build();
    }
}
