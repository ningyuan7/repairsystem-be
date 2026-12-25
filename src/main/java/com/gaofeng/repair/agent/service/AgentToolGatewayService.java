package com.gaofeng.repair.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gaofeng.repair.access.domain.Member;
import com.gaofeng.repair.access.domain.Role;
import com.gaofeng.repair.access.service.RepairAccess;
import com.gaofeng.repair.aftersales.api.dto.AfterSalesDtos.WarrantyView;
import com.gaofeng.repair.aftersales.domain.AfterSalesOrder;
import com.gaofeng.repair.aftersales.domain.AssetReversal;
import com.gaofeng.repair.aftersales.domain.CostReversal;
import com.gaofeng.repair.aftersales.mapper.AfterSalesMapper;
import com.gaofeng.repair.aftersales.service.AfterSalesService;
import com.gaofeng.repair.agent.api.dto.AgentDtos.ToolInvokeRequest;
import com.gaofeng.repair.agent.api.dto.AgentDtos.ToolInvokeResponse;
import com.gaofeng.repair.agent.domain.AgentSession;
import com.gaofeng.repair.agent.domain.AgentSessionStatus;
import com.gaofeng.repair.agent.domain.AgentToolCall;
import com.gaofeng.repair.agent.mapper.AgentMapper;
import com.gaofeng.repair.agent.service.AgentTokenService.AgentTokenClaims;
import com.gaofeng.repair.common.RepairException;
import com.gaofeng.repair.logistics.domain.Shipment;
import com.gaofeng.repair.logistics.domain.ShipmentAlert;
import com.gaofeng.repair.logistics.domain.ShipmentEvent;
import com.gaofeng.repair.logistics.domain.ShipmentParcel;
import com.gaofeng.repair.logistics.mapper.LogisticsMapper;
import com.gaofeng.repair.procurement.api.dto.ProcurementDtos.MaterialLine;
import com.gaofeng.repair.procurement.domain.PurchaseOrder;
import com.gaofeng.repair.procurement.domain.PurchaseStatus;
import com.gaofeng.repair.procurement.mapper.ProcurementMapper;
import com.gaofeng.repair.ticket.domain.Ticket;
import com.gaofeng.repair.ticket.domain.TicketEvent;
import com.gaofeng.repair.ticket.mapper.TicketMapper;
import com.gaofeng.repair.ticket.service.RepairMaterials;
import com.gaofeng.repair.ticket.service.TicketAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Agent 只读工具网关（Java 侧统一收口权限校验、数据范围、角色字段裁剪、超限截断与审计落库）。
 */
@Service
@RequiredArgsConstructor
public class AgentToolGatewayService {

    public static final String UNIFIED_DENIED_MESSAGE = "查不到或无权限";

    private final AgentTokenService tokenService;
    private final AgentMapper agentMapper;
    private final RepairAccess repairAccess;
    private final TicketAccess ticketAccess;
    private final TicketMapper ticketMapper;
    private final ProcurementMapper procurementMapper;
    private final RepairMaterials repairMaterials;
    private final LogisticsMapper logisticsMapper;
    private final AfterSalesMapper afterSalesMapper;
    private final AfterSalesService afterSalesService;
    private final ObjectMapper json;

