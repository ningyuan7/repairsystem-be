package com.gaofeng.repair.logistics;

import com.gaofeng.repair.logistics.domain.CarrierCode;
import com.gaofeng.repair.logistics.domain.NormalizedState;
import com.gaofeng.repair.logistics.domain.ShipmentDirection;
import com.gaofeng.repair.logistics.domain.ShipmentEvent;
import com.gaofeng.repair.logistics.domain.ShipmentOverride;
import com.gaofeng.repair.logistics.service.ShipmentProjectionEngine;
import com.gaofeng.repair.logistics.service.ShipmentProjectionEngine.ProjectionResult;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 物流事件收敛核心与属性测试（对应 22-logistics-events.md 第 10 节验收标准）。
 */
class ShipmentProjectionEngineTest {

    private final ShipmentProjectionEngine engine = new ShipmentProjectionEngine();
    private final Instant base = Instant.parse("2026-12-17T08:00:00Z");

    @Test
    void idempotencyKeyShouldBeDeterministicForSixTuple() {
        String k1 = ShipmentProjectionEngine.idempotencyKey("CARRIER_A", "WB-001", 1, "SIGNED", base, "上海仓");
        String k2 = ShipmentProjectionEngine.idempotencyKey("CARRIER_A", "WB-001", 1, "SIGNED", base, "上海仓");
        String k3 = ShipmentProjectionEngine.idempotencyKey("CARRIER_A", "WB-001", 2, "SIGNED", base, "上海仓");
        assertEquals(k1, k2);
        assertNotEquals(k1, k3);
        assertEquals(64, k1.length());
    }

    @Test
    void outOfOrderDeliveryShouldConvergeToSameProjection() {
        ShipmentEvent picked = event(1, NormalizedState.PICKED_UP, base.plusSeconds(60), base.plusSeconds(120));
        ShipmentEvent transit = event(1, NormalizedState.IN_TRANSIT, base.plusSeconds(3600), base.plusSeconds(3660));
        ShipmentEvent delivered = event(1, NormalizedState.DELIVERED, base.plusSeconds(7200), base.plusSeconds(7210));

        ProjectionResult inOrder = engine.project(1, ShipmentDirection.FORWARD, List.of(picked, transit, delivered), null);
        ProjectionResult outOfOrder = engine.project(1, ShipmentDirection.FORWARD, List.of(delivered, picked, transit), null);

        assertEquals(NormalizedState.DELIVERED, inOrder.effectiveState());
        assertEquals(inOrder.effectiveState(), outOfOrder.effectiveState());
        assertEquals(inOrder.parcelStates(), outOfOrder.parcelStates());
        assertTrue(outOfOrder.readyForArrivalDraft());
    }

    @Test
    void lateEventShouldAdvanceProjectionAndEmitLateWarning() {
        ShipmentEvent picked = event(1, NormalizedState.PICKED_UP, base, base.plusSeconds(30));
        // 8 小时后才收到一条更晚的 IN_TRANSIT 事件
        ShipmentEvent lateTransit = event(1, NormalizedState.IN_TRANSIT, base.plusSeconds(1800), base.plusSeconds(1800 + 8 * 3600));

        assertTrue(ShipmentProjectionEngine.isLateEvent(lateTransit.getEventTime(), lateTransit.getIngestTime()));

        ProjectionResult res = engine.project(1, ShipmentDirection.FORWARD, List.of(picked, lateTransit), null);
        assertEquals(NormalizedState.IN_TRANSIT, res.effectiveState());
    }

    @Test
    void rollbackAfterDeliveredShouldNotRegressAndShouldEmitAlert() {
        ShipmentEvent delivered = event(1, NormalizedState.DELIVERED, base.plusSeconds(3600), base.plusSeconds(3610));
        ShipmentEvent laterInTransit = event(1, NormalizedState.IN_TRANSIT, base.plusSeconds(7200), base.plusSeconds(7210));

        ProjectionResult res = engine.project(1, ShipmentDirection.FORWARD, List.of(delivered, laterInTransit), null);
        assertEquals(NormalizedState.DELIVERED, res.effectiveState());
        assertTrue(res.alerts().stream().anyMatch(a -> "ROLLBACK_DETECTED".equals(a.type())));
    }

    @Test
    void returnedAfterDeliveredShouldMoveToReturnedTerminalBranch() {
        ShipmentEvent delivered = event(1, NormalizedState.DELIVERED, base.plusSeconds(3600), base.plusSeconds(3610));
        ShipmentEvent returned = event(1, NormalizedState.RETURNED, base.plusSeconds(7200), base.plusSeconds(7210));

        ProjectionResult res = engine.project(1, ShipmentDirection.FORWARD, List.of(delivered, returned), null);
        assertEquals(NormalizedState.RETURNED, res.effectiveState());
        assertFalse(res.readyForArrivalDraft());
    }

    @Test
    void multiParcelStateShouldBeMinimumProgressAndPartialDeliveryShouldNotTriggerDraft() {
        List<ShipmentEvent> partial = List.of(
                event(1, NormalizedState.DELIVERED, base.plusSeconds(3600), base.plusSeconds(3610)),
                event(2, NormalizedState.IN_TRANSIT, base.plusSeconds(3600), base.plusSeconds(3610)),
                event(3, NormalizedState.PICKED_UP, base.plusSeconds(3600), base.plusSeconds(3610))
        );
        ProjectionResult resPartial = engine.project(3, ShipmentDirection.FORWARD, partial, null);
        assertEquals(NormalizedState.PICKED_UP, resPartial.effectiveState());
        assertFalse(resPartial.readyForArrivalDraft());

        List<ShipmentEvent> allDelivered = new ArrayList<>(partial);
        allDelivered.add(event(2, NormalizedState.DELIVERED, base.plusSeconds(7200), base.plusSeconds(7210)));
        allDelivered.add(event(3, NormalizedState.DELIVERED, base.plusSeconds(7300), base.plusSeconds(7310)));
        ProjectionResult resAll = engine.project(3, ShipmentDirection.FORWARD, allDelivered, null);
        assertEquals(NormalizedState.DELIVERED, resAll.effectiveState());
        assertTrue(resAll.readyForArrivalDraft());

        // 逆向运单全签收不得触发正向到货草稿
        ProjectionResult resReverse = engine.project(3, ShipmentDirection.REVERSE, allDelivered, null);
        assertEquals(NormalizedState.DELIVERED, resReverse.effectiveState());
        assertFalse(resReverse.readyForArrivalDraft());
    }

