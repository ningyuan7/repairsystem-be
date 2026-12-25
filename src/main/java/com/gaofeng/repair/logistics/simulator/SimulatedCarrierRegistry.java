package com.gaofeng.repair.logistics.simulator;

import com.gaofeng.repair.logistics.domain.CarrierCode;
import com.gaofeng.repair.logistics.domain.NormalizedState;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 承运商模拟器注册表（实现 A 规范有序 / B 异构乱序重复 / C 丢事件与回跳 三种模拟承运商）。
 */
@Component
public class SimulatedCarrierRegistry {

    private final Map<String, List<CarrierAdapter.RawEvent>> fullTruthStore = new ConcurrentHashMap<>();
    private final Map<CarrierCode, CarrierAdapter> adapters = new EnumMap<>(CarrierCode.class);

    public SimulatedCarrierRegistry() {
        adapters.put(CarrierCode.CARRIER_A, new SimulatedAdapter(CarrierCode.CARRIER_A, Map.of(
                "CREATED", NormalizedState.CREATED,
                "PICKED_UP", NormalizedState.PICKED_UP,
                "IN_TRANSIT", NormalizedState.IN_TRANSIT,
                "OUT_FOR_DELIVERY", NormalizedState.OUT_FOR_DELIVERY,
                "DELIVERED", NormalizedState.DELIVERED,
                "EXCEPTION", NormalizedState.EXCEPTION,
                "RETURNED", NormalizedState.RETURNED
        )));
        adapters.put(CarrierCode.CARRIER_B, new SimulatedAdapter(CarrierCode.CARRIER_B, Map.of(
                "B_ORDER_CREATED", NormalizedState.CREATED,
                "B_COLLECTED", NormalizedState.PICKED_UP,
                "B_TRANSPORTING", NormalizedState.IN_TRANSIT,
                "B_DISPATCHING", NormalizedState.OUT_FOR_DELIVERY,
                "B_SIGNED", NormalizedState.DELIVERED,
                "B_HOLD", NormalizedState.EXCEPTION,
                "B_REJECTED", NormalizedState.RETURNED
        )));
        adapters.put(CarrierCode.CARRIER_C, new SimulatedAdapter(CarrierCode.CARRIER_C, Map.of(
                "C_INIT", NormalizedState.CREATED,
                "C_PICKUP", NormalizedState.PICKED_UP,
                "C_HUB", NormalizedState.IN_TRANSIT,
                "C_COURIER", NormalizedState.OUT_FOR_DELIVERY,
                "C_POD", NormalizedState.DELIVERED,
                "C_ERR", NormalizedState.EXCEPTION,
                "C_RET", NormalizedState.RETURNED
        )));
    }

    public CarrierAdapter adapter(CarrierCode code) {
        CarrierAdapter adapter = adapters.get(code);
        if (adapter == null) {
            throw new IllegalArgumentException("Unsupported carrier: " + code);
        }
        return adapter;
    }