    public ToolInvokeResponse invoke(String authorizationHeader, String toolName, ToolInvokeRequest request) {
        long startNs = System.nanoTime();
        String traceId = request != null && request.traceId() != null ? request.traceId() : UUID.randomUUID().toString();
        Map<String, Object> args = request != null && request.arguments() != null ? request.arguments() : Map.of();
        String argsDigest = sha256(safeJson(args));

        AgentTokenClaims claims;
        try {
            claims = tokenService.verify(authorizationHeader);
        } catch (RepairException ex) {
            return ToolInvokeResponse.failure("FORBIDDEN", UNIFIED_DENIED_MESSAGE);
        }

        // 校验 2：会话存在且归属令牌用户，且成员仍处于 ACTIVE
        AgentSession session = agentMapper.session(claims.sessionId());
        if (session == null || !Long.valueOf(claims.userId()).equals(session.getUserId())
                || session.getStatus() == AgentSessionStatus.CLOSED || session.getStatus() == AgentSessionStatus.EXPIRED) {
            return ToolInvokeResponse.failure("FORBIDDEN", UNIFIED_DENIED_MESSAGE);
        }

        Member member;
        try {
            member = repairAccess.active(claims.userId());
        } catch (RepairException ex) {
            return ToolInvokeResponse.failure("FORBIDDEN", UNIFIED_DENIED_MESSAGE);
        }
        if (member.getRole() != claims.role()) {
            return ToolInvokeResponse.failure("FORBIDDEN", UNIFIED_DENIED_MESSAGE);
        }

        // 严禁在工具入参中传入 asOf（必须由令牌承载）
        if (args.containsKey("asOf")) {
            recordAudit(session.getId(), traceId, toolName, argsDigest, "INVALID_ARGUMENT", startNs, 0);
            return ToolInvokeResponse.failure("INVALID_ARGUMENT", "asOf 必须由令牌承载，不允许作为工具入参");
        }

        try {
            ToolResult result = dispatch(toolName, args, member, claims.asOf());
            int bytes = safeJson(result.data()).getBytes(StandardCharsets.UTF_8).length;
            long durationMs = elapsedMs(startNs);
            recordAudit(session.getId(), traceId, toolName, argsDigest, result.truncated() ? "TRUNCATED" : "OK", startNs, bytes);
            return ToolInvokeResponse.success(result.data(), result.truncated(), result.nextCursor(), durationMs, result.rows());
        } catch (ToolFault fault) {
            recordAudit(session.getId(), traceId, toolName, argsDigest, fault.code(), startNs, 0);
            return ToolInvokeResponse.failure(fault.code(), fault.getMessage());
        } catch (RepairException ex) {
            String code = ex.getStatus() == 403 ? "FORBIDDEN" : (ex.getStatus() == 404 ? "NOT_FOUND" : "INVALID_ARGUMENT");
            String msg = ("FORBIDDEN".equals(code) || "NOT_FOUND".equals(code)) ? UNIFIED_DENIED_MESSAGE : ex.getMessage();
            recordAudit(session.getId(), traceId, toolName, argsDigest, code, startNs, 0);
            return ToolInvokeResponse.failure(code, msg);
        } catch (Exception ex) {
            recordAudit(session.getId(), traceId, toolName, argsDigest, "UPSTREAM_ERROR", startNs, 0);
            return ToolInvokeResponse.failure("UPSTREAM_ERROR", "内部工具执行异常");
        }
    }

    private record ToolResult(Object data, boolean truncated, String nextCursor, int rows) {}

    private static final class ToolFault extends RuntimeException {
        private final String code;

        ToolFault(String code, String message) {
            super(message);
            this.code = code;
        }

        String code() {
            return code;
        }
    }

    private ToolResult dispatch(String toolName, Map<String, Object> args, Member member, Instant asOf) {
        return switch (toolName) {
            case "get_ticket" -> handleGetTicket(args, member, asOf);
            case "get_ticket_timeline" -> handleGetTicketTimeline(args, member, asOf);
            case "get_asset_history" -> handleGetAssetHistory(args, member, asOf);
            case "get_procurement_status" -> handleGetProcurementStatus(args, member);
            case "get_engineer_load" -> handleGetEngineerLoad(args, member, asOf);
            case "list_my_tickets" -> handleListMyTickets(args, member, asOf);
            case "get_shipment" -> handleGetShipment(args, member, asOf);
            case "get_after_sales" -> handleGetAfterSales(args, member, asOf);
            case "get_warranty" -> handleGetWarranty(args, member, asOf);
            default -> throw new ToolFault("INVALID_ARGUMENT", "未知或尚未启用的工具: " + toolName);
        };
    }

