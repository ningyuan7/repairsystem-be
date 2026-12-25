package com.gaofeng.repair.logistics.service;

import com.gaofeng.repair.logistics.domain.*;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * 物流事件投影引擎（纯计算，无副作用，支持任意乱序事件重算与属性测试）。
 */
@Component
public class ShipmentProjectionEngine {

    public static final Duration LATE_THRESHOLD = Duration.ofHours(6);
    public static final Duration STALE_WATERMARK = Duration.ofHours(24);

    public record ProjectionAlert(String type, String severity, String message) {}

    public record ReconcileAlert(String type, String severity, String message) {}

    public record ParcelProjection(int seq, NormalizedState state, Instant deliveredAt, String receivedBy) {}

    public record ProjectionResult(
            NormalizedState projectedState,
            NormalizedState effectiveState,
            Map<Integer, NormalizedState> parcelStates,
            Map<Integer, ParcelProjection> parcelDetails,
            Instant lastEventTime,
            boolean readyForArrivalDraft,
            List<ProjectionAlert> alerts
    ) {}

    public static String idempotencyKey(
            String carrierCode,
            String waybillNo,
            int parcelSeq,
            String rawStatus,
            Instant eventTime,
            String location
    ) {
        String payload = String.join("|",
                nullSafe(carrierCode),
                nullSafe(waybillNo),
                Integer.toString(parcelSeq),
                nullSafe(rawStatus),
                eventTime == null ? "" : eventTime.toString(),
                nullSafe(location)
        );
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(payload.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static boolean isLateEvent(Instant eventTime, Instant ingestTime) {
        if (eventTime == null || ingestTime == null) {
            return false;
        }
        return Duration.between(eventTime, ingestTime).compareTo(LATE_THRESHOLD) > 0;
    }

    public ProjectionResult project(
            int parcelCount,
            ShipmentDirection direction,
            List<ShipmentEvent> events,
            ShipmentOverride activeOverride
    ) {
        int safeCount = Math.max(1, parcelCount);
        List<ShipmentEvent> sorted = new ArrayList<>(events == null ? List.of() : events);
        sorted.sort(Comparator
                .comparing(ShipmentEvent::getEventTime, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(e -> nullSafe(e.getIdempotencyKey())));

        Map<Integer, List<ShipmentEvent>> byParcel = new LinkedHashMap<>();
        for (int seq = 1; seq <= safeCount; seq++) {
            byParcel.put(seq, new ArrayList<>());
        }
        Instant maxEventTime = null;
        for (ShipmentEvent ev : sorted) {
            if (ev.getEventTime() != null && (maxEventTime == null || ev.getEventTime().isAfter(maxEventTime))) {
                maxEventTime = ev.getEventTime();
            }
            int seq = ev.getParcelSeq() <= 0 ? 1 : ev.getParcelSeq();
            byParcel.computeIfAbsent(seq, k -> new ArrayList<>()).add(ev);
        }

        List<ProjectionAlert> alerts = new ArrayList<>();
        Map<Integer, NormalizedState> parcelStates = new LinkedHashMap<>();
        Map<Integer, ParcelProjection> parcelDetails = new LinkedHashMap<>();

        for (Map.Entry<Integer, List<ShipmentEvent>> entry : byParcel.entrySet()) {
            int seq = entry.getKey();
            ParcelFold fold = foldParcel(seq, entry.getValue(), alerts);
            parcelStates.put(seq, fold.state());
            parcelDetails.put(seq, new ParcelProjection(seq, fold.state(), fold.deliveredAt(), fold.receivedBy()));
        }

        NormalizedState projected = aggregateParcels(parcelStates.values());
        NormalizedState effective = (activeOverride != null && activeOverride.getRevokedAt() == null && activeOverride.getTargetState() != null)
                ? activeOverride.getTargetState()
                : projected;

        boolean allParcelsDelivered = parcelStates.values().stream().allMatch(s -> s == NormalizedState.DELIVERED);
        boolean readyForArrivalDraft = direction == ShipmentDirection.FORWARD
                && effective == NormalizedState.DELIVERED
                && allParcelsDelivered;

        return new ProjectionResult(
                projected,
                effective,
                parcelStates,
                parcelDetails,
                maxEventTime,
                readyForArrivalDraft,
                alerts
        );
    }

    private record ParcelFold(NormalizedState state, Instant deliveredAt, String receivedBy) {}

    private ParcelFold foldParcel(int seq, List<ShipmentEvent> parcelEvents, List<ProjectionAlert> alerts) {
        NormalizedState maxProgress = NormalizedState.CREATED;
        NormalizedState latestTerminal = null;
        Instant latestTerminalTime = null;
        boolean sawTerminal = false;
        boolean exceptionActive = false;
        Instant deliveredAt = null;
        String receivedBy = null;

        for (ShipmentEvent ev : parcelEvents) {
            NormalizedState st = ev.getNormalizedState() == null ? NormalizedState.UNKNOWN : ev.getNormalizedState();
            if (st == NormalizedState.UNKNOWN) {
                alerts.add(new ProjectionAlert(
                        "UNKNOWN_STATUS",
                        "WARN",
                        "包裹#" + seq + "出现未映射承运商状态码: " + nullSafe(ev.getRawStatus())
                ));
                continue;
            }
            if (isLateEvent(ev.getEventTime(), ev.getIngestTime())) {
                alerts.add(new ProjectionAlert(
                        "LATE_EVENT",
                        "INFO",
                        "包裹#" + seq + "收到迟到事件(" + st + ")，延迟超过 6 小时"
                ));
            }
            if (sawTerminal && !st.terminal()) {
                alerts.add(new ProjectionAlert(
                        "ROLLBACK_DETECTED",
                        "HIGH",
                        "包裹#" + seq + "在终态(" + latestTerminal + ")之后收到非终态事件(" + st + ")，已按单调规则忽略回退"
                ));
                continue;
            }
            if (st.terminal()) {
                sawTerminal = true;
                exceptionActive = false;
                if (latestTerminalTime == null || ev.getEventTime() == null || !ev.getEventTime().isBefore(latestTerminalTime)) {
                    latestTerminal = st;
                    latestTerminalTime = ev.getEventTime();
                }
                if (st == NormalizedState.DELIVERED) {
                    deliveredAt = ev.getEventTime();
                    if (ev.getReceivedBy() != null && !ev.getReceivedBy().isBlank()) {
                        receivedBy = ev.getReceivedBy().strip();
                    }
                }
                if (st.rank() > maxProgress.rank() && st.isProgressState()) {
                    maxProgress = st;
                }
            } else if (st == NormalizedState.EXCEPTION) {
                exceptionActive = true;
            } else if (st.isProgressState()) {
                if (st.rank() > maxProgress.rank()) {
                    maxProgress = st;
                    exceptionActive = false;
                } else if (st == NormalizedState.IN_TRANSIT && exceptionActive) {
                    exceptionActive = false;
                }
            }
        }

        NormalizedState finalState;
        if (latestTerminal != null) {
            finalState = latestTerminal;
        } else if (exceptionActive) {
            finalState = NormalizedState.EXCEPTION;
        } else {
            finalState = maxProgress;
        }
        return new ParcelFold(finalState, finalState == NormalizedState.DELIVERED ? deliveredAt : null, receivedBy);
    }

    private NormalizedState aggregateParcels(Collection<NormalizedState> states) {
        if (states.isEmpty()) {
            return NormalizedState.CREATED;
        }
        if (states.stream().anyMatch(s -> s == NormalizedState.RETURNED)) {
            return NormalizedState.RETURNED;
        }
        if (states.stream().anyMatch(s -> s == NormalizedState.EXCEPTION)) {
            return NormalizedState.EXCEPTION;
        }
        return states.stream()
                .filter(NormalizedState::isProgressState)
                .min(Comparator.comparingInt(NormalizedState::rank))
                .orElse(NormalizedState.CREATED);
    }

    public List<ReconcileAlert> evaluateReconcileAlerts(Shipment shipment, List<ShipmentEvent> events, Instant now) {
        List<ReconcileAlert> alerts = new ArrayList<>();
        List<ShipmentEvent> safeEvents = events == null ? List.of() : events;
        boolean hasDeliveredEvent = safeEvents.stream().anyMatch(e -> e.getNormalizedState() == NormalizedState.DELIVERED);

        if (shipment.getState() == NormalizedState.DELIVERED && !hasDeliveredEvent) {
            alerts.add(new ReconcileAlert(
                    "DELIVERED_WITHOUT_EVENT",
                    "HIGH",
                    "运单内部状态为 DELIVERED，但事件表中无签收事件记录"
            ));
        }
        if (hasDeliveredEvent && shipment.getState() != NormalizedState.DELIVERED && shipment.getState() != NormalizedState.RETURNED) {
            alerts.add(new ReconcileAlert(
                    "DELIVERED_EVENT_STATE_MISMATCH",
                    "HIGH",
                    "事件表已存在签收事件，但运单当前状态为 " + shipment.getState()
            ));
        }
        if (shipment.getState() != null && !shipment.getState().terminal()
                && shipment.getEta() != null && shipment.getEta().isBefore(now)) {
            Instant ref = shipment.getLastEventTime() != null ? shipment.getLastEventTime() : shipment.getCreatedAt();
            if (ref == null || Duration.between(ref, now).compareTo(STALE_WATERMARK) >= 0) {
                alerts.add(new ReconcileAlert(
                        "ETA_EXCEEDED_NO_EVENT",
                        "WARN",
                        "运单已过预计到达时间且超过 24 小时无新轨迹事件"
                ));
            }
        }
        return alerts;
    }

    private static String nullSafe(String s) {
        return s == null ? "" : s.strip();
    }
}