    /**
     * 按场景生成并记录“承运商侧全量轨迹”，同时返回本次模拟推送出来的事件（可能含乱序、重复、丢事件、回跳）。
     */
    public List<CarrierAdapter.RawEvent> simulateScenario(
            CarrierCode carrier,
            String waybillNo,
            int parcelCount,
            String scenario,
            Instant baseTime
    ) {
        int count = Math.max(1, parcelCount);
        List<CarrierAdapter.RawEvent> truth = new ArrayList<>();
        List<CarrierAdapter.RawEvent> pushed = new ArrayList<>();

        for (int seq = 1; seq <= count; seq++) {
            String cCreated = rawCode(carrier, NormalizedState.CREATED);
            String cPicked = rawCode(carrier, NormalizedState.PICKED_UP);
            String cTransit = rawCode(carrier, NormalizedState.IN_TRANSIT);
            String cOut = rawCode(carrier, NormalizedState.OUT_FOR_DELIVERY);
            String cDeliv = rawCode(carrier, NormalizedState.DELIVERED);

            CarrierAdapter.RawEvent e1 = new CarrierAdapter.RawEvent(seq, cCreated, baseTime, "供应商仓库", null);
            CarrierAdapter.RawEvent e2 = new CarrierAdapter.RawEvent(seq, cPicked, baseTime.plusSeconds(1800), "始发分拨中心", null);
            CarrierAdapter.RawEvent e3 = new CarrierAdapter.RawEvent(seq, cTransit, baseTime.plusSeconds(7200), "区域干线转运", null);
            CarrierAdapter.RawEvent e4 = new CarrierAdapter.RawEvent(seq, cOut, baseTime.plusSeconds(14400), "门店派送站点", null);
            CarrierAdapter.RawEvent e5 = new CarrierAdapter.RawEvent(seq, cDeliv, baseTime.plusSeconds(18000), "门店前台", "门店值班经理");

            List<CarrierAdapter.RawEvent> seqTruth = List.of(e1, e2, e3, e4, e5);
            truth.addAll(seqTruth);

            switch (scenario == null ? "NORMAL" : scenario.toUpperCase(Locale.ROOT)) {
                case "OUT_OF_ORDER_DUPLICATE" -> {
                    // 乱序 + 重复推送
                    pushed.add(e5);
                    pushed.add(e2);
                    pushed.add(e4);
                    pushed.add(e3);
                    pushed.add(e5);
                    pushed.add(e1);
                    pushed.add(e3);
                }
                case "DROP_AND_ROLLBACK" -> {
                    // 丢失 e2/e3，先推 e5 再推一条晚于 e5 的回跳 IN_TRANSIT，留待对账补录
                    CarrierAdapter.RawEvent rollback = new CarrierAdapter.RawEvent(
                            seq, cTransit, baseTime.plusSeconds(21600), "异常回跳节点", null
                    );
                    pushed.add(e1);
                    pushed.add(e5);
                    pushed.add(rollback);
                }
                case "PARTIAL_DELIVERY" -> {
                    if (seq == 1) {
                        pushed.addAll(seqTruth);
                    } else {
                        pushed.add(e1);
                        pushed.add(e2);
                        pushed.add(e3);
                    }
                }
                case "UNKNOWN_CODE" -> {
                    pushed.add(e1);
                    pushed.add(e2);
                    pushed.add(new CarrierAdapter.RawEvent(seq, "UNMAPPED_CODE_999", baseTime.plusSeconds(5400), "未知网点", null));
                }
                default -> pushed.addAll(seqTruth);
            }
        }

        fullTruthStore.put(storeKey(carrier, waybillNo), truth);
        return pushed;
    }

    private String storeKey(CarrierCode code, String waybillNo) {
        return code.name() + ":" + waybillNo;
    }

    private String rawCode(CarrierCode carrier, NormalizedState state) {
        return switch (carrier) {
            case CARRIER_A -> state.name();
            case CARRIER_B -> switch (state) {
                case CREATED -> "B_ORDER_CREATED";
                case PICKED_UP -> "B_COLLECTED";
                case IN_TRANSIT -> "B_TRANSPORTING";
                case OUT_FOR_DELIVERY -> "B_DISPATCHING";
                case DELIVERED -> "B_SIGNED";
                case EXCEPTION -> "B_HOLD";
                case RETURNED -> "B_REJECTED";
                default -> "B_UNKNOWN";
            };
            case CARRIER_C -> switch (state) {
                case CREATED -> "C_INIT";
                case PICKED_UP -> "C_PICKUP";
                case IN_TRANSIT -> "C_HUB";
                case OUT_FOR_DELIVERY -> "C_COURIER";
                case DELIVERED -> "C_POD";
                case EXCEPTION -> "C_ERR";
                case RETURNED -> "C_RET";
                default -> "C_UNKNOWN";
            };
        };
    }

    private final class SimulatedAdapter implements CarrierAdapter {
        private final CarrierCode code;
        private final Map<String, NormalizedState> statusMap;

        private SimulatedAdapter(CarrierCode code, Map<String, NormalizedState> statusMap) {
            this.code = code;
            this.statusMap = statusMap;
        }

        @Override
        public CarrierCode code() {
            return code;
        }

        @Override
        public List<RawEvent> pullEvents(String waybillNo, Instant since) {
            List<RawEvent> all = fullTruthStore.getOrDefault(storeKey(code, waybillNo), List.of());
            if (since == null) {
                return all;
            }
            return all.stream().filter(e -> !e.eventTime().isBefore(since)).toList();
        }

        @Override
        public NormalizedState normalize(String rawStatus) {
            if (rawStatus == null) {
                return NormalizedState.UNKNOWN;
            }
            return statusMap.getOrDefault(rawStatus.strip(), NormalizedState.UNKNOWN);
        }
    }
}
