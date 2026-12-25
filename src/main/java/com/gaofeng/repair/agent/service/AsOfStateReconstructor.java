package com.gaofeng.repair.agent.service;

import com.gaofeng.repair.ticket.domain.Ticket;
import com.gaofeng.repair.ticket.domain.TicketEvent;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/**
 * 基于时间线事件的 asOf 状态重建器（不改现有业务表，显式排除原地更新字段以防止未来信息泄露）。
 */
@Component
public class AsOfStateReconstructor {

    /**
     * 以下字段在业务表中为原地覆盖更新，回放时不得直接从当前 Ticket 行读取，以免泄露 asOf 之后的未来信息。
     */
    public static final List<String> EXCLUDED_IN_PLACE_FIELDS = List.of(
            "version",
            "resolutionPlan",
            "procurementRequired",
            "assigneeId",
            "completedAt",
            "replacementAssetId"
    );

    public record ReconstructedTicketState(
            Long ticketId,
            String ticketNo,
            Long storeId,
            String categoryName,
            String description,
            Instant asOf,
            String reconstructedStatus,
            Instant reconstructedCompletedAt,
            int visibleEventsCount,
            List<String> excludedInPlaceFields
    ) {}

    /**
     * 解析工单“审核前一刻”的时间戳：取首次 approve/reject 事件时间减 1 毫秒；若尚未审核则退回提交时间。
     */
    public Instant resolvePreReviewAsOf(List<TicketEvent> events, Instant fallbackSubmittedAt) {
        if (events != null) {
            Instant firstReview = events.stream()
                    .filter(e -> e.getCreatedAt() != null && ("approve".equals(e.getAction()) || "reject".equals(e.getAction())))
                    .map(TicketEvent::getCreatedAt)
                    .min(Comparator.naturalOrder())
                    .orElse(null);
            if (firstReview != null) {
                return firstReview.minusMillis(1);
            }
        }
        return fallbackSubmittedAt != null ? fallbackSubmittedAt : Instant.now();
    }

    /**
     * 按 createdAt <= asOf 过滤时间线事件并推导该时刻的工单状态。
     */
    public ReconstructedTicketState reconstruct(Ticket currentTicket, List<TicketEvent> allEvents, Instant asOf) {
        List<TicketEvent> visible = allEvents == null ? List.of() : allEvents.stream()
                .filter(e -> e.getCreatedAt() != null && !e.getCreatedAt().isAfter(asOf))
                .sorted(Comparator.comparing(TicketEvent::getCreatedAt)
                        .thenComparing(e -> e.getId() == null ? 0L : e.getId()))
                .toList();

        String status = "SUBMITTED";
        Instant completedAt = null;
        for (TicketEvent ev : visible) {
            if (ev.getToStatus() != null && !ev.getToStatus().isBlank()) {
                status = ev.getToStatus();
            }
            if ("COMPLETED".equals(status)) {
                completedAt = ev.getCreatedAt();
            }
        }

        String category = currentTicket.getCategoryName() != null
                ? currentTicket.getCategoryName()
                : currentTicket.getReportedCategory();

        return new ReconstructedTicketState(
                currentTicket.getId(),
                currentTicket.getTicketNo(),
                currentTicket.getStoreId(),
                category,
                currentTicket.getDescription(),
                asOf,
                status,
                completedAt,
                visible.size(),
                EXCLUDED_IN_PLACE_FIELDS
        );
    }
}
