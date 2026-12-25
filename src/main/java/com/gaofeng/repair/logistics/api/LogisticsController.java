package com.gaofeng.repair.logistics.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.common.IdempotencyService;
import com.gaofeng.repair.logistics.api.dto.LogisticsDtos.*;
import com.gaofeng.repair.logistics.service.LogisticsService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/repair/logistics")
@RequiredArgsConstructor
public class LogisticsController {

    private final LogisticsService service;
    private final IdempotencyService idempotency;

    @PostMapping("/purchase-orders/{id}/shipments")
    public ResponseEntity<JsonNode> create(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody CreateShipmentInput body
    ) {
        long actor = RepairAccess.userId(jwt);
        return idempotency.execute(actor, "purchase:" + id + ":shipment-create", key, body, 201,
                () -> service.createShipment(actor, id, body));
    }

    @GetMapping("/purchase-orders/{id}/shipments")
    public List<ShipmentSummaryView> listForOrder(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        return service.shipmentsForPurchaseOrder(RepairAccess.userId(jwt), id);
    }

    @GetMapping("/shipments/{id}")
    public ShipmentDetailView detail(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        return service.detail(RepairAccess.userId(jwt), id);
    }

    @PostMapping("/shipments/{id}/events")
    public IngestResult pushEvents(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable long id,
            @Valid @RequestBody List<@Valid PushEventInput> body
    ) {
        return service.pushEvents(RepairAccess.userId(jwt), id, body);
    }

    @PostMapping("/shipments/{id}/simulate")
    public IngestResult simulate(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable long id,
            @Valid @RequestBody SimulateInput body
    ) {
        return service.simulate(RepairAccess.userId(jwt), id, body.scenario());
    }

    @PostMapping("/shipments/{id}/overrides")
    public ShipmentDetailView overrideState(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable long id,
            @Valid @RequestBody OverrideInput body
    ) {
        return service.applyOverride(RepairAccess.userId(jwt), id, body);
    }

    @PostMapping("/shipments/{id}/overrides/{overrideId}/revoke")
    public ShipmentDetailView revokeOverride(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable long id,
            @PathVariable long overrideId
    ) {
        return service.revokeOverride(RepairAccess.userId(jwt), id, overrideId);
    }

    @PostMapping("/shipments/reconcile")
    public ReconcileSummary reconcile(@AuthenticationPrincipal Jwt jwt) {
        return service.reconcileManual(RepairAccess.userId(jwt));
    }

    @GetMapping("/arrival-drafts")
    public List<ArrivalDraftView> arrivalDrafts(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String status
    ) {
        return service.listArrivalDrafts(RepairAccess.userId(jwt), status);
    }

    @PostMapping("/arrival-drafts/{id}/confirm")
    public ResponseEntity<JsonNode> confirmArrivalDraft(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody ConfirmDraftInput body
    ) {
        long actor = RepairAccess.userId(jwt);
        return idempotency.execute(actor, "arrival-draft:" + id + ":confirm", key, body, 200,
                () -> service.confirmArrivalDraft(actor, id, key, body));
    }
}