    private ToolResult handleGetTicket(Map<String, Object> args, Member member, Instant asOf) {
        long ticketId = requireLong(args, "ticketId");
        Ticket ticket = ticketAccess.visible(member.getUserId(), ticketId);
        boolean hq = member.getRole() == Role.HQ_ADMIN;

        List<TicketEvent> rawEvents = filterEventsAsOf(ticketMapper.events(ticketId, hq, null, 21), asOf);
        boolean truncated = rawEvents.size() > 20;
        List<TicketEvent> events = truncated ? rawEvents.subList(0, 20) : rawEvents;

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("ticketId", Long.toString(ticket.getId()));
        data.put("ticketNo", ticket.getTicketNo());
        data.put("storeId", Long.toString(ticket.getStoreId()));
        data.put("storeName", ticket.getStoreName());
        data.put("assetId", ticket.getAssetId() == null ? null : Long.toString(ticket.getAssetId()));
        data.put("status", ticket.getStatus().name());
        data.put("category", ticket.getCategoryName() != null ? ticket.getCategoryName() : ticket.getReportedCategory());
        data.put("resolutionPlan", ticket.getResolutionPlan());
        data.put("procurementRequired", ticket.isProcurementRequired());
        data.put("materialsReady", repairMaterials.ready(ticket));
        data.put("assigneeId", ticket.getAssigneeId() == null ? null : Long.toString(ticket.getAssigneeId()));
        data.put("assigneeName", ticket.getAssigneeName());
        data.put("facilitySnapshot", ticket.getFacilitySnapshot());
        data.put("description", ticket.getDescription());
        data.put("submittedAt", ticket.getSubmittedAt());
        data.put("assignedAt", ticket.getAssignedAt());
        data.put("acceptedAt", ticket.getAcceptedAt());
        data.put("completedAt", ticket.getCompletedAt());
        data.put("recentTimeline", events.stream().map(this::compactEvent).toList());
        return new ToolResult(data, truncated, null, events.size());
    }

    private ToolResult handleGetTicketTimeline(Map<String, Object> args, Member member, Instant asOf) {
        long ticketId = requireLong(args, "ticketId");
        ticketAccess.visible(member.getUserId(), ticketId);
        Long before = optionalLong(args, "cursor");
        int limit = Math.max(1, Math.min(50, optionalInt(args, "limit", 50)));
        boolean hq = member.getRole() == Role.HQ_ADMIN;

        List<TicketEvent> fetched = filterEventsAsOf(ticketMapper.events(ticketId, hq, before, limit + 1), asOf);
        boolean truncated = fetched.size() > limit;
        List<TicketEvent> page = truncated ? fetched.subList(0, limit) : fetched;
        String nextCursor = truncated && !page.isEmpty() ? Long.toString(page.get(page.size() - 1).getId()) : null;

        Map<String, Object> data = Map.of(
                "ticketId", Long.toString(ticketId),
                "events", page.stream().map(this::compactEvent).toList()
        );
        return new ToolResult(data, truncated, nextCursor, page.size());
    }

