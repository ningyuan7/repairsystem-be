package com.gaofeng.repair.aftersales.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.aftersales.api.dto.AfterSalesDtos.*;
import com.gaofeng.repair.aftersales.service.AfterSalesService;
import com.gaofeng.repair.common.IdempotencyService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/repair/after-sales")
@RequiredArgsConstructor
public class AfterSalesController {

    private final AfterSalesService service;
    private final IdempotencyService idempotency;

    @GetMapping("/warranty/tickets/{ticketId}")
    public WarrantyView warranty(@AuthenticationPrincipal Jwt jwt, @PathVariable long ticketId) {
        return service.evaluateTicketWarranty(RepairAccess.userId(jwt), ticketId, null);
    }

    @PostMapping("/orders")
    public ResponseEntity<JsonNode> create(
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody CreateAfterSalesInput body
    ) {
        long actor = RepairAccess.userId(jwt);
        return idempotency.execute(actor, "aftersales:create", key, body, 201,
                () -> service.create(actor, body));
    }

    @GetMapping("/orders")
    public List<AfterSalesOrderView> list(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long ticketId
    ) {
        return service.list(RepairAccess.userId(jwt), status, ticketId);
    }

    @GetMapping("/orders/{id}")
    public AfterSalesOrderView detail(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        return service.detail(RepairAccess.userId(jwt), id);
    }

    @PostMapping("/orders/{id}/review")
    public ResponseEntity<JsonNode> review(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody VersionOnlyInput body
    ) {
        long actor = RepairAccess.userId(jwt);
        return idempotency.execute(actor, "aftersales:" + id + ":review", key, body, 200,
                () -> service.review(actor, id, body));
    }

    @PostMapping("/orders/{id}/approve")
    public ResponseEntity<JsonNode> approve(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody VersionOnlyInput body
    ) {
        long actor = RepairAccess.userId(jwt);
        return idempotency.execute(actor, "aftersales:" + id + ":approve", key, body, 200,
                () -> service.approve(actor, id, body));
    }

    @PostMapping("/orders/{id}/reject")
    public ResponseEntity<JsonNode> reject(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody RejectInput body
    ) {
        long actor = RepairAccess.userId(jwt);
        return idempotency.execute(actor, "aftersales:" + id + ":reject", key, body, 200,
                () -> service.reject(actor, id, body));
    }

    @PostMapping("/orders/{id}/start")
    public ResponseEntity<JsonNode> start(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody VersionOnlyInput body
    ) {
        long actor = RepairAccess.userId(jwt);
        return idempotency.execute(actor, "aftersales:" + id + ":start", key, body, 200,
                () -> service.startProgress(actor, id, body));
    }

    @PostMapping("/orders/{id}/close")
    public ResponseEntity<JsonNode> close(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody CloseInput body
    ) {
        long actor = RepairAccess.userId(jwt);
        return idempotency.execute(actor, "aftersales:" + id + ":close", key, body, 200,
                () -> service.close(actor, id, body));
    }

    @PostMapping("/reconcile")
    public ReconcileConsistencyReport reconcile(@AuthenticationPrincipal Jwt jwt) {
        return service.reconcileConsistency(RepairAccess.userId(jwt));
    }
}