    @Test
    void unknownStatusShouldNotAdvanceStateAndShouldEmitAlert() {
        ShipmentEvent picked = event(1, NormalizedState.PICKED_UP, base.plusSeconds(60), base.plusSeconds(70));
        ShipmentEvent unknown = event(1, NormalizedState.UNKNOWN, base.plusSeconds(3600), base.plusSeconds(3610));

        ProjectionResult res = engine.project(1, ShipmentDirection.FORWARD, List.of(picked, unknown), null);
        assertEquals(NormalizedState.PICKED_UP, res.effectiveState());
        assertTrue(res.alerts().stream().anyMatch(a -> "UNKNOWN_STATUS".equals(a.type())));
    }

    @Test
    void activeOverrideShouldTakePrecedenceWhilePreservingProjectedState() {
        ShipmentEvent inTransit = event(1, NormalizedState.IN_TRANSIT, base.plusSeconds(3600), base.plusSeconds(3610));
        ShipmentOverride override = new ShipmentOverride();
        override.setTargetState(NormalizedState.DELIVERED);
        override.setReason("人工电话核实已签收");

        ProjectionResult res = engine.project(1, ShipmentDirection.FORWARD, List.of(inTransit), override);
        assertEquals(NormalizedState.IN_TRANSIT, res.projectedState());
        assertEquals(NormalizedState.DELIVERED, res.effectiveState());
    }

    @Test
    void propertyTestRandomShuffledAndDuplicatedEventsShouldMatchReferenceProjection() {
        Random rnd = new Random(20261217L);
        NormalizedState[] pool = {
                NormalizedState.CREATED,
                NormalizedState.PICKED_UP,
                NormalizedState.IN_TRANSIT,
                NormalizedState.OUT_FOR_DELIVERY,
                NormalizedState.DELIVERED,
                NormalizedState.EXCEPTION,
                NormalizedState.RETURNED,
                NormalizedState.UNKNOWN
        };

        for (int trial = 0; trial < 200; trial++) {
            int parcelCount = 1 + rnd.nextInt(4);
            int eventCount = 3 + rnd.nextInt(15);
            List<ShipmentEvent> canonical = new ArrayList<>();
            for (int i = 0; i < eventCount; i++) {
                int seq = 1 + rnd.nextInt(parcelCount);
                NormalizedState st = pool[rnd.nextInt(pool.length)];
                Instant evTime = base.plusSeconds(rnd.nextInt(86400));
                Instant inTime = evTime.plusSeconds(rnd.nextInt(36000));
                ShipmentEvent ev = event(seq, st, evTime, inTime);
                ev.setRawStatus("RAW_" + st.name() + "_" + i);
                ev.setIdempotencyKey(ShipmentProjectionEngine.idempotencyKey(
                        CarrierCode.CARRIER_B.name(), "WB-PROP-" + trial, seq, ev.getRawStatus(), evTime, "LOC"
                ));
                canonical.add(ev);
            }

            // 构造乱序 + 重复的投递序列
            List<ShipmentEvent> noisy = new ArrayList<>(canonical);
            for (int d = 0; d < 4; d++) {
                noisy.add(canonical.get(rnd.nextInt(canonical.size())));
            }
            Collections.shuffle(noisy, rnd);

            // 去重后按乱序集合投影
            Map<String, ShipmentEvent> deduped = new LinkedHashMap<>();
            for (ShipmentEvent ev : noisy) {
                deduped.putIfAbsent(ev.getIdempotencyKey(), ev);
            }

            // 参考实现：先按 eventTime 排序再投影
            List<ShipmentEvent> sortedRef = new ArrayList<>(canonical);
            sortedRef.sort(Comparator.comparing(ShipmentEvent::getEventTime).thenComparing(ShipmentEvent::getIdempotencyKey));

            ProjectionResult actual = engine.project(parcelCount, ShipmentDirection.FORWARD, new ArrayList<>(deduped.values()), null);
            ProjectionResult reference = engine.project(parcelCount, ShipmentDirection.FORWARD, sortedRef, null);

            assertEquals(reference.effectiveState(), actual.effectiveState(), "trial=" + trial);
            assertEquals(reference.parcelStates(), actual.parcelStates(), "trial=" + trial);
            assertEquals(reference.readyForArrivalDraft(), actual.readyForArrivalDraft(), "trial=" + trial);
        }
    }

    private ShipmentEvent event(int parcelSeq, NormalizedState state, Instant eventTime, Instant ingestTime) {
        ShipmentEvent ev = new ShipmentEvent();
        ev.setParcelSeq(parcelSeq);
        ev.setNormalizedState(state);
        ev.setRawStatus(state.name());
        ev.setEventTime(eventTime);
        ev.setIngestTime(ingestTime);
        ev.setIdempotencyKey(UUID.randomUUID().toString().replace("-", ""));
        return ev;
    }
}