    private ToolResult handleGetAssetHistory(Map<String, Object> args, Member member, Instant asOf) {
        Long assetId = optionalLong(args, "assetId");
        String brand = optionalString(args, "brand");
        String model = optionalString(args, "model");
        if (assetId == null && (brand == null || model == null)) {
            throw new ToolFault("INVALID_ARGUMENT", "必须提供 assetId 或 brand+model");
        }
        int limit = Math.max(1, Math.min(20, optionalInt(args, "limit", 20)));
        Instant refTime = asOf != null ? asOf : Instant.now();
        Instant since = refTime.minus(365, ChronoUnit.DAYS);

        List<Map<String, Object>> rows = agentMapper.assetHistory(
                assetId, brand, model, member.getUserId(), member.getRole().name(), since, asOf, limit + 1
        );
        boolean truncated = rows.size() > limit;
        List<Map<String, Object>> page = truncated ? rows.subList(0, limit) : rows;
        boolean hq = member.getRole() == Role.HQ_ADMIN;

        List<Map<String, Object>> cleaned = new ArrayList<>(page.size());
        for (Map<String, Object> row : page) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("ticketId", String.valueOf(row.get("ticketId")));
            item.put("ticketNo", row.get("ticketNo"));
            item.put("categoryName", row.get("categoryName"));
            item.put("resolutionPlan", row.get("resolutionPlan"));
            item.put("status", row.get("status"));
            item.put("submittedAt", row.get("submittedAt"));
            item.put("completedAt", row.get("completedAt"));
            Number rc = row.get("returnCount") instanceof Number n ? n : 0;
            item.put("hadRework", rc.intValue() > 0);
            if (hq) {
                // 费用仅总部可见，非总部角色在 Java 侧结构性裁剪
                item.put("purchaseAmount", row.get("purchaseAmount"));
                item.put("laborAmount", row.get("laborAmount"));
                item.put("otherAmount", row.get("otherAmount"));
            }
            cleaned.add(item);
        }
        return new ToolResult(Map.of("history", cleaned, "sampleSize", cleaned.size()), truncated, null, cleaned.size());
    }

    private ToolResult handleGetProcurementStatus(Map<String, Object> args, Member member) {
        long ticketId = requireLong(args, "ticketId");
        Ticket ticket = ticketAccess.visible(member.getUserId(), ticketId);
        PurchaseOrder order = procurementMapper.active(ticketId);
        boolean hq = member.getRole() == Role.HQ_ADMIN;

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("ticketId", Long.toString(ticketId));
        data.put("procurementRequired", ticket.isProcurementRequired());

        if (order == null) {
            data.put("status", ticket.isProcurementRequired() ? "WAITING_ORDER" : "NOT_REQUIRED");
            data.put("materialsReady", !ticket.isProcurementRequired());
            data.put("blockingReason", ticket.isProcurementRequired() ? "尚未创建采购单" : null);
            data.put("items", List.of());
            return new ToolResult(data, false, null, 0);
        }

        List<MaterialLine> allItems = procurementMapper.materialItems(order.getId());
        boolean truncated = allItems.size() > 20;
        List<MaterialLine> items = truncated ? allItems.subList(0, 20) : allItems;
        boolean ready = repairMaterials.ready(ticket);

        data.put("purchaseOrderId", Long.toString(order.getId()));
        data.put("status", order.getStatus().name());
        data.put("materialsReady", ready);
        if (!ready) {
            data.put("blockingReason", order.getStatus() == PurchaseStatus.DRAFT ? "采购草稿尚未确认下单" : "仍有采购明细未收齐");
        }
        if (hq) {
            // 商业敏感字段仅总部可见
            data.put("orderNumber", order.getOrderNumber());
            data.put("supplier", order.getSupplier());
            data.put("confirmedTotal", order.getConfirmedTotal() == null ? "0.00" : order.getConfirmedTotal().setScale(2).toPlainString());
        }
        data.put("items", items.stream().map(i -> Map.of(
                "name", i.name(),
                "brand", i.brand() == null ? "未标注" : i.brand(),
                "model", i.model() == null ? "未标注" : i.model(),
                "quantity", i.quantity(),
                "receivedQuantity", i.receivedQuantity()
        )).toList());
        return new ToolResult(data, truncated, null, items.size());
    }

    private ToolResult handleGetEngineerLoad(Map<String, Object> args, Member member, Instant asOf) {
        if (member.getRole() != Role.HQ_ADMIN) {
            throw new ToolFault("FORBIDDEN", UNIFIED_DENIED_MESSAGE);
        }
        Long storeId = optionalLong(args, "storeId");
        int limit = Math.max(1, Math.min(50, optionalInt(args, "limit", 50)));
        Instant refTime = asOf != null ? asOf : Instant.now();
        Instant since = refTime.minus(30, ChronoUnit.DAYS);

        List<Map<String, Object>> rows = agentMapper.engineerLoads(storeId, since, asOf, limit + 1);
        boolean truncated = rows.size() > limit;
        List<Map<String, Object>> page = truncated ? rows.subList(0, limit) : rows;
        return new ToolResult(Map.of("engineers", page), truncated, null, page.size());
    }

    private ToolResult handleListMyTickets(Map<String, Object> args, Member member, Instant asOf) {
        int limit = Math.max(1, Math.min(20, optionalInt(args, "limit", 20)));
        String statusFilter = null;
        if (args.get("statuses") instanceof List<?> list && !list.isEmpty()) {
            statusFilter = String.valueOf(list.get(0));
        }
        List<Ticket> fetched = ticketMapper.list(
                member.getUserId(), member.getRole().name(), null, statusFilter, null, null, null, null, asOf, 0, limit + 1
        );
        boolean truncated = fetched.size() > limit;
        List<Ticket> page = truncated ? fetched.subList(0, limit) : fetched;
        List<Map<String, Object>> items = page.stream().map(t -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ticketId", Long.toString(t.getId()));
            m.put("ticketNo", t.getTicketNo());
            m.put("storeName", t.getStoreName());
            m.put("status", t.getStatus().name());
            m.put("priority", t.getPriority());
            m.put("submittedAt", t.getSubmittedAt());
            return m;
        }).toList();
        return new ToolResult(Map.of("tickets", items), truncated, null, items.size());
    }

    private ToolResult handleGetShipment(Map<String, Object> args, Member member, Instant asOf) {
        Long ticketId = optionalLong(args, "ticketId");
        Long purchaseOrderId = optionalLong(args, "purchaseOrderId");
        if ((ticketId == null) == (purchaseOrderId == null)) {
            throw new ToolFault("INVALID_ARGUMENT", "ticketId 与 purchaseOrderId 必须二选一");
        }
        if (ticketId != null) {
            ticketAccess.visible(member.getUserId(), ticketId);
            PurchaseOrder po = procurementMapper.active(ticketId);
            if (po == null) {
                throw new ToolFault("NOT_FOUND", UNIFIED_DENIED_MESSAGE);
            }
            purchaseOrderId = po.getId();
        } else {
            PurchaseOrder po = procurementMapper.order(purchaseOrderId);
            if (po == null) {
                throw new ToolFault("NOT_FOUND", UNIFIED_DENIED_MESSAGE);
            }
            ticketAccess.visible(member.getUserId(), po.getTicketId());
        }

        List<Shipment> shipments = logisticsMapper.shipmentsForPurchaseOrder(purchaseOrderId);
        if (shipments.isEmpty()) {
            return new ToolResult(Map.of("purchaseOrderId", Long.toString(purchaseOrderId), "shipments", List.of()), false, null, 0);
        }

        boolean anyTruncated = false;
        List<Map<String, Object>> out = new ArrayList<>();
        for (Shipment s : shipments) {
            List<ShipmentParcel> parcels = logisticsMapper.parcels(s.getId());
            List<ShipmentEvent> rawEvents = logisticsMapper.events(s.getId());
            if (asOf != null) {
                rawEvents = rawEvents.stream().filter(e -> e.getEventTime() == null || !e.getEventTime().isAfter(asOf)).toList();
            }
            boolean trunc = rawEvents.size() > 20;
            if (trunc) {
                anyTruncated = true;
            }
            List<ShipmentEvent> recent = trunc ? rawEvents.subList(rawEvents.size() - 20, rawEvents.size()) : rawEvents;
            List<ShipmentAlert> alerts = logisticsMapper.alerts(s.getId());

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("shipmentId", Long.toString(s.getId()));
            item.put("carrierCode", s.getCarrierCode().name());
            item.put("waybillNo", s.getWaybillNo());
            item.put("state", s.getState().name());
            item.put("projectedState", s.getProjectedState().name());
            item.put("eta", s.getEta());
            item.put("parcels", parcels.stream().map(p -> Map.of("seq", p.getSeq(), "state", p.getState().name())).toList());
            item.put("openAlerts", alerts.stream().filter(a -> "OPEN".equals(a.getStatus()))
                    .map(a -> Map.of("type", a.getAlertType(), "severity", a.getSeverity(), "message", a.getMessage())).toList());
            item.put("recentEvents", recent.stream().map(e -> Map.of(
                    "parcelSeq", e.getParcelSeq(),
                    "normalizedState", e.getNormalizedState().name(),
                    "eventTime", e.getEventTime(),
                    "location", e.getLocation(),
                    "outOfOrder", e.isOutOfOrder(),
                    "late", e.isLate()
            )).toList());
            out.add(item);
        }
        return new ToolResult(Map.of("purchaseOrderId", Long.toString(purchaseOrderId), "shipments", out), anyTruncated, null, out.size());
    }

    private ToolResult handleGetAfterSales(Map<String, Object> args, Member member, Instant asOf) {
        Long ticketId = optionalLong(args, "ticketId");
        Long afterSalesOrderId = optionalLong(args, "afterSalesOrderId");
        if ((ticketId == null) == (afterSalesOrderId == null)) {
            throw new ToolFault("INVALID_ARGUMENT", "ticketId 与 afterSalesOrderId 必须二选一");
        }
        List<AfterSalesOrder> orders;
        if (afterSalesOrderId != null) {
            AfterSalesOrder single = afterSalesMapper.order(afterSalesOrderId);
            if (single == null) {
                throw new ToolFault("NOT_FOUND", UNIFIED_DENIED_MESSAGE);
            }
            ticketAccess.visible(member.getUserId(), single.getSourceTicketId());
            orders = List.of(single);
        } else {
            ticketAccess.visible(member.getUserId(), ticketId);
            orders = afterSalesMapper.list(null, ticketId);
        }
        if (asOf != null) {
            orders = orders.stream().filter(o -> o.getCreatedAt() == null || !o.getCreatedAt().isAfter(asOf)).toList();
        }

        boolean truncated = orders.size() > 20;
        List<AfterSalesOrder> page = truncated ? orders.subList(0, 20) : orders;
        boolean hq = member.getRole() == Role.HQ_ADMIN;

        List<Map<String, Object>> out = new ArrayList<>(page.size());
        for (AfterSalesOrder o : page) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("afterSalesOrderId", Long.toString(o.getId()));
            item.put("type", o.getType().name());
            item.put("status", o.getStatus().name());
            item.put("sourceTicketId", Long.toString(o.getSourceTicketId()));
            item.put("sourceAssetId", o.getSourceAssetId() == null ? null : Long.toString(o.getSourceAssetId()));
            item.put("inWarranty", o.isInWarranty());
            item.put("reason", o.getReason());
            List<AssetReversal> assetRevs = afterSalesMapper.assetReversalsByOrder(o.getId());
            item.put("assetReversals", assetRevs.stream().map(a -> Map.of(
                    "assetId", Long.toString(a.getAssetId()),
                    "fromState", a.getFromState(),
                    "toState", a.getToState(),
                    "reason", a.getReason()
            )).toList());
            if (hq) {
                // 费用与冲正金额仅总部可见，非总部角色结构性裁剪
                List<CostReversal> costRevs = afterSalesMapper.costReversalsByOrder(o.getId());
                item.put("costReversals", costRevs.stream().map(c -> Map.of(
                        "costType", c.getCostType(),
                        "amount", c.getAmount() == null ? "0.00" : c.getAmount().toPlainString(),
                        "reason", c.getReason()
                )).toList());
            }
            out.add(item);
        }
        return new ToolResult(Map.of("orders", out), truncated, null, out.size());
    }

    private ToolResult handleGetWarranty(Map<String, Object> args, Member member, Instant asOf) {
        Long ticketId = optionalLong(args, "ticketId");
        Long assetId = optionalLong(args, "assetId");
        if ((ticketId == null) == (assetId == null)) {
            throw new ToolFault("INVALID_ARGUMENT", "ticketId 与 assetId 必须二选一");
        }
        Instant refTime = asOf != null ? asOf : Instant.now();
        Ticket ticket;
        if (ticketId != null) {
            ticket = ticketAccess.visible(member.getUserId(), ticketId);
        } else {
            List<Map<String, Object>> history = agentMapper.assetHistory(
                    assetId, null, null, member.getUserId(), member.getRole().name(),
                    refTime.minus(3650, ChronoUnit.DAYS), asOf, 1
            );
            if (history.isEmpty()) {
                throw new ToolFault("NOT_FOUND", UNIFIED_DENIED_MESSAGE);
            }
            long latestTicketId = ((Number) history.get(0).get("ticketId")).longValue();
            ticket = ticketAccess.visible(member.getUserId(), latestTicketId);
        }

        WarrantyView w = afterSalesService.evaluateWarrantyForTicket(ticket, refTime);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("ticketId", Long.toString(ticket.getId()));
        data.put("ticketNo", ticket.getTicketNo());
        data.put("categoryCode", w.categoryCode());
        data.put("partsDays", w.partsDays());
        data.put("laborDays", w.laborDays());
        data.put("partsExpiresAt", w.partsExpiresAt());
        data.put("laborExpiresAt", w.laborExpiresAt());
        data.put("partsInWarranty", w.partsInWarranty());
        data.put("laborInWarranty", w.laborInWarranty());
        data.put("inWarranty", w.inWarranty());
        return new ToolResult(data, false, null, 1);
    }

    private List<TicketEvent> filterEventsAsOf(List<TicketEvent> events, Instant asOf) {
        if (asOf == null || events == null) {
            return events == null ? List.of() : events;
        }
        return events.stream().filter(e -> e.getCreatedAt() == null || !e.getCreatedAt().isAfter(asOf)).toList();
    }

    private Map<String, Object> compactEvent(TicketEvent e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", Long.toString(e.getId()));
        m.put("action", e.getAction());
        m.put("fromStatus", e.getFromStatus());
        m.put("toStatus", e.getToStatus());
        m.put("actorRole", e.getActorRole());
        m.put("note", e.getNote());
        m.put("createdAt", e.getCreatedAt());
        return m;
    }

    private void recordAudit(String sessionId, String traceId, String toolName, String argsDigest, String status, long startNs, int bytes) {
        try {
            AgentToolCall call = new AgentToolCall();
            call.setId(UUID.randomUUID().toString());
            call.setSessionId(sessionId);
            call.setTraceId(traceId);
            call.setToolName(toolName);
            call.setArgsDigest(argsDigest);
            call.setStatus(status);
            call.setDurationMs((int) elapsedMs(startNs));
            call.setResultBytes(bytes);
            agentMapper.insertToolCall(call);
        } catch (Exception ignored) {
            // 审计写入失败不覆盖业务响应
        }
    }

    private static long elapsedMs(long startNs) {
        return Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
    }

    private static long requireLong(Map<String, Object> args, String key) {
        Long val = optionalLong(args, key);
        if (val == null || val <= 0) {
            throw new ToolFault("INVALID_ARGUMENT", "缺少合法参数: " + key);
        }
        return val;
    }

    private static Long optionalLong(Map<String, Object> args, String key) {
        Object raw = args.get(key);
        if (raw == null) {
            return null;
        }
        try {
            if (raw instanceof Number n) {
                return n.longValue();
            }
            String s = String.valueOf(raw).strip();
            return s.isEmpty() ? null : Long.parseLong(s);
        } catch (NumberFormatException ex) {
            throw new ToolFault("INVALID_ARGUMENT", "参数格式非法: " + key);
        }
    }

    private static int optionalInt(Map<String, Object> args, String key, int defaultValue) {
        Object raw = args.get(key);
        if (raw == null) {
            return defaultValue;
        }
        try {
            return raw instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(raw).strip());
        } catch (NumberFormatException ex) {
            throw new ToolFault("INVALID_ARGUMENT", "参数格式非法: " + key);
        }
    }

    private static String optionalString(Map<String, Object> args, String key) {
        Object raw = args.get(key);
        if (raw == null) {
            return null;
        }
        String s = String.valueOf(raw).strip();
        return s.isEmpty() ? null : s;
    }

    private String safeJson(Object obj) {
        try {
            return json.writeValueAsString(obj);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private static String sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception ex) {
            return "0".repeat(64);
        }
    }
}
