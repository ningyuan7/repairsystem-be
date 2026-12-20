package com.gaofeng.repair.seed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.gaofeng.repair.procurement.domain.PurchaseStatus;
import com.gaofeng.repair.seed.ReviewPolicyEngine.DecisionType;
import com.gaofeng.repair.seed.ReviewPolicyEngine.ReviewContext;
import com.gaofeng.repair.seed.ReviewPolicyEngine.ReviewDecision;
import com.gaofeng.repair.seed.SyntheticDataset.*;
import com.gaofeng.repair.ticket.api.dto.TicketDtos.Snapshot;
import com.gaofeng.repair.ticket.domain.TicketStatus;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

public final class SeedInvariantVerifier {

    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule());

    public record CheckResult(String name, boolean passed, String summary, List<String> violations) {}

    public record ReplayStats(
            int totalReviewedTickets,
            int decidableTickets,
            int undecidedTickets,
            int matchedTickets,
            double agreementRate,
            Map<String, Integer> decisionBreakdown
    ) {}

    public record DistributionStats(
            int totalTickets,
            int recent90DaysTickets,
            int recent30DaysActiveTickets,
            Map<String, Integer> statusCounts,
            Map<String, Integer> slaOverdueCounts,
            double freezerSummerMultiplierActual,
            double repeatFault180dRateActual,
            double acceptanceReturnRateActual,
            double reassignRateActual,
            double withdrawReassignRateActual,
            double partialReceiptRateActual,
            double costConfirmedRateActual
    ) {}

    public record VerificationReport(
            boolean allPassed,
            String policyVersion,
            Instant referenceTime,
            String dataDigest,
            Map<String, Integer> tableCounts,
            List<CheckResult> checks,
            ReplayStats replayStats,
            DistributionStats distributionStats
    ) {}

    private final ReviewPolicy policy;
    private final ReviewPolicyEngine engine;

    public SeedInvariantVerifier(ReviewPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
        this.engine = new ReviewPolicyEngine(policy);
    }

    public VerificationReport verifyInMemory(SyntheticDataset dataset) {
        return verifyLoadedData(dataset, null);
    }

    public VerificationReport verifyDatabase(Connection connection, Path storageDir, Instant referenceTime) throws SQLException {
        Instant ref = referenceTime != null ? referenceTime : policy.referenceTime();
        SyntheticDataset loaded = loadFromDatabase(connection, ref);
        return verifyLoadedData(loaded, storageDir);
    }

    private VerificationReport verifyLoadedData(SyntheticDataset ds, Path storageDir) {
        Map<Long, AssetRow> assetById = ds.assets().stream().collect(Collectors.toMap(AssetRow::id, a -> a));
        Map<Long, CategoryRow> categoryById = ds.categories().stream().collect(Collectors.toMap(CategoryRow::id, c -> c));
        Map<Long, List<TicketEventRow>> eventsByTicket = ds.ticketEvents().stream()
                .collect(Collectors.groupingBy(TicketEventRow::ticketId));
        for (List<TicketEventRow> list : eventsByTicket.values()) {
            list.sort(Comparator.comparingInt(TicketEventRow::ticketVersion));
        }

        Map<Long, List<PurchaseOrderRow>> ordersByTicket = ds.purchaseOrders().stream()
                .collect(Collectors.groupingBy(PurchaseOrderRow::ticketId));
        Map<Long, List<PurchaseItemRow>> itemsByOrder = ds.purchaseItems().stream()
                .collect(Collectors.groupingBy(PurchaseItemRow::purchaseOrderId));
        Map<Long, List<MaterialReceiptRow>> receiptsByOrder = ds.materialReceipts().stream()
                .collect(Collectors.groupingBy(MaterialReceiptRow::purchaseOrderId));
        Map<Long, List<MaterialReceiptItemRow>> receiptItemsByReceipt = ds.materialReceiptItems().stream()
                .collect(Collectors.groupingBy(MaterialReceiptItemRow::receiptId));
        Map<Long, CostConfirmationRow> costByTicket = ds.costConfirmations().stream()
                .collect(Collectors.toMap(CostConfirmationRow::ticketId, c -> c));
        Map<Long, List<AttachmentRow>> attachmentsByTicket = ds.attachments().stream()
                .filter(a -> a.ticketId() != null)
                .collect(Collectors.groupingBy(AttachmentRow::ticketId));

        CheckResult check1 = checkStateMachineAndActiveAssets(ds, eventsByTicket, assetById);
        CheckResult check2 = checkEventsContinuityAndMonotonicity(ds, eventsByTicket);
        CheckResult check3 = checkAmountsEqualDetailSums(ds, itemsByOrder);
        CheckResult check4 = checkMaterialsReadinessAndReplacements(ds, ordersByTicket, itemsByOrder, receiptsByOrder, receiptItemsByReceipt, assetById);
        CheckResult check5 = checkResultPhotosIntegrity(ds, eventsByTicket, attachmentsByTicket, storageDir);
        ReplayOutcome replayOutcome = checkNoiselessRuleReplay(ds, eventsByTicket, assetById, categoryById);

        List<CheckResult> checks = List.of(check1, check2, check3, check4, check5, replayOutcome.check());
        boolean allPassed = checks.stream().allMatch(CheckResult::passed);
        DistributionStats dist = computeDistributionStats(ds, eventsByTicket, ordersByTicket, receiptsByOrder, costByTicket, categoryById);

        return new VerificationReport(
                allPassed,
                policy.version(),
                ds.referenceTime(),
                ds.contentDigest(),
                ds.tableCounts(),
                checks,
                replayOutcome.stats(),
                dist
        );
    }

    private CheckResult checkStateMachineAndActiveAssets(
            SyntheticDataset ds, Map<Long, List<TicketEventRow>> eventsByTicket, Map<Long, AssetRow> assetById
    ) {
        List<String> violations = new ArrayList<>();
        Map<Long, Long> activeByAsset = new HashMap<>();
        Map<Long, Long> activeByTicket = new HashMap<>();
        for (ActiveAssetRow row : ds.activeAssets()) {
            if (activeByAsset.put(row.assetId(), row.ticketId()) != null) {
                violations.add("repair_active_assets 存在重复 asset_id=" + row.assetId());
            }
            if (activeByTicket.put(row.ticketId(), row.assetId()) != null) {
                violations.add("repair_active_assets 存在重复 ticket_id=" + row.ticketId());
            }
        }

        for (TicketRow t : ds.tickets()) {
            List<TicketEventRow> evts = eventsByTicket.getOrDefault(t.id(), List.of());
            if (evts.isEmpty()) {
                violations.add(t.ticketNo() + " 缺少时间线事件");
                continue;
            }
            if (!"submit".equals(evts.get(0).action()) || evts.get(0).fromStatus() != null
                    || !TicketStatus.SUBMITTED.name().equals(evts.get(0).toStatus())) {
                violations.add(t.ticketNo() + " 首条事件不是合法 submit");
            }
            String prevTo = null;
            for (TicketEventRow e : evts) {
                if (prevTo != null && !prevTo.equals(e.fromStatus())) {
                    violations.add(t.ticketNo() + " 事件状态链断裂: prevTo=" + prevTo + " vs from=" + e.fromStatus() + " (v=" + e.ticketVersion() + ")");
                }
                if (!isValidActionTransition(e.action(), e.fromStatus(), e.toStatus())) {
                    violations.add(t.ticketNo() + " 非法动作迁移: action=" + e.action() + " " + e.fromStatus() + "->" + e.toStatus());
                }
                prevTo = e.toStatus();
            }
            if (!t.status().name().equals(prevTo)) {
                violations.add(t.ticketNo() + " 当前状态(" + t.status() + ")与末条事件状态(" + prevTo + ")不一致");
            }

            // 校验 resolution_plan 与 procurement_required 一致性
            if (t.resolutionPlan() != null) {
                boolean expectedProc = !"REPAIR".equals(t.resolutionPlan());
                if (t.procurementRequired() != expectedProc) {
                    violations.add(t.ticketNo() + " resolutionPlan=" + t.resolutionPlan() + " 与 procurementRequired=" + t.procurementRequired() + " 冲突");
                }
            } else if (t.procurementRequired()) {
                violations.add(t.ticketNo() + " 未设定 resolutionPlan 但 procurementRequired=true");
            }

            // 校验 repair_active_assets 占用与释放
            if (!t.status().terminal() && t.assetId() != null) {
                Long occupiedAsset = activeByTicket.get(t.id());
                if (!Objects.equals(occupiedAsset, t.assetId())) {
                    violations.add(t.ticketNo() + " 非终态设施 assetId=" + t.assetId() + " 未正确占用 repair_active_assets");
                }
                AssetRow asset = assetById.get(t.assetId());
                if (asset == null || !"ACTIVE".equals(asset.lifecycle())) {
                    violations.add(t.ticketNo() + " 非终态关联设施不存在或已退役: assetId=" + t.assetId());
                }
            } else if (t.status().terminal()) {
                if (activeByTicket.containsKey(t.id())) {
                    violations.add(t.ticketNo() + " 终态工单仍残留在 repair_active_assets");
                }
            }
        }

        // 校验每个非终态至少 2 张
        for (TicketStatus nonTerminal : EnumSet.of(
                TicketStatus.SUBMITTED, TicketStatus.WAITING_PROCUREMENT, TicketStatus.READY_FOR_DISPATCH,
                TicketStatus.ASSIGNED, TicketStatus.ACCEPTED, TicketStatus.IN_PROGRESS, TicketStatus.WAITING_ACCEPTANCE)) {
            long c = ds.tickets().stream().filter(t -> t.status() == nonTerminal).count();
            if (c < policy.distribution().minPerNonTerminalStatus()) {
                violations.add("非终态 " + nonTerminal + " 工单数不足: " + c + " < " + policy.distribution().minPerNonTerminalStatus());
            }
        }

        String summary = violations.isEmpty()
                ? "全部 " + ds.tickets().size() + " 张工单状态迁移、决策/采购一致性与 " + ds.activeAssets().size() + " 条活动设施占用校验通过"
                : "发现 " + violations.size() + " 项状态机/活动设施违规";
        return new CheckResult("1. 状态机合法性与活动设施占用", violations.isEmpty(), summary, violations);
    }

    private CheckResult checkEventsContinuityAndMonotonicity(
            SyntheticDataset ds, Map<Long, List<TicketEventRow>> eventsByTicket
    ) {
        List<String> violations = new ArrayList<>();
        int totalEvents = 0;
        for (TicketRow t : ds.tickets()) {
            List<TicketEventRow> evts = eventsByTicket.getOrDefault(t.id(), List.of());
            totalEvents += evts.size();
            if (evts.size() != t.version()) {
                violations.add(t.ticketNo() + " 事件数(" + evts.size() + ")与工单 version(" + t.version() + ")不一致");
            }
            Instant prevTs = null;
            for (int i = 0; i < evts.size(); i++) {
                TicketEventRow e = evts.get(i);
                int expectedVer = i + 1;
                if (e.ticketVersion() != expectedVer) {
                    violations.add(t.ticketNo() + " 事件版本号非从 1 连续递增: 期望 " + expectedVer + " 实际 " + e.ticketVersion());
                }
                if (prevTs != null && e.createdAt().isBefore(prevTs)) {
                    violations.add(t.ticketNo() + " 事件时间戳倒流: v=" + e.ticketVersion() + " (" + e.createdAt() + " < " + prevTs + ")");
                }
                prevTs = e.createdAt();
            }
        }
        String summary = violations.isEmpty()
                ? "全部 " + ds.tickets().size() + " 张工单共 " + totalEvents + " 条时间线事件版本号从 1 连续递增、与工单 version 一致且时间戳单调不减"
                : "发现 " + violations.size() + " 项事件连续性违规";
        return new CheckResult("2. 事件数与状态变化数一致性", violations.isEmpty(), summary, violations);
    }

    private CheckResult checkAmountsEqualDetailSums(
            SyntheticDataset ds, Map<Long, List<PurchaseItemRow>> itemsByOrder
    ) {
        List<String> violations = new ArrayList<>();
        int checkedOrders = 0;
        for (PurchaseOrderRow order : ds.purchaseOrders()) {
            checkedOrders++;
            List<PurchaseItemRow> items = itemsByOrder.getOrDefault(order.id(), List.of());
            BigDecimal sum = order.adjustmentAmount();
            for (PurchaseItemRow item : items) {
                if (item.unitPrice().signum() < 0 || item.quantity() < 1) {
                    violations.add("采购单 #" + order.id() + " 明细 #" + item.id() + " 单价或数量非法");
                }
                sum = sum.add(item.unitPrice().multiply(BigDecimal.valueOf(item.quantity())));
            }
            sum = sum.setScale(2, RoundingMode.HALF_UP);
            if (sum.compareTo(order.confirmedTotal().setScale(2, RoundingMode.HALF_UP)) != 0) {
                violations.add("采购单 #" + order.id() + " confirmed_total=" + order.confirmedTotal() + " != 明细汇总+调整=" + sum);
            }
        }
        for (CostConfirmationRow cost : ds.costConfirmations()) {
            if (cost.laborAmount().signum() < 0 || cost.otherAmount().signum() < 0) {
                violations.add("工单 #" + cost.ticketId() + " 费用确认存在负金额");
            }
        }
        String summary = violations.isEmpty()
                ? "全部 " + checkedOrders + " 张采购单 confirmed_total == SUM(qty*unit_price) + adjustment_amount，且 "
                + ds.costConfirmations().size() + " 条费用确认金额合法"
                : "发现 " + violations.size() + " 项金额汇总违规";
        return new CheckResult("3. 金额等于明细之和", violations.isEmpty(), summary, violations);
    }

    private CheckResult checkMaterialsReadinessAndReplacements(
            SyntheticDataset ds,
            Map<Long, List<PurchaseOrderRow>> ordersByTicket,
            Map<Long, List<PurchaseItemRow>> itemsByOrder,
            Map<Long, List<MaterialReceiptRow>> receiptsByOrder,
            Map<Long, List<MaterialReceiptItemRow>> receiptItemsByReceipt,
            Map<Long, AssetRow> assetById
    ) {
        List<String> violations = new ArrayList<>();
        int replacementChecked = 0;

        for (TicketRow t : ds.tickets()) {
            List<PurchaseOrderRow> orders = ordersByTicket.getOrDefault(t.id(), List.of());
            List<PurchaseOrderRow> activeOrders = orders.stream()
                    .filter(o -> o.status() != PurchaseStatus.CANCELLED)
                    .toList();
            if (activeOrders.size() > 1) {
                violations.add(t.ticketNo() + " 存在多张未取消采购单");
            }
            PurchaseOrderRow activePo = activeOrders.isEmpty() ? null : activeOrders.get(0);

            if (activePo != null) {
                List<PurchaseItemRow> items = itemsByOrder.getOrDefault(activePo.id(), List.of());
                long replCount = items.stream().filter(it -> "REPLACEMENT".equals(it.purpose())).count();
                if ("REPLACEMENT".equals(t.resolutionPlan())) {
                    if (replCount != 1 || items.stream().anyMatch(it -> "REPLACEMENT".equals(it.purpose()) && it.quantity() != 1)) {
                        violations.add(t.ticketNo() + " REPLACEMENT 方案采购明细必须有且仅有 1 条 quantity=1 的 REPLACEMENT 项");
                    }
                } else if ("PART_REPAIR".equals(t.resolutionPlan()) && replCount != 0) {
                    violations.add(t.ticketNo() + " PART_REPAIR 方案包含非法的 REPLACEMENT 采购项");
                }

                // 核对每条明细的 received_quantity == SUM(receipt_items.quantity)
                Map<Long, Integer> receiptSums = new HashMap<>();
                for (MaterialReceiptRow r : receiptsByOrder.getOrDefault(activePo.id(), List.of())) {
                    for (MaterialReceiptItemRow line : receiptItemsByReceipt.getOrDefault(r.id(), List.of())) {
                        receiptSums.merge(line.purchaseItemId(), line.quantity(), Integer::sum);
                    }
                }
                for (PurchaseItemRow item : items) {
                    int sumReceived = receiptSums.getOrDefault(item.id(), 0);
                    if (sumReceived != item.receivedQuantity()) {
                        violations.add(t.ticketNo() + " 采购项 #" + item.id() + " received_quantity=" + item.receivedQuantity()
                                + " 与收货明细之和=" + sumReceived + " 不一致");
                    }
                    if (item.receivedQuantity() > item.quantity() || item.receivedQuantity() < 0) {
                        violations.add(t.ticketNo() + " 采购项 #" + item.id() + " received_quantity 越界");
                    }
                }

                boolean allReceived = !items.isEmpty() && items.stream().allMatch(it -> it.receivedQuantity() == it.quantity());
                if (activePo.status() == PurchaseStatus.RECEIVED && !allReceived) {
                    violations.add(t.ticketNo() + " 采购单状态为 RECEIVED 但仍有未收齐明细");
                }
                if (activePo.status() == PurchaseStatus.PARTIALLY_RECEIVED && (allReceived || receiptSums.isEmpty())) {
                    violations.add(t.ticketNo() + " 采购单状态为 PARTIALLY_RECEIVED 但实收数量不处于部分状态");
                }
            }

            // 已开工/提交结果/验收完成的需采购工单必须材料全收齐
            boolean workStarted = t.status() == TicketStatus.IN_PROGRESS
                    || t.status() == TicketStatus.WAITING_ACCEPTANCE
                    || t.status() == TicketStatus.COMPLETED;
            if (t.procurementRequired() && workStarted) {
                if (activePo == null || activePo.status() != PurchaseStatus.RECEIVED) {
                    violations.add(t.ticketNo() + " 已开工/完工但采购单未全收齐");
                } else if (t.firstStartedAt() != null && activePo.receivedAt() != null
                        && activePo.receivedAt().isAfter(t.firstStartedAt())) {
                    violations.add(t.ticketNo() + " 材料收齐时间晚于开工时间");
                }
            }

            // REPLACEMENT 验收通过时，新设施与原设施 replaced_by_asset_id 严格一致
            if (t.status() == TicketStatus.COMPLETED && "REPLACEMENT".equals(t.resolutionPlan())) {
                replacementChecked++;
                if (t.replacementAssetId() == null) {
                    violations.add(t.ticketNo() + " REPLACEMENT 验收完成但缺少 replacement_asset_id");
                } else {
                    AssetRow newAsset = assetById.get(t.replacementAssetId());
                    if (newAsset == null || newAsset.sourcePurchaseItemId() == null) {
                        violations.add(t.ticketNo() + " 替换新设施记录缺失或未关联 source_purchase_item_id");
                    }
                    if (t.assetId() != null) {
                        AssetRow oldAsset = assetById.get(t.assetId());
                        if (oldAsset == null
                                || !"RETIRED".equals(oldAsset.lifecycle())
                                || !Objects.equals(oldAsset.replacedByAssetId(), t.replacementAssetId())) {
                            violations.add(t.ticketNo() + " 原设施 #" + t.assetId() + " 未正确退役或 replaced_by_asset_id 不一致");
                        }
                    }
                }
            }
        }

        String summary = violations.isEmpty()
                ? "全部需采购工单材料就绪、明细实收数量与收货单一致，且 " + replacementChecked + " 笔整机替换资产退役/新置链路校验通过"
                : "发现 " + violations.size() + " 项材料就绪/替换资产违规";
        return new CheckResult("4. 材料就绪与实收数量及替换资产一致性", violations.isEmpty(), summary, violations);
    }

    private CheckResult checkResultPhotosIntegrity(
            SyntheticDataset ds,
            Map<Long, List<TicketEventRow>> eventsByTicket,
            Map<Long, List<AttachmentRow>> attachmentsByTicket,
            Path storageDir
    ) {
        List<String> violations = new ArrayList<>();
        int resultEventCount = 0;
        int checkedFiles = 0;

        for (TicketRow t : ds.tickets()) {
            List<TicketEventRow> submitResults = eventsByTicket.getOrDefault(t.id(), List.of()).stream()
                    .filter(e -> "submit-result".equals(e.action()))
                    .toList();
            if (submitResults.isEmpty()) continue;

            List<AttachmentRow> resultPhotos = attachmentsByTicket.getOrDefault(t.id(), List.of()).stream()
                    .filter(a -> "RESULT".equals(a.purpose()) && "BOUND".equals(a.status()))
                    .toList();

            for (TicketEventRow resEvt : submitResults) {
                resultEventCount++;
                List<AttachmentRow> bound = resultPhotos.stream()
                        .filter(a -> Objects.equals(a.boundEventId(), resEvt.id()))
                        .toList();
                if (bound.isEmpty()) {
                    violations.add(t.ticketNo() + " submit-result 事件 #" + resEvt.id() + " 缺少绑定的 RESULT 照片附件");
                    continue;
                }
                for (AttachmentRow att : bound) {
                    if (!att.objectKey().matches("[a-f0-9-]{36}\\.jpg")) {
                        violations.add("附件 " + att.id() + " object_key 不符合本地私有存储正则: " + att.objectKey());
                    }
                    byte[] bytes = att.jpegBytes();
                    if (storageDir != null) {
                        Path file = storageDir.resolve(att.objectKey()).normalize();
                        if (!Files.isRegularFile(file)) {
                            violations.add("附件文件缺失: " + file);
                            continue;
                        }
                        try {
                            bytes = Files.readAllBytes(file);
                        } catch (IOException ex) {
                            violations.add("附件文件不可读: " + file + " (" + ex.getMessage() + ")");
                            continue;
                        }
                    }
                    if (bytes == null || bytes.length < 4
                            || (bytes[0] & 0xFF) != 0xFF || (bytes[1] & 0xFF) != 0xD8
                            || (bytes[bytes.length - 2] & 0xFF) != 0xFF || (bytes[bytes.length - 1] & 0xFF) != 0xD9) {
                        violations.add("附件 " + att.id() + " 不是合法 JPEG 文件头尾");
                        continue;
                    }
                    if (bytes.length != att.size() || !MinimalJpegGenerator.sha256Hex(bytes).equals(att.sha256())) {
                        violations.add("附件 " + att.id() + " 字节大小或 SHA-256 与数据库元数据不一致");
                        continue;
                    }
                    try {
                        BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
                        if (img == null || img.getWidth() < 1 || img.getHeight() < 1) {
                            violations.add("附件 " + att.id() + " ImageIO 解码失败");
                        } else {
                            checkedFiles++;
                        }
                    } catch (IOException ex) {
                        violations.add("附件 " + att.id() + " 解码异常: " + ex.getMessage());
                    }
                }
            }
        }

        String summary = violations.isEmpty()
                ? "全部 " + resultEventCount + " 次维修结果提交均已绑定合法 JPG 附件，共校验 " + checkedFiles + " 张 JPEG 可正常解码"
                : "发现 " + violations.size() + " 项结果照片完整性违规";
        return new CheckResult("5. 维修结果照片完整性", violations.isEmpty(), summary, violations);
    }

    private ReplayOutcome checkNoiselessRuleReplay(
            SyntheticDataset ds,
            Map<Long, List<TicketEventRow>> eventsByTicket,
            Map<Long, AssetRow> assetById,
            Map<Long, CategoryRow> categoryById
    ) {
        List<String> violations = new ArrayList<>();
        int totalReviewed = 0;
        int decidable = 0;
        int undecided = 0;
        int matched = 0;
        Map<String, Integer> breakdown = new LinkedHashMap<>();
        for (DecisionType type : DecisionType.values()) {
            breakdown.put(type.name(), 0);
        }

        // 建立每台设施所有 COMPLETED 工单的完成时间列表，供严格按 asOf 重算过去 180 天已完成维修次数
        Map<Long, List<TicketRow>> completedByAsset = new HashMap<>();
        for (TicketRow t : ds.tickets()) {
            if (t.assetId() != null && t.status() == TicketStatus.COMPLETED && t.completedAt() != null) {
                completedByAsset.computeIfAbsent(t.assetId(), k -> new ArrayList<>()).add(t);
            }
        }

        int historyDays = policy.thresholds().repeatHistoryDays();

        for (TicketRow t : ds.tickets()) {
            List<TicketEventRow> evts = eventsByTicket.getOrDefault(t.id(), List.of());
            TicketEventRow reviewEvt = evts.stream()
                    .filter(e -> "approve".equals(e.action()) || "reject".equals(e.action()))
                    .findFirst()
                    .orElse(null);
            if (reviewEvt == null) {
                continue; // 尚未审核或门店审核前撤销，不计入审核回放
            }
            totalReviewed++;
            Instant asOf = reviewEvt.createdAt();

            Snapshot snapshot = readSnapshot(t.facilitySnapshot());
            String categoryName = t.reportedCategory() != null
                    ? t.reportedCategory()
                    : (categoryById.containsKey(t.categoryId()) ? categoryById.get(t.categoryId()).name() : "");

            int completedLastWindow = 0;
            Double assetAgeYears = null;
            if (t.assetId() != null) {
                Instant windowStart = asOf.minus(historyDays, ChronoUnit.DAYS);
                for (TicketRow other : completedByAsset.getOrDefault(t.assetId(), List.of())) {
                    if (other.id() == t.id()) continue;
                    if (!other.completedAt().isBefore(windowStart) && other.completedAt().isBefore(asOf)) {
                        completedLastWindow++;
                    }
                }
                AssetRow asset = assetById.get(t.assetId());
                if (asset != null) {
                    long ageDays = ChronoUnit.DAYS.between(asset.createdAt(), asOf);
                    assetAgeYears = Math.max(0.0, ageDays / 365.25);
                }
            }

            ReviewContext ctx = new ReviewContext(
                    categoryName,
                    snapshot.facilityName(),
                    snapshot.brand(),
                    snapshot.model(),
                    t.title(),
                    t.description(),
                    t.assetId() != null,
                    completedLastWindow,
                    assetAgeYears
            );
            ReviewDecision expected = engine.evaluate(ctx);
            breakdown.merge(expected.decisionType().name(), 1, Integer::sum);

            if (expected.decisionType() == DecisionType.UNDECIDED) {
                // UNDECIDED 单独报告数量，不计入一致率分母
                undecided++;
                continue;
            }
            decidable++;

            boolean actualRejected = "reject".equals(reviewEvt.action());
            boolean isMatch;
            if (expected.decisionType() == DecisionType.REJECTED) {
                isMatch = actualRejected;
            } else {
                isMatch = !actualRejected
                        && Objects.equals(expected.resolutionPlan(), t.resolutionPlan())
                        && Objects.equals(expected.procurementRequired(), t.procurementRequired());
            }
            if (isMatch) {
                matched++;
            }
        }

        double agreementRate = decidable == 0 ? 0.0 : (double) matched / decidable;
        if (decidable == 0) {
            violations.add("无噪声规则回放可判定工单数为 0");
        }
        if (undecided == 0) {
            violations.add("未检测到任何 UNDECIDED（信息不足）工单");
        }
        // 当使用默认噪声率（10%）或接近 10% 时，校验一致率落在合理区间
        double expectedAgreement = 1.0 - ds.effectiveNoiseRate();
        if (Math.abs(agreementRate - expectedAgreement) > 0.05) {
            violations.add(String.format("回放一致率 %.2f%% 偏离预期 %.2f%% 超过 5%% 容差",
                    agreementRate * 100.0, expectedAgreement * 100.0));
        }

        ReplayStats stats = new ReplayStats(totalReviewed, decidable, undecided, matched, agreementRate, breakdown);
        String summary = String.format(
                "已审核工单 %d 张（可判定分母 %d，UNDECIDED 单独统计 %d 不入分母），无噪声规则对照命中 %d/%d，一致率 %.2f%%",
                totalReviewed, decidable, undecided, matched, decidable, agreementRate * 100.0
        );
        return new ReplayOutcome(
                new CheckResult("6. 无噪声规则按 asOf 回放对照自检", violations.isEmpty(), summary, violations),
                stats
        );
    }

    private DistributionStats computeDistributionStats(
            SyntheticDataset ds,
            Map<Long, List<TicketEventRow>> eventsByTicket,
            Map<Long, List<PurchaseOrderRow>> ordersByTicket,
            Map<Long, List<MaterialReceiptRow>> receiptsByOrder,
            Map<Long, CostConfirmationRow> costByTicket,
            Map<Long, CategoryRow> categoryById
    ) {
        Instant ref = ds.referenceTime();
        Instant cutoff90 = ref.minus(90, ChronoUnit.DAYS);
        Instant cutoff30 = ref.minus(30, ChronoUnit.DAYS);

        int recent90 = 0;
        int recent30Active = 0;
        Map<String, Integer> statusCounts = new LinkedHashMap<>();
        for (TicketStatus s : TicketStatus.values()) statusCounts.put(s.name(), 0);

        Map<String, Integer> slaOverdueCounts = new LinkedHashMap<>();
        slaOverdueCounts.put("REVIEW", 0);
        slaOverdueCounts.put("ACCEPT", 0);
        slaOverdueCounts.put("REPAIR", 0);
        slaOverdueCounts.put("ACCEPTANCE", 0);

        int summerFreezer = 0;
        int nonSummerFreezer = 0;
        int repeatEligible = 0;
        int repeatHits = 0;
        int submittedResultTickets = 0;
        int returnedTickets = 0;
        int assignedTickets = 0;
        int reassignedTickets = 0;
        int withdrawReassignedTickets = 0;
        int completedTickets = 0;
        int costConfirmedCompleted = 0;

        Map<Long, List<Instant>> assetCompletions = new HashMap<>();
        for (TicketRow t : ds.tickets()) {
            if (t.assetId() != null && t.status() == TicketStatus.COMPLETED && t.completedAt() != null) {
                assetCompletions.computeIfAbsent(t.assetId(), k -> new ArrayList<>()).add(t.completedAt());
            }
        }

        for (TicketRow t : ds.tickets()) {
            statusCounts.merge(t.status().name(), 1, Integer::sum);
            if (!t.submittedAt().isBefore(cutoff90)) recent90++;
            if (!t.status().terminal() && !t.submittedAt().isBefore(cutoff30)) recent30Active++;

            // SLA 超时统计（与 SlaScanner 和 ReportMapper 口径一致）
            if (t.status() == TicketStatus.SUBMITTED
                    && t.submittedAt().plus(Duration.ofHours(policy.slaHours().review())).isBefore(ref)) {
                slaOverdueCounts.merge("REVIEW", 1, Integer::sum);
            } else if (t.status() == TicketStatus.ASSIGNED && t.assignedAt() != null
                    && t.assignedAt().plus(Duration.ofHours(policy.slaHours().accept())).isBefore(ref)) {
                slaOverdueCounts.merge("ACCEPT", 1, Integer::sum);
            } else if (t.status() == TicketStatus.IN_PROGRESS && t.firstStartedAt() != null
                    && t.firstStartedAt().plus(Duration.ofHours(policy.slaHours().repair())).isBefore(ref)) {
                slaOverdueCounts.merge("REPAIR", 1, Integer::sum);
            } else if (t.status() == TicketStatus.WAITING_ACCEPTANCE && t.submittedForAcceptanceAt() != null
                    && t.submittedForAcceptanceAt().plus(Duration.ofHours(policy.slaHours().acceptance())).isBefore(ref)) {
                slaOverdueCounts.merge("ACCEPTANCE", 1, Integer::sum);
            }

            // 冷柜夏季倍率
            String catName = t.reportedCategory() != null
                    ? t.reportedCategory()
                    : (categoryById.containsKey(t.categoryId()) ? categoryById.get(t.categoryId()).name() : "");
            if (catName.contains("冷柜")) {
                int month = t.submittedAt().atOffset(ZoneOffset.UTC).getMonthValue();
                if (policy.distribution().freezerSummerMonths().contains(month)) summerFreezer++;
                else nonSummerFreezer++;
            }

            // 180 天重复故障率
            if (t.assetId() != null) {
                repeatEligible++;
                Instant winStart = t.submittedAt().minus(policy.thresholds().repeatHistoryDays(), ChronoUnit.DAYS);
                boolean hadRecent = assetCompletions.getOrDefault(t.assetId(), List.of()).stream()
                        .anyMatch(done -> !done.isBefore(winStart) && done.isBefore(t.submittedAt()));
                if (hadRecent) repeatHits++;
            }

            List<TicketEventRow> evts = eventsByTicket.getOrDefault(t.id(), List.of());
            boolean hasAssign = evts.stream().anyMatch(e -> "assign".equals(e.action()));
            if (hasAssign) assignedTickets++;
            if (evts.stream().anyMatch(e -> "reassign".equals(e.action()))) reassignedTickets++;
            if (evts.stream().anyMatch(e -> "withdraw-assignment".equals(e.action()))) withdrawReassignedTickets++;
            if (evts.stream().anyMatch(e -> "submit-result".equals(e.action()))) submittedResultTickets++;
            if (evts.stream().anyMatch(e -> "return".equals(e.action()))) returnedTickets++;

            if (t.status() == TicketStatus.COMPLETED) {
                completedTickets++;
                if (costByTicket.containsKey(t.id())) costConfirmedCompleted++;
            }
        }

        int receivedOrders = 0;
        int splitReceiptOrders = 0;
        for (List<PurchaseOrderRow> list : ordersByTicket.values()) {
            for (PurchaseOrderRow po : list) {
                if (po.status() == PurchaseStatus.RECEIVED) {
                    receivedOrders++;
                    if (receiptsByOrder.getOrDefault(po.id(), List.of()).size() >= 2) {
                        splitReceiptOrders++;
                    }
                }
            }
        }

        int summerMonths = policy.distribution().freezerSummerMonths().size();
        int nonSummerMonths = Math.max(1, 12 - summerMonths);
        double summerAvg = summerMonths == 0 ? 0.0 : (double) summerFreezer / summerMonths;
        double nonSummerAvg = (double) nonSummerFreezer / nonSummerMonths;
        double freezerMult = nonSummerAvg == 0.0 ? 0.0 : summerAvg / nonSummerAvg;

        return new DistributionStats(
                ds.tickets().size(),
                recent90,
                recent30Active,
                statusCounts,
                slaOverdueCounts,
                freezerMult,
                ratio(repeatHits, repeatEligible),
                ratio(returnedTickets, submittedResultTickets),
                ratio(reassignedTickets, assignedTickets),
                ratio(withdrawReassignedTickets, assignedTickets),
                ratio(splitReceiptOrders, receivedOrders),
                ratio(costConfirmedCompleted, completedTickets)
        );
    }

    private SyntheticDataset loadFromDatabase(Connection conn, Instant referenceTime) throws SQLException {
        List<StoreRow> stores = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT id,code,name,region,address,status,created_at FROM repair_stores ORDER BY id")) {
            while (rs.next()) {
                stores.add(new StoreRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), toInstant(rs.getTimestamp(7))));
            }
        }

        List<UserRow> users = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT id,phone,email,nickname,password_hash,created_at FROM users ORDER BY id")) {
            while (rs.next()) {
                users.add(new UserRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), toInstant(rs.getTimestamp(6))));
            }
        }

        List<MemberRow> members = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT user_id,role,status,display_name,contact_phone,created_at FROM repair_members ORDER BY user_id")) {
            while (rs.next()) {
                members.add(new MemberRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), toInstant(rs.getTimestamp(6))));
            }
        }

        List<MemberStoreRow> memberStores = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT user_id,store_id FROM repair_member_stores ORDER BY user_id,store_id")) {
            while (rs.next()) {
                memberStores.add(new MemberStoreRow(rs.getLong(1), rs.getLong(2)));
            }
        }

        List<CategoryRow> categories = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT id,code,name,status,created_at FROM repair_categories ORDER BY id")) {
            while (rs.next()) {
                categories.add(new CategoryRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        toInstant(rs.getTimestamp(5))));
            }
        }

        List<AssetRow> assets = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT id,store_id,asset_code,name,zone,brand,model,serial_number,lifecycle,health_status,"
                             + "source_purchase_item_id,replaced_by_asset_id,created_at,updated_at FROM repair_assets ORDER BY id")) {
            while (rs.next()) {
                assets.add(new AssetRow(
                        rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10),
                        nullableLong(rs, 11), nullableLong(rs, 12), toInstant(rs.getTimestamp(13)), toInstant(rs.getTimestamp(14))
                ));
            }
        }

        List<TicketRow> tickets = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT id,ticket_no,store_id,reporter_id,asset_id,replacement_asset_id,category_id,reported_category,"
                             + "title,description,facility_snapshot,contact_name,contact_phone,priority,status,resolution_plan,"
                             + "procurement_required,assignee_id,assigned_at,accepted_at,first_started_at,completed_repair_at,"
                             + "submitted_for_acceptance_at,completed_at,submitted_at,version FROM repair_tickets ORDER BY id")) {
            while (rs.next()) {
                tickets.add(new TicketRow(
                        rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4),
                        nullableLong(rs, 5), nullableLong(rs, 6), rs.getLong(7), rs.getString(8),
                        rs.getString(9), rs.getString(10), rs.getString(11), rs.getString(12), rs.getString(13),
                        rs.getString(14), TicketStatus.valueOf(rs.getString(15)), rs.getString(16),
                        rs.getBoolean(17), nullableLong(rs, 18), toInstant(rs.getTimestamp(19)),
                        toInstant(rs.getTimestamp(20)), toInstant(rs.getTimestamp(21)), toInstant(rs.getTimestamp(22)),
                        toInstant(rs.getTimestamp(23)), toInstant(rs.getTimestamp(24)), toInstant(rs.getTimestamp(25)),
                        rs.getInt(26)
                ));
            }
        }

        List<ActiveAssetRow> activeAssets = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT asset_id,ticket_id FROM repair_active_assets ORDER BY asset_id")) {
            while (rs.next()) {
                activeAssets.add(new ActiveAssetRow(rs.getLong(1), rs.getLong(2)));
            }
        }

        List<TicketEventRow> ticketEvents = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT id,ticket_id,ticket_version,action,from_status,to_status,actor_id,actor_role,"
                             + "visibility,note,payload,created_at FROM repair_ticket_events ORDER BY id")) {
            while (rs.next()) {
                ticketEvents.add(new TicketEventRow(
                        rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getLong(7), rs.getString(8), rs.getString(9), rs.getString(10),
                        rs.getString(11), toInstant(rs.getTimestamp(12))
                ));
            }
        }

        List<PurchaseOrderRow> purchaseOrders = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT id,ticket_id,status,order_number,supplier,ordered_at,currency,adjustment_amount,"
                             + "confirmed_total,received_at,version,created_at,updated_at FROM repair_purchase_orders ORDER BY id")) {
            while (rs.next()) {
                purchaseOrders.add(new PurchaseOrderRow(
                        rs.getLong(1), rs.getLong(2), PurchaseStatus.valueOf(rs.getString(3)), rs.getString(4),
                        rs.getString(5), toInstant(rs.getTimestamp(6)), rs.getString(7), rs.getBigDecimal(8),
                        rs.getBigDecimal(9), toInstant(rs.getTimestamp(10)), rs.getInt(11),
                        toInstant(rs.getTimestamp(12)), toInstant(rs.getTimestamp(13))
                ));
            }
        }

        List<PurchaseItemRow> purchaseItems = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT id,purchase_order_id,purpose,name,brand,model,quantity,unit_price,received_quantity,"
                             + "spec_confirmed,spec_confirmed_by,spec_confirmed_at FROM repair_purchase_items ORDER BY id")) {
            while (rs.next()) {
                purchaseItems.add(new PurchaseItemRow(
                        rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getInt(7), rs.getBigDecimal(8), rs.getInt(9),
                        rs.getBoolean(10), nullableLong(rs, 11), toInstant(rs.getTimestamp(12))
                ));
            }
        }

        List<MaterialReceiptRow> materialReceipts = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT id,purchase_order_id,receiver_id,received_at,note,request_key,event_id,created_at "
                             + "FROM repair_material_receipts ORDER BY id")) {
            while (rs.next()) {
                materialReceipts.add(new MaterialReceiptRow(
                        rs.getLong(1), rs.getLong(2), rs.getLong(3), toInstant(rs.getTimestamp(4)),
                        rs.getString(5), rs.getString(6), nullableLong(rs, 7), toInstant(rs.getTimestamp(8))
                ));
            }
        }

        List<MaterialReceiptItemRow> materialReceiptItems = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT receipt_id,purchase_item_id,quantity FROM repair_material_receipt_items ORDER BY receipt_id,purchase_item_id")) {
            while (rs.next()) {
                materialReceiptItems.add(new MaterialReceiptItemRow(rs.getLong(1), rs.getLong(2), rs.getInt(3)));
            }
        }

        List<CostConfirmationRow> costConfirmations = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT ticket_id,labor_amount,other_amount,note,confirmed_by,confirmed_at "
                             + "FROM repair_cost_confirmations ORDER BY ticket_id")) {
            while (rs.next()) {
                costConfirmations.add(new CostConfirmationRow(
                        rs.getLong(1), rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getString(4),
                        rs.getLong(5), toInstant(rs.getTimestamp(6))
                ));
            }
        }

        List<AttachmentRow> attachments = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT id,uploader_id,store_id,ticket_id,purchase_order_id,purpose,storage_backend,object_key,"
                             + "content_type,size,sha256,status,expires_at,bound_event_id,created_at "
                             + "FROM repair_attachments ORDER BY created_at,id")) {
            while (rs.next()) {
                attachments.add(new AttachmentRow(
                        rs.getString(1), rs.getLong(2), nullableLong(rs, 3), nullableLong(rs, 4), nullableLong(rs, 5),
                        rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getInt(10),
                        rs.getString(11), rs.getString(12), toInstant(rs.getTimestamp(13)), nullableLong(rs, 14),
                        toInstant(rs.getTimestamp(15)), null
                ));
            }
        }

        List<SlaMarkRow> slaMarks = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT id,ticket_id,kind,cycle_key,due_at,notified_at FROM repair_sla_marks ORDER BY id")) {
            while (rs.next()) {
                slaMarks.add(new SlaMarkRow(
                        rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                        toInstant(rs.getTimestamp(5)), toInstant(rs.getTimestamp(6))
                ));
            }
        }

        List<NotificationRow> notifications = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT id,recipient_id,event_id,type,message,ticket_id,is_read,read_at,created_at "
                             + "FROM repair_notifications ORDER BY id")) {
            while (rs.next()) {
                notifications.add(new NotificationRow(
                        rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5),
                        rs.getLong(6), rs.getBoolean(7), toInstant(rs.getTimestamp(8)), toInstant(rs.getTimestamp(9))
                ));
            }
        }

        return new SyntheticDataset(
                policy.defaultSeed(), policy.version(), policy.noise().totalRate(), referenceTime,
                stores, users, members, memberStores, categories, assets, tickets, activeAssets,
                ticketEvents, purchaseOrders, purchaseItems, materialReceipts, materialReceiptItems,
                costConfirmations, attachments, slaMarks, notifications
        );
    }

    private static boolean isValidActionTransition(String action, String from, String to) {
        return switch (action) {
            case "submit" -> from == null && "SUBMITTED".equals(to);
            case "asset-link" -> "SUBMITTED".equals(from) && "SUBMITTED".equals(to);
            case "approve" -> "SUBMITTED".equals(from) && ("WAITING_PROCUREMENT".equals(to) || "READY_FOR_DISPATCH".equals(to));
            case "reject" -> "SUBMITTED".equals(from) && "REJECTED".equals(to);
            case "cancel" -> ("SUBMITTED".equals(from) || "WAITING_PROCUREMENT".equals(from)) && "CANCELLED".equals(to);
            case "purchase-create", "purchase-draft", "purchase-image" -> "WAITING_PROCUREMENT".equals(from) && "WAITING_PROCUREMENT".equals(to);
            case "purchase-place" -> "WAITING_PROCUREMENT".equals(from) && "READY_FOR_DISPATCH".equals(to);
            case "purchase-cancel" -> ("WAITING_PROCUREMENT".equals(from) || "READY_FOR_DISPATCH".equals(from)) && "WAITING_PROCUREMENT".equals(to);
            case "materials-received" -> from != null && from.equals(to) && !TicketStatus.valueOf(from).terminal();
            case "assign" -> "READY_FOR_DISPATCH".equals(from) && "ASSIGNED".equals(to);
            case "withdraw-assignment" -> ("ASSIGNED".equals(from) || "ACCEPTED".equals(from)) && "READY_FOR_DISPATCH".equals(to);
            case "accept" -> "ASSIGNED".equals(from) && "ACCEPTED".equals(to);
            case "appointment" -> ("ACCEPTED".equals(from) || "IN_PROGRESS".equals(from)) && from.equals(to);
            case "start" -> "ACCEPTED".equals(from) && "IN_PROGRESS".equals(to);
            case "work-records" -> "IN_PROGRESS".equals(from) && "IN_PROGRESS".equals(to);
            case "reassign" -> "IN_PROGRESS".equals(from) && "ASSIGNED".equals(to);
            case "submit-result" -> "IN_PROGRESS".equals(from) && "WAITING_ACCEPTANCE".equals(to);
            case "return" -> "WAITING_ACCEPTANCE".equals(from) && "IN_PROGRESS".equals(to);
            case "confirm" -> "WAITING_ACCEPTANCE".equals(from) && "COMPLETED".equals(to);
            case "costs-confirmed" -> ("WAITING_ACCEPTANCE".equals(from) || "COMPLETED".equals(from)) && from.equals(to);
            default -> false;
        };
    }

    private static Snapshot readSnapshot(String json) {
        try {
            return JSON.readValue(json, Snapshot.class);
        } catch (Exception ex) {
            return new Snapshot("", "", "", null, null, null, null);
        }
    }

    private static double ratio(int num, int den) {
        return den == 0 ? 0.0 : (double) num / den;
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    private static Long nullableLong(ResultSet rs, int index) throws SQLException {
        long val = rs.getLong(index);
        return rs.wasNull() ? null : val;
    }

    private record ReplayOutcome(CheckResult check, ReplayStats stats) {}
}
