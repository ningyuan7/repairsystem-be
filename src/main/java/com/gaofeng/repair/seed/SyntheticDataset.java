package com.gaofeng.repair.seed;

import com.gaofeng.repair.procurement.domain.PurchaseStatus;
import com.gaofeng.repair.ticket.domain.TicketStatus;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record SyntheticDataset(
        long seed,
        String policyVersion,
        double effectiveNoiseRate,
        Instant referenceTime,
        List<StoreRow> stores,
        List<UserRow> users,
        List<MemberRow> members,
        List<MemberStoreRow> memberStores,
        List<CategoryRow> categories,
        List<AssetRow> assets,
        List<TicketRow> tickets,
        List<ActiveAssetRow> activeAssets,
        List<TicketEventRow> ticketEvents,
        List<PurchaseOrderRow> purchaseOrders,
        List<PurchaseItemRow> purchaseItems,
        List<MaterialReceiptRow> materialReceipts,
        List<MaterialReceiptItemRow> materialReceiptItems,
        List<CostConfirmationRow> costConfirmations,
        List<AttachmentRow> attachments,
        List<SlaMarkRow> slaMarks,
        List<NotificationRow> notifications
) {
    public record StoreRow(long id, String code, String name, String region, String address, String status, Instant createdAt) {}
    public record UserRow(long id, String phone, String email, String nickname, String passwordHash, Instant createdAt) {}
    public record MemberRow(long userId, String role, String status, String displayName, String contactPhone, Instant createdAt) {}
    public record MemberStoreRow(long userId, long storeId) {}
    public record CategoryRow(long id, String code, String name, String status, Instant createdAt) {}
    public record AssetRow(long id, long storeId, String assetCode, String name, String zone, String brand, String model,
                           String serialNumber, String lifecycle, String healthStatus, Long sourcePurchaseItemId,
                           Long replacedByAssetId, Instant createdAt, Instant updatedAt) {}
    public record TicketRow(long id, String ticketNo, long storeId, long reporterId, Long assetId, Long replacementAssetId,
                            long categoryId, String reportedCategory, String title, String description, String facilitySnapshot,
                            String contactName, String contactPhone, String priority, TicketStatus status, String resolutionPlan,
                            boolean procurementRequired, Long assigneeId, Instant assignedAt, Instant acceptedAt,
                            Instant firstStartedAt, Instant completedRepairAt, Instant submittedForAcceptanceAt,
                            Instant completedAt, Instant submittedAt, int version) {}
    public record ActiveAssetRow(long assetId, long ticketId) {}
    public record TicketEventRow(long id, long ticketId, int ticketVersion, String action, String fromStatus, String toStatus,
                                 long actorId, String actorRole, String visibility, String note, String payload, Instant createdAt) {}
    public record PurchaseOrderRow(long id, long ticketId, PurchaseStatus status, String orderNumber, String supplier,
                                   Instant orderedAt, String currency, BigDecimal adjustmentAmount, BigDecimal confirmedTotal,
                                   Instant receivedAt, int version, Instant createdAt, Instant updatedAt) {}
    public record PurchaseItemRow(long id, long purchaseOrderId, String purpose, String name, String brand, String model,
                                  int quantity, BigDecimal unitPrice, int receivedQuantity, boolean specConfirmed,
                                  Long specConfirmedBy, Instant specConfirmedAt) {}
    public record MaterialReceiptRow(long id, long purchaseOrderId, long receiverId, Instant receivedAt, String note,
                                     String requestKey, Long eventId, Instant createdAt) {}
    public record MaterialReceiptItemRow(long receiptId, long purchaseItemId, int quantity) {}
    public record CostConfirmationRow(long ticketId, BigDecimal laborAmount, BigDecimal otherAmount, String note,
                                      long confirmedBy, Instant confirmedAt) {}
    public record AttachmentRow(String id, long uploaderId, Long storeId, Long ticketId, Long purchaseOrderId, String purpose,
                                String storageBackend, String objectKey, String contentType, int size, String sha256,
                                String status, Instant expiresAt, Long boundEventId, Instant createdAt, byte[] jpegBytes) {}
    public record SlaMarkRow(long id, long ticketId, String kind, String cycleKey, Instant dueAt, Instant notifiedAt) {}
    public record NotificationRow(long id, long recipientId, long eventId, String type, String message, long ticketId,
                                  boolean isRead, Instant readAt, Instant createdAt) {}

    /**
     * 计算确定性业务数据摘要（排除随机加盐的 BCrypt 哈希，覆盖全部业务表记录与附件 SHA-256）。
     */
    public String contentDigest() {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            update(md, "meta", seed, policyVersion, effectiveNoiseRate, referenceTime);
            for (StoreRow r : stores) update(md, "store", r.id, r.code, r.name, r.region, r.address, r.status, r.createdAt);
            for (UserRow r : users) update(md, "user", r.id, r.phone, r.email, r.nickname, r.createdAt);
            for (MemberRow r : members) update(md, "member", r.userId, r.role, r.status, r.displayName, r.contactPhone, r.createdAt);
            for (MemberStoreRow r : memberStores) update(md, "ms", r.userId, r.storeId);
            for (CategoryRow r : categories) update(md, "cat", r.id, r.code, r.name, r.status, r.createdAt);
            for (AssetRow r : assets) {
                update(md, "asset", r.id, r.storeId, r.assetCode, r.name, r.zone, r.brand, r.model,
                        r.serialNumber, r.lifecycle, r.healthStatus, r.sourcePurchaseItemId, r.replacedByAssetId, r.createdAt);
            }
            for (TicketRow r : tickets) {
                update(md, "ticket", r.id, r.ticketNo, r.storeId, r.reporterId, r.assetId, r.replacementAssetId,
                        r.categoryId, r.reportedCategory, r.title, r.description, r.facilitySnapshot, r.priority,
                        r.status, r.resolutionPlan, r.procurementRequired, r.assigneeId, r.assignedAt, r.acceptedAt,
                        r.firstStartedAt, r.completedRepairAt, r.submittedForAcceptanceAt, r.completedAt, r.submittedAt, r.version);
            }
            for (ActiveAssetRow r : activeAssets) update(md, "active", r.assetId, r.ticketId);
            for (TicketEventRow r : ticketEvents) {
                update(md, "event", r.id, r.ticketId, r.ticketVersion, r.action, r.fromStatus, r.toStatus,
                        r.actorId, r.actorRole, r.visibility, r.note, r.payload, r.createdAt);
            }
            for (PurchaseOrderRow r : purchaseOrders) {
                update(md, "po", r.id, r.ticketId, r.status, r.orderNumber, r.supplier, r.orderedAt,
                        r.currency, r.adjustmentAmount, r.confirmedTotal, r.receivedAt, r.version);
            }
            for (PurchaseItemRow r : purchaseItems) {
                update(md, "pi", r.id, r.purchaseOrderId, r.purpose, r.name, r.brand, r.model,
                        r.quantity, r.unitPrice, r.receivedQuantity, r.specConfirmed, r.specConfirmedBy);
            }
            for (MaterialReceiptRow r : materialReceipts) {
                update(md, "mr", r.id, r.purchaseOrderId, r.receiverId, r.receivedAt, r.note, r.requestKey, r.eventId);
            }
            for (MaterialReceiptItemRow r : materialReceiptItems) {
                update(md, "mri", r.receiptId, r.purchaseItemId, r.quantity);
            }
            for (CostConfirmationRow r : costConfirmations) {
                update(md, "cost", r.ticketId, r.laborAmount, r.otherAmount, r.note, r.confirmedBy, r.confirmedAt);
            }
            for (AttachmentRow r : attachments) {
                update(md, "att", r.id, r.uploaderId, r.storeId, r.ticketId, r.purpose, r.storageBackend,
                        r.objectKey, r.contentType, r.size, r.sha256, r.status, r.boundEventId);
            }
            for (SlaMarkRow r : slaMarks) {
                update(md, "sla", r.id, r.ticketId, r.kind, r.cycleKey, r.dueAt, r.notifiedAt);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    private static void update(MessageDigest md, Object... values) {
        for (Object value : values) {
            md.update((value == null ? "<null>" : value.toString()).getBytes(StandardCharsets.UTF_8));
            md.update((byte) '|');
        }
        md.update((byte) '\n');
    }

    public Map<String, Integer> tableCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("repair_stores", stores.size());
        counts.put("users", users.size());
        counts.put("repair_members", members.size());
        counts.put("repair_member_stores", memberStores.size());
        counts.put("repair_categories", categories.size());
        counts.put("repair_assets", assets.size());
        counts.put("repair_tickets", tickets.size());
        counts.put("repair_active_assets", activeAssets.size());
        counts.put("repair_ticket_events", ticketEvents.size());
        counts.put("repair_purchase_orders", purchaseOrders.size());
        counts.put("repair_purchase_items", purchaseItems.size());
        counts.put("repair_material_receipts", materialReceipts.size());
        counts.put("repair_material_receipt_items", materialReceiptItems.size());
        counts.put("repair_cost_confirmations", costConfirmations.size());
        counts.put("repair_attachments", attachments.size());
        counts.put("repair_sla_marks", slaMarks.size());
        counts.put("repair_notifications", notifications.size());
        return counts;
    }
}
