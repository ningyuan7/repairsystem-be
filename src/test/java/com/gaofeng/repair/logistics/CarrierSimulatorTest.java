package com.gaofeng.repair.logistics;

import com.gaofeng.repair.logistics.domain.CarrierCode;
import com.gaofeng.repair.logistics.domain.NormalizedState;
import com.gaofeng.repair.logistics.simulator.CarrierAdapter;
import com.gaofeng.repair.logistics.simulator.CarrierAdapter.RawEvent;
import com.gaofeng.repair.logistics.simulator.SimulatedCarrierRegistry;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证三种模拟承运商 A/B/C 的状态归一化、乱序/重复/丢事件/回跳故障注入。
 */
class CarrierSimulatorTest {

    private final SimulatedCarrierRegistry registry = new SimulatedCarrierRegistry();
    private final Instant base = Instant.parse("2026-12-17T08:00:00Z");

    @Test
    void carrierAShouldProduceOrderedCanonicalEvents() {
        CarrierAdapter adapter = registry.adapter(CarrierCode.CARRIER_A);
        List<RawEvent> events = registry.simulateScenario(CarrierCode.CARRIER_A, "WB-A-001", 1, "NORMAL", base);

        assertEquals(5, events.size());
        assertEquals(NormalizedState.CREATED, adapter.normalize(events.get(0).rawStatus()));
        assertEquals(NormalizedState.DELIVERED, adapter.normalize(events.get(4).rawStatus()));
        for (int i = 1; i < events.size(); i++) {
            assertFalse(events.get(i).eventTime().isBefore(events.get(i - 1).eventTime()));
        }
    }

    @Test
    void carrierBShouldProduceOutOfOrderAndDuplicateEventsWithCustomCodes() {
        CarrierAdapter adapter = registry.adapter(CarrierCode.CARRIER_B);
        List<RawEvent> events = registry.simulateScenario(CarrierCode.CARRIER_B, "WB-B-001", 1, "OUT_OF_ORDER_DUPLICATE", base);

        assertTrue(events.size() >= 6, "应包含乱序与重复事件");
        assertTrue(events.stream().anyMatch(e -> adapter.normalize(e.rawStatus()) == NormalizedState.DELIVERED));
        assertEquals(NormalizedState.UNKNOWN, adapter.normalize("B_MYSTERY_999"));
    }

    @Test
    void carrierCShouldSupportRollbackDropAndPullBackfill() {
        CarrierAdapter adapter = registry.adapter(CarrierCode.CARRIER_C);
        List<RawEvent> pushed = registry.simulateScenario(CarrierCode.CARRIER_C, "WB-C-001", 1, "DROP_AND_ROLLBACK", base);

        assertTrue(pushed.stream().anyMatch(e -> adapter.normalize(e.rawStatus()) == NormalizedState.DELIVERED));
        // 拉取全量轨迹应能补回推送时丢失的事件
        List<RawEvent> pulled = adapter.pullEvents("WB-C-001", base.minusSeconds(60));
        assertTrue(pulled.size() >= pushed.size());
    }
}
