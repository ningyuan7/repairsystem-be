package com.gaofeng.repair.logistics;

import com.gaofeng.repair.logistics.domain.NormalizedState;
import com.gaofeng.repair.logistics.domain.Shipment;
import com.gaofeng.repair.logistics.domain.ShipmentEvent;
import com.gaofeng.repair.logistics.service.ShipmentProjectionEngine;
import com.gaofeng.repair.logistics.service.ShipmentProjectionEngine.ReconcileAlert;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证 22-logistics-events.md 第 7 节水位线对账三类告警规则。
 */
class ShipmentReconciliationTest {

    private final ShipmentProjectionEngine engine = new ShipmentProjectionEngine();
    private final Instant now = Instant.parse("2026-12-19T08:00:00Z");

    @Test
    void shouldDetectDeliveredWithoutDeliveredEvent() {
        Shipment s = new Shipment();
        s.setState(NormalizedState.DELIVERED);
        List<ReconcileAlert> alerts = engine.evaluateReconcileAlerts(s, List.of(), now);
        assertTrue(alerts.stream().anyMatch(a -> "DELIVERED_WITHOUT_EVENT".equals(a.type())));
    }

    @Test
    void shouldDetectDeliveredEventWhileShipmentNotDelivered() {
        Shipment s = new Shipment();
        s.setState(NormalizedState.IN_TRANSIT);
        ShipmentEvent ev = new ShipmentEvent();
        ev.setNormalizedState(NormalizedState.DELIVERED);
        ev.setEventTime(now.minusSeconds(3600));

        List<ReconcileAlert> alerts = engine.evaluateReconcileAlerts(s, List.of(ev), now);
        assertTrue(alerts.stream().anyMatch(a -> "DELIVERED_EVENT_STATE_MISMATCH".equals(a.type())));
    }

    @Test
    void shouldDetectEtaExceededWithoutRecentEvent() {
        Shipment s = new Shipment();
        s.setState(NormalizedState.IN_TRANSIT);
        s.setEta(now.minusSeconds(7200));
        s.setLastEventTime(now.minusSeconds(26 * 3600));

        List<ReconcileAlert> alerts = engine.evaluateReconcileAlerts(s, List.of(), now);
        assertTrue(alerts.stream().anyMatch(a -> "ETA_EXCEEDED_NO_EVENT".equals(a.type())));
    }
}
