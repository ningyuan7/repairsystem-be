package com.gaofeng.repair.seed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.gaofeng.repair.procurement.domain.PurchaseStatus;
import com.gaofeng.repair.seed.ReviewPolicyEngine.DecisionType;
import com.gaofeng.repair.seed.ReviewPolicyEngine.ReviewContext;
import com.gaofeng.repair.seed.ReviewPolicyEngine.ReviewDecision;
import com.gaofeng.repair.seed.SyntheticDataset.*;
import com.gaofeng.repair.ticket.api.dto.TicketDtos.EventPayload;
import com.gaofeng.repair.ticket.api.dto.TicketDtos.Snapshot;
import com.gaofeng.repair.ticket.domain.TicketStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

public final class SyntheticDataGenerator {

    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule());

    private static final List<String> REGIONS = List.of("华东", "华南", "华北", "西南");
    private static final List<StoreTemplate> STORE_TEMPLATES = List.of(
            new StoreTemplate("ST-01", "上海静安旗舰店", "华东", "上海市静安区南京西路1268号"),
            new StoreTemplate("ST-02", "上海徐汇汇金店", "华东", "上海市徐汇区肇嘉浜路998号"),
            new StoreTemplate("ST-03", "杭州西湖银泰店", "华东", "杭州市上城区延安路98号"),
            new StoreTemplate("ST-04", "南京新街口中心店", "华东", "南京市秦淮区中山南路18号"),
            new StoreTemplate("ST-05", "广州天河正佳店", "华南", "广州市天河区天河路228号"),
            new StoreTemplate("ST-06", "深圳南山海岸城店", "华南", "深圳市南山区文心五路33号"),
            new StoreTemplate("ST-07", "深圳福田星河店", "华南", "深圳市福田区福华三路268号"),
            new StoreTemplate("ST-08", "厦门思明中华城店", "华南", "厦门市思明区思明南路189号"),
            new StoreTemplate("ST-09", "北京朝阳三里屯店", "华北", "北京市朝阳区三里屯路19号"),
            new StoreTemplate("ST-10", "北京海淀中关村店", "华北", "北京市海淀区中关村大街15号"),
            new StoreTemplate("ST-11", "天津和平滨江道店", "华北", "天津市和平区滨江道168号"),
            new StoreTemplate("ST-12", "青岛市南万象城店", "华北", "青岛市市南区山东路6号"),
            new StoreTemplate("ST-13", "成都锦江春熙店", "西南", "成都市锦江区春熙路东段88号"),
            new StoreTemplate("ST-14", "重庆渝中解放碑店", "西南", "重庆市渝中区民权路28号"),
            new StoreTemplate("ST-15", "昆明五华南屏街店", "西南", "昆明市五华区南屏街68号")
    );

    private static final List<CategorySpec> CATEGORY_SPECS = List.of(
            new CategorySpec(2L, "FREEZER", "冷柜", 22,
                    List.of("立式双门冷柜", "卧式深冷冰柜", "风幕冷藏展示柜"),
                    List.of("后厨冷链区", "前厅饮品区", "原料冻库"),
                    List.of("星星", "海尔商用", "澳柯玛"),
                    List.of("XF-600L", "SC-520B", "DW-480W"),
                    List.of("冷柜-后厨冷链", "冷柜-展示柜"),
                    List.of("压缩机配件", "温控器", "门封条", "温度传感器"),
                    new BigDecimal("4200.00"), new BigDecimal("6800.00")),
            new CategorySpec(3L, "ICE_MAKER", "制冰机", 14,
                    List.of("商用方块制冰机", "吧台子弹头制冰机"),
                    List.of("吧台制冰区", "后厨备料区"),
                    List.of("雪人", "惠康商用", "星崎"),
                    List.of("XR-220P", "HK-180S", "KM-260A"),
                    List.of("制冰机-吧台主用", "制冰机-备料区"),
                    List.of("水泵", "电磁阀", "温控器", "散热风扇"),
                    new BigDecimal("3600.00"), new BigDecimal("5800.00")),
            new CategorySpec(4L, "HVAC", "空调", 14,
                    List.of("商用嵌入式空调", "天花风管机"),
                    List.of("前厅客座区", "收银大厅", "二楼包间区"),
                    List.of("格力商用", "美的中央", "大金"),
                    List.of("FGR-72C", "MDV-120", "FXDP-90"),
                    List.of("空调-前厅风管", "空调-客座内机"),
                    List.of("主板", "温度传感器", "散热风扇", "继电器"),
                    new BigDecimal("4800.00"), new BigDecimal("7900.00")),
            new CategorySpec(5L, "POS_IT", "收银IT", 14,
                    List.of("双屏POS收银主机", "热敏小票打印机", "扫码收银终端"),
                    List.of("前厅主收银台", "外卖接单台"),
                    List.of("商米", "佳博", "海信商用"),
                    List.of("T2-PRO", "GP-80250", "HK568"),
                    List.of("收银IT-主收银", "收银IT-外卖打印"),
                    List.of("打印头", "电源模块", "主板"),
                    new BigDecimal("1400.00"), new BigDecimal("3200.00")),
            new CategorySpec(6L, "ELECTRICAL", "照明电气", 12,
                    List.of("LED轨道主灯组", "配电箱空开模块", "冷链专用插座箱"),
                    List.of("前厅主通道", "后厨配电间", "门头灯箱区"),
                    List.of("雷士商用", "施耐德", "正泰"),
                    List.of("NVC-36W", "IC65N-32A", "NXB-63"),
                    List.of("照明电气-前厅灯具", "照明电气-配电箱"),
                    List.of("LED驱动电源", "继电器", "电源模块"),
                    new BigDecimal("950.00"), new BigDecimal("2100.00")),
            new CategorySpec(7L, "KITCHEN", "后厨设备", 14,
                    List.of("商用大功率电磁炉", "智能万能蒸烤箱", "油烟净化一体机", "商用揭盖洗碗机"),
                    List.of("后厨热厨区", "洗消间", "烘焙备餐区"),
                    List.of("美的商用", "莱恩克斯", "科蓝"),
                    List.of("MC-5000", "LX-10E", "KL-8000"),
                    List.of("后厨设备-热厨", "后厨设备-洗消"),
                    List.of("加热管", "主板", "温控器", "散热风扇"),
                    new BigDecimal("3200.00"), new BigDecimal("6500.00")),
            new CategorySpec(8L, "PLUMBING", "给排水与温控", 10,
                    List.of("商用净水过滤系统", "步进式开水器", "后厨排风风机"),
                    List.of("水吧净水间", "洗消水池区", "排风管道间"),
                    List.of("3M商用", "吉之美", "绿岛风"),
                    List.of("ICE140-S", "GB-60L", "NED-350"),
                    List.of("给排水-净水设备", "给排水-开水器"),
                    List.of("电磁阀", "水泵", "加热管", "温度传感器"),
                    new BigDecimal("1800.00"), new BigDecimal("3800.00"))
    );

    private static final List<String> SUPPLIERS = List.of(
            "上海联众冷链配件有限公司",
            "华东商用厨具供应链中心",
            "星辰机电原厂备件商贸",
            "智联门店IT设备服务商",
            "德信制冷设备直供中心",
            "鹏城商业设施综合耗材部"
    );

    private static final int[] ENGINEER_WEIGHTS = {26, 22, 16, 13, 10, 6, 4, 3};

    private static final String[] MANAGER_NAMES = {
            "陈静安", "林徐汇", "周西湖", "吴新街", "郑天河",
            "王南山", "冯福田", "蒋思明", "韩三里", "杨海淀",
            "朱和平", "秦市南", "许春熙", "何渝中", "吕南屏"
    };

    private static final String[] ENGINEER_NAMES = {
            "张工（华东制冷首席）", "李工（综合机电骨干）", "赵工（暖通与冷链）", "孙工（收银与弱电）",
            "钱工（后厨设备专员）", "刘工（区域机动工程师）", "黄工（华南片区支持）", "郭工（西南片区支持）"
    };

    private final ReviewPolicy policy;
    private final ReviewPolicyEngine engine;

    public SyntheticDataGenerator(ReviewPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
        this.engine = new ReviewPolicyEngine(policy);
    }

    public SyntheticDataset generate(long seed, Double noiseRateOverride, Instant referenceTimeOverride, String demoPassword) {
        if (demoPassword == null || demoPassword.isBlank()) {
            throw new IllegalArgumentException("演示密码不能为空，必须由环境变量传入");
        }
        Instant ref = referenceTimeOverride != null ? referenceTimeOverride : policy.referenceTime();
        double effectiveNoiseRate = noiseRateOverride != null ? noiseRateOverride : policy.noise().totalRate();
        Random rng = new Random(seed);

        List<StoreRow> stores = buildStores(ref);
        List<UserRow> users = new ArrayList<>();
        List<MemberRow> members = new ArrayList<>();
        List<MemberStoreRow> memberStores = new ArrayList<>();
        buildAccounts(ref, demoPassword, users, members, memberStores);

        List<CategoryRow> categories = buildCategories(ref);
        Map<Long, CategorySpec> categoryById = new HashMap<>();
        for (CategorySpec spec : CATEGORY_SPECS) {
            categoryById.put(spec.id(), spec);
        }

        List<MutableAsset> assets = buildInitialAssets(rng, ref, stores);
        long nextAssetId = assets.size() + 1L;

        // 规划 720 张工单槽位并按提交时间升序模拟
        List<TicketSlot> slots = buildTicketSlots(rng, ref);

        List<TicketRow> tickets = new ArrayList<>();
        List<ActiveAssetRow> activeAssets = new ArrayList<>();
        List<TicketEventRow> events = new ArrayList<>();
        List<PurchaseOrderRow> purchaseOrders = new ArrayList<>();
        List<PurchaseItemRow> purchaseItems = new ArrayList<>();
        List<MaterialReceiptRow> materialReceipts = new ArrayList<>();
        List<MaterialReceiptItemRow> materialReceiptItems = new ArrayList<>();
        List<CostConfirmationRow> costConfirmations = new ArrayList<>();
        List<AttachmentRow> attachments = new ArrayList<>();
        List<SlaMarkRow> slaMarks = new ArrayList<>();
        List<NotificationRow> notifications = new ArrayList<>();

        Map<Long, List<Instant>> assetCompletedHistory = new HashMap<>();
        Map<Long, Instant> assetBusyUntil = new HashMap<>();
        Set<Long> activeOccupiedAssets = new HashSet<>();

        long nextEventId = 1L;
        long nextPurchaseOrderId = 1L;
        long nextPurchaseItemId = 1L;
        long nextReceiptId = 1L;
        long nextSlaId = 1L;
        long nextNotificationId = 1L;

        // 噪声配额追踪器（仅针对可判定且经审核的非 REJECTED 工单，绝不对 UNDECIDED 加噪）
        double rpShare = policy.noise().totalRate() > 0
                ? policy.noise().repairPartSwapRate() / policy.noise().totalRate()
                : 0.6;
        double targetRpRate = effectiveNoiseRate * rpShare;
        double targetPrRate = effectiveNoiseRate * (1.0 - rpShare);
        int decidableReviewedSeen = 0;
        int swappedRpCount = 0;
        int swappedPrCount = 0;

        int repeatWindowDays = policy.thresholds().repeatHistoryDays();

        for (int i = 0; i < slots.size(); i++) {
            TicketSlot slot = slots.get(i);
            long ticketId = i + 1L;
            String ticketNo = "WX" + ticketId;

            StoreRow store = stores.get(slot.storeIndex());
            long reporterId = 3L + slot.storeIndex(); // 主归属门店经理（store01..store15 -> userId 3..17）
            MemberRow reporter = members.get((int) (reporterId - 1));
            long hqActorId = (i % 2 == 0) ? 1L : 2L;

            Instant submittedAt = slot.submittedAt();
            long plannedReviewMinutes = slot.targetStatus().terminal()
                    ? 20 + rng.nextInt(240)
                    : 15 + rng.nextInt(90);
            Instant plannedReviewAt = advanceTime(submittedAt, plannedReviewMinutes, ChronoUnit.MINUTES, ref);
            CategorySpec catSpec = categoryById.get(slot.categoryId());

            // 决定是否走 V011 自由填报类别（约 20%）
            boolean useStoreReportedCategory = (rng.nextDouble() < 0.20);
            long ticketCategoryId = useStoreReportedCategory ? 1L : catSpec.id();
            String reportedCategory = useStoreReportedCategory
                    ? catSpec.freeTextCategories().get(rng.nextInt(catSpec.freeTextCategories().size()))
                    : catSpec.name();

            MutableAsset chosenAsset = null;
            int completedInWindow = 0;
            Double assetAgeYears = null;

            if (slot.kind() != SlotKind.UNDECIDED) {
                boolean preferRepeat = slot.kind() == SlotKind.NORMAL_DECIDABLE
                        && rng.nextDouble() < policy.distribution().repeatFault180dRate();
                chosenAsset = pickAvailableAsset(
                        rng, assets, store.id(), catSpec.id(), submittedAt,
                        repeatWindowDays, preferRepeat, assetCompletedHistory, assetBusyUntil, activeOccupiedAssets
                );
                if (chosenAsset == null) {
                    // 回退至同门店任意其他空闲活跃设施，保证不发生时间线重叠
                    chosenAsset = pickAnyAvailableStoreAsset(
                            rng, assets, store.id(), submittedAt, assetBusyUntil, activeOccupiedAssets
                    );
                    if (chosenAsset != null) {
                        catSpec = categoryById.get(chosenAsset.categoryId);
                        ticketCategoryId = useStoreReportedCategory ? 1L : catSpec.id();
                        reportedCategory = useStoreReportedCategory
                                ? catSpec.freeTextCategories().get(rng.nextInt(catSpec.freeTextCategories().size()))
                                : catSpec.name();
                    }
                }
                if (chosenAsset != null) {
                    Instant evalAsOf = isReviewedByHq(slot) ? plannedReviewAt : submittedAt;
                    completedInWindow = countCompletedWithinDays(
                            assetCompletedHistory.get(chosenAsset.id), evalAsOf, repeatWindowDays
                    );
                    long ageDays = ChronoUnit.DAYS.between(chosenAsset.createdAt, evalAsOf);
                    assetAgeYears = Math.max(0.0, ageDays / 365.25);
                }
            }

            // 构造工单内容（标题、描述、设施快照）
            Snapshot snapshot;
            if (chosenAsset != null) {
                snapshot = new Snapshot(
                        store.name(), chosenAsset.name, chosenAsset.zone,
                        chosenAsset.assetCode, chosenAsset.brand, chosenAsset.model, chosenAsset.serialNumber
                );
            } else {
                snapshot = new Snapshot(store.name(), catSpec.name() + "设备", "门店区域", null, null, null, null);
            }

            FaultText faultText = generateFaultText(
                    rng, slot, catSpec, chosenAsset != null, completedInWindow, assetAgeYears
            );

            ReviewContext reviewContext = new ReviewContext(
                    reportedCategory,
                    snapshot.facilityName(),
                    snapshot.brand(),
                    snapshot.model(),
                    faultText.title(),
                    faultText.description(),
                    chosenAsset != null,
                    completedInWindow,
                    assetAgeYears
            );
            ReviewDecision ruleDecision = engine.evaluate(reviewContext);

            // 校验并确定最终审核决策（含噪声注入或 UNDECIDED 人工审核兜底）
            String actualPlan = ruleDecision.resolutionPlan();
            boolean actualProcurement = Boolean.TRUE.equals(ruleDecision.procurementRequired());
            String priority = ruleDecision.priority();
            boolean reviewedByHq = isReviewedByHq(slot);

            if (reviewedByHq && slot.targetStatus() != TicketStatus.REJECTED) {
                if (ruleDecision.decisionType() == DecisionType.UNDECIDED) {
                    // UNDECIDED 绝不加噪！历史已流转工单按清晰可复现的“人工审核兜底”写入合法决策
                    if (slot.requiresProcurementOnly()) {
                        actualPlan = "PART_REPAIR";
                        actualProcurement = true;
                    } else if (rng.nextDouble() < 0.55) {
                        actualPlan = "REPAIR";
                        actualProcurement = false;
                    } else {
                        actualPlan = "PART_REPAIR";
                        actualProcurement = true;
                    }
                } else {
                    decidableReviewedSeen++;
                    boolean canMutateToRepair = !slot.requiresProcurementOnly();
                    boolean canMutateToProcurement = !slot.requiresNoProcurementOnly();

                    double expectedRp = decidableReviewedSeen * targetRpRate;
                    double expectedPr = decidableReviewedSeen * targetPrRate;

                    if (effectiveNoiseRate > 0.0 && slot.targetStatus() != TicketStatus.CANCELLED) {
                        if (swappedRpCount + 0.5 < expectedRp
                                && (ruleDecision.decisionType() == DecisionType.REPAIR || ruleDecision.decisionType() == DecisionType.PART_REPAIR)) {
                            if (ruleDecision.decisionType() == DecisionType.REPAIR && canMutateToProcurement) {
                                actualPlan = "PART_REPAIR";
                                actualProcurement = true;
                                swappedRpCount++;
                            } else if (ruleDecision.decisionType() == DecisionType.PART_REPAIR && canMutateToRepair) {
                                actualPlan = "REPAIR";
                                actualProcurement = false;
                                swappedRpCount++;
                            }
                        } else if (swappedPrCount + 0.5 < expectedPr
                                && (ruleDecision.decisionType() == DecisionType.PART_REPAIR || ruleDecision.decisionType() == DecisionType.REPLACEMENT)) {
                            if (ruleDecision.decisionType() == DecisionType.PART_REPAIR && canMutateToProcurement) {
                                actualPlan = "REPLACEMENT";
                                actualProcurement = true;
                                swappedPrCount++;
                            } else if (ruleDecision.decisionType() == DecisionType.REPLACEMENT && canMutateToProcurement) {
                                actualPlan = "PART_REPAIR";
                                actualProcurement = true;
                                swappedPrCount++;
                            }
                        }
                    }

                    // 对于被固定安排为“需采购”或“无需采购”的极少数近 30 天演示活跃槽位，若规则结果不一致则微调（不出现在已审核噪声统计里或保持一致）
                    if (slot.requiresProcurementOnly() && !actualProcurement) {
                        actualPlan = "PART_REPAIR";
                        actualProcurement = true;
                    } else if (slot.requiresNoProcurementOnly() && actualProcurement) {
                        actualPlan = "REPAIR";
                        actualProcurement = false;
                    }
                }
            }

            // 模拟完整工单状态机时间线（ticket_version 从 1 连续递增，时间戳严格单调不减）
            int ticketVersion = 1;
            Instant cursor = submittedAt;
            TicketStatus currentStatus = TicketStatus.SUBMITTED;
            String savedPlan = null;
            boolean savedProcurement = false;
            Long assigneeId = null;
            Instant assignedAt = null;
            Instant acceptedAt = null;
            Instant firstStartedAt = null;
            Instant completedRepairAt = null;
            Instant submittedForAcceptanceAt = null;
            Instant completedAt = null;
            Long replacementAssetId = null;

            // 事件 1: submit
            String snapshotJson = writeJson(snapshot);
            EventPayload submitPayload = new EventPayload(1, snapshot, null, null, null, null, null);
            TicketEventRow submitEvt = new TicketEventRow(
                    nextEventId++, ticketId, ticketVersion, "submit", null, TicketStatus.SUBMITTED.name(),
                    reporterId, "STORE_MANAGER", "PARTICIPANTS", "门店提交报修", writeJson(submitPayload), cursor
            );
            events.add(submitEvt);
            notifications.add(new NotificationRow(
                    nextNotificationId++, hqActorId, submitEvt.id(), "submit",
                    ticketNo + " · 新报修待审核", ticketId, slot.targetStatus().terminal(),
                    slot.targetStatus().terminal() ? cursor.plus(15, ChronoUnit.MINUTES) : null, cursor
            ));

            // 分支 1：停留在 SUBMITTED
            if (slot.targetStatus() == TicketStatus.SUBMITTED) {
                if (slot.slaOverdueKind() != null && "REVIEW".equals(slot.slaOverdueKind())) {
                    Instant dueAt = submittedAt.plus(policy.slaHours().review(), ChronoUnit.HOURS);
                    Instant notifiedAt = clampToRef(dueAt.plus(10, ChronoUnit.MINUTES), ref);
                    slaMarks.add(new SlaMarkRow(nextSlaId++, ticketId, "REVIEW", submittedAt.toString(), dueAt, notifiedAt));
                }
            }
            // 分支 2：门店直接撤销 CANCELLED
            else if (slot.targetStatus() == TicketStatus.CANCELLED && !slot.hqCancelInProcurement()) {
                cursor = advanceTime(cursor, 20 + rng.nextInt(180), ChronoUnit.MINUTES, ref);
                ticketVersion++;
                currentStatus = TicketStatus.CANCELLED;
                events.add(new TicketEventRow(
                        nextEventId++, ticketId, ticketVersion, "cancel",
                        TicketStatus.SUBMITTED.name(), TicketStatus.CANCELLED.name(),
                        reporterId, "STORE_MANAGER", "PARTICIPANTS",
                        "门店确认现场已处理或计划变更，撤销报修", writeJson(EventPayload.empty()), cursor
                ));
            }
            // 分支 3：总部驳回 REJECTED
            else if (slot.targetStatus() == TicketStatus.REJECTED) {
                cursor = advanceTime(cursor, 15 + rng.nextInt(150), ChronoUnit.MINUTES, ref);
                ticketVersion++;
                currentStatus = TicketStatus.REJECTED;
                events.add(new TicketEventRow(
                        nextEventId++, ticketId, ticketVersion, "reject",
                        TicketStatus.SUBMITTED.name(), TicketStatus.REJECTED.name(),
                        hqActorId, "HQ_ADMIN", "PARTICIPANTS",
                        "总部审核核实为误报或重复无效报修，予以驳回", writeJson(EventPayload.empty()), cursor
                ));
            }
            // 分支 4：总部审核通过 approve
            else {
                cursor = plannedReviewAt;
                ticketVersion++;
                savedPlan = actualPlan;
                savedProcurement = actualProcurement;
                TicketStatus nextAfterApprove = savedProcurement
                        ? TicketStatus.WAITING_PROCUREMENT
                        : TicketStatus.READY_FOR_DISPATCH;
                events.add(new TicketEventRow(
                        nextEventId++, ticketId, ticketVersion, "approve",
                        TicketStatus.SUBMITTED.name(), nextAfterApprove.name(),
                        hqActorId, "HQ_ADMIN", "PARTICIPANTS",
                        "总部审核通过，处理方案：" + savedPlan, writeJson(EventPayload.empty()), cursor
                ));
                currentStatus = nextAfterApprove;

                // 若在 WAITING_PROCUREMENT 撤销
                if (slot.targetStatus() == TicketStatus.CANCELLED && slot.hqCancelInProcurement()) {
                    if (rng.nextBoolean()) {
                        // 先建草稿再撤销，测试草稿采购单同步 CANCELLED
                        cursor = advanceTime(cursor, 30 + rng.nextInt(90), ChronoUnit.MINUTES, ref);
                        long poId = nextPurchaseOrderId++;
                        ticketVersion++;
                        events.add(new TicketEventRow(
                                nextEventId++, ticketId, ticketVersion, "purchase-create",
                                currentStatus.name(), currentStatus.name(),
                                hqActorId, "HQ_ADMIN", "HQ_ONLY", "总部创建采购草稿", writeJson(EventPayload.empty()), cursor
                        ));
                        Instant cancelTime = advanceTime(cursor, 60 + rng.nextInt(180), ChronoUnit.MINUTES, ref);
                        purchaseOrders.add(new PurchaseOrderRow(
                                poId, ticketId, PurchaseStatus.CANCELLED, null, "", null, "CNY",
                                BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                                BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                                null, 1, cursor, cancelTime
                        ));
                        cursor = cancelTime;
                    } else {
                        cursor = advanceTime(cursor, 60 + rng.nextInt(240), ChronoUnit.MINUTES, ref);
                    }
                    ticketVersion++;
                    currentStatus = TicketStatus.CANCELLED;
                    events.add(new TicketEventRow(
                            nextEventId++, ticketId, ticketVersion, "cancel",
                            TicketStatus.WAITING_PROCUREMENT.name(), TicketStatus.CANCELLED.name(),
                            hqActorId, "HQ_ADMIN", "PARTICIPANTS",
                            "采购前与门店确认调整方案，总部撤销本次报修", writeJson(EventPayload.empty()), cursor
                    ));
                }
                // 停留在 WAITING_PROCUREMENT
                else if (slot.targetStatus() == TicketStatus.WAITING_PROCUREMENT) {
                    if (slot.createDraftPurchaseOrder()) {
                        cursor = advanceTime(cursor, 30 + rng.nextInt(90), ChronoUnit.MINUTES, ref);
                        long poId = nextPurchaseOrderId++;
                        ticketVersion++;
                        events.add(new TicketEventRow(
                                nextEventId++, ticketId, ticketVersion, "purchase-create",
                                currentStatus.name(), currentStatus.name(),
                                hqActorId, "HQ_ADMIN", "HQ_ONLY", "总部创建采购草稿", writeJson(EventPayload.empty()), cursor
                        ));
                        List<PurchaseItemRow> draftItems = buildPurchaseItems(
                                rng, poId, savedPlan, catSpec, hqActorId, cursor, nextPurchaseItemId, false
                        );
                        nextPurchaseItemId += draftItems.size();
                        purchaseItems.addAll(draftItems);
                        BigDecimal adjustment = randomAdjustment(rng);
                        BigDecimal confirmedTotal = computeTotal(draftItems, adjustment);
                        cursor = advanceTime(cursor, 20 + rng.nextInt(60), ChronoUnit.MINUTES, ref);
                        ticketVersion++;
                        events.add(new TicketEventRow(
                                nextEventId++, ticketId, ticketVersion, "purchase-draft",
                                currentStatus.name(), currentStatus.name(),
                                hqActorId, "HQ_ADMIN", "HQ_ONLY", "总部保存采购草稿", writeJson(EventPayload.empty()), cursor
                        ));
                        purchaseOrders.add(new PurchaseOrderRow(
                                poId, ticketId, PurchaseStatus.DRAFT,
                                "PO-" + ticketNo, SUPPLIERS.get(rng.nextInt(SUPPLIERS.size())),
                                cursor, "CNY", adjustment, confirmedTotal, null, 1, cursor, cursor
                        ));
                    }
                }
                // 正常继续推进至 READY_FOR_DISPATCH 及以后
                else {
                    long activePoId = -1L;
                    PurchaseOrderBuilder poBuilder = null;
                    List<MutablePurchaseItem> poItems = List.of();

                    // 如果需要采购，先完成 create -> draft -> place
                    if (savedProcurement) {
                        activePoId = nextPurchaseOrderId++;
                        cursor = advanceTime(cursor, 25 + rng.nextInt(90), ChronoUnit.MINUTES, ref);
                        Instant poCreatedAt = cursor;
                        ticketVersion++;
                        events.add(new TicketEventRow(
                                nextEventId++, ticketId, ticketVersion, "purchase-create",
                                currentStatus.name(), currentStatus.name(),
                                hqActorId, "HQ_ADMIN", "HQ_ONLY", "总部创建采购草稿", writeJson(EventPayload.empty()), cursor
                        ));

                        List<PurchaseItemRow> builtItems = buildPurchaseItems(
                                rng, activePoId, savedPlan, catSpec, hqActorId, cursor, nextPurchaseItemId,
                                slot.materialsMode() == MaterialsMode.PARTIAL_ONLY
                        );
                        nextPurchaseItemId += builtItems.size();
                        poItems = new ArrayList<>();
                        for (PurchaseItemRow item : builtItems) {
                            poItems.add(new MutablePurchaseItem(item));
                        }

                        BigDecimal adjustment = randomAdjustment(rng);
                        BigDecimal confirmedTotal = computeTotal(builtItems, adjustment);

                        cursor = advanceTime(cursor, 20 + rng.nextInt(60), ChronoUnit.MINUTES, ref);
                        ticketVersion++;
                        events.add(new TicketEventRow(
                                nextEventId++, ticketId, ticketVersion, "purchase-draft",
                                currentStatus.name(), currentStatus.name(),
                                hqActorId, "HQ_ADMIN", "HQ_ONLY", "总部保存采购草稿", writeJson(EventPayload.empty()), cursor
                        ));

                        cursor = advanceTime(cursor, 15 + rng.nextInt(90), ChronoUnit.MINUTES, ref);
                        Instant orderedAt = cursor;
                        ticketVersion++;
                        currentStatus = TicketStatus.READY_FOR_DISPATCH;
                        events.add(new TicketEventRow(
                                nextEventId++, ticketId, ticketVersion, "purchase-place",
                                TicketStatus.WAITING_PROCUREMENT.name(), TicketStatus.READY_FOR_DISPATCH.name(),
                                hqActorId, "HQ_ADMIN", "PARTICIPANTS",
                                "总部已记录采购下单，可安排工程师；材料收齐后才能开工", writeJson(EventPayload.empty()), cursor
                        ));

                        poBuilder = new PurchaseOrderBuilder(
                                activePoId, ticketId, PurchaseStatus.ORDERED,
                                "PO-" + ticketNo, SUPPLIERS.get(rng.nextInt(SUPPLIERS.size())),
                                orderedAt, "CNY", adjustment, confirmedTotal, null, 2, poCreatedAt, orderedAt
                        );
                    }

                    // 阶段：READY_FOR_DISPATCH -> ASSIGNED
                    if (slot.targetStatus() != TicketStatus.READY_FOR_DISPATCH) {
                        long firstEngineer = pickEngineer(rng, null);
                        if (slot.targetStatus() == TicketStatus.ASSIGNED && "ACCEPT".equals(slot.slaOverdueKind())) {
                            // 保证 ASSIGNED 超时：assignedAt <= ref - 14h
                            Instant minAssigned = ref.minus(16 + rng.nextInt(12), ChronoUnit.HOURS);
                            cursor = minAssigned.isAfter(cursor) ? minAssigned : cursor.plus(10, ChronoUnit.MINUTES);
                        } else if (slot.targetStatus() == TicketStatus.ASSIGNED) {
                            Instant recentAssigned = ref.minus(1 + rng.nextInt(3), ChronoUnit.HOURS);
                            cursor = recentAssigned.isAfter(cursor) ? recentAssigned : cursor.plus(10, ChronoUnit.MINUTES);
                        } else {
                            cursor = advanceTime(cursor, 20 + rng.nextInt(180), ChronoUnit.MINUTES, ref);
                        }

                        ticketVersion++;
                        currentStatus = TicketStatus.ASSIGNED;
                        assigneeId = firstEngineer;
                        assignedAt = cursor;
                        TicketEventRow assignEvt = new TicketEventRow(
                                nextEventId++, ticketId, ticketVersion, "assign",
                                TicketStatus.READY_FOR_DISPATCH.name(), TicketStatus.ASSIGNED.name(),
                                hqActorId, "HQ_ADMIN", "PARTICIPANTS",
                                "总部已安排工程师跟进维修", writeJson(EventPayload.empty()), cursor
                        );
                        events.add(assignEvt);
                        notifications.add(new NotificationRow(
                                nextNotificationId++, assigneeId, assignEvt.id(), "assign",
                                ticketNo + " · 已安排工程师", ticketId, slot.targetStatus().terminal(),
                                slot.targetStatus().terminal() ? cursor.plus(20, ChronoUnit.MINUTES) : null, cursor
                        ));

                        // 撤回重派（~4%，仅在进入后续阶段时发生）
                        if (slot.targetStatus() != TicketStatus.ASSIGNED
                                && rng.nextDouble() < policy.distribution().withdrawReassignRate()) {
                            cursor = advanceTime(cursor, 30 + rng.nextInt(120), ChronoUnit.MINUTES, ref);
                            ticketVersion++;
                            currentStatus = TicketStatus.READY_FOR_DISPATCH;
                            assigneeId = null;
                            assignedAt = null;
                            events.add(new TicketEventRow(
                                    nextEventId++, ticketId, ticketVersion, "withdraw-assignment",
                                    TicketStatus.ASSIGNED.name(), TicketStatus.READY_FOR_DISPATCH.name(),
                                    hqActorId, "HQ_ADMIN", "PARTICIPANTS",
                                    "工程师档期冲突，撤回派单重新调度", writeJson(EventPayload.empty()), cursor
                            ));

                            cursor = advanceTime(cursor, 20 + rng.nextInt(90), ChronoUnit.MINUTES, ref);
                            long secondEngineer = pickEngineer(rng, firstEngineer);
                            ticketVersion++;
                            currentStatus = TicketStatus.ASSIGNED;
                            assigneeId = secondEngineer;
                            assignedAt = cursor;
                            events.add(new TicketEventRow(
                                    nextEventId++, ticketId, ticketVersion, "assign",
                                    TicketStatus.READY_FOR_DISPATCH.name(), TicketStatus.ASSIGNED.name(),
                                    hqActorId, "HQ_ADMIN", "PARTICIPANTS",
                                    "重新安排可用工程师接单", writeJson(EventPayload.empty()), cursor
                            ));
                        }

                        if (slot.targetStatus() == TicketStatus.ASSIGNED) {
                            if ("ACCEPT".equals(slot.slaOverdueKind())) {
                                Instant dueAt = assignedAt.plus(policy.slaHours().accept(), ChronoUnit.HOURS);
                                Instant notifiedAt = clampToRef(dueAt.plus(10, ChronoUnit.MINUTES), ref);
                                slaMarks.add(new SlaMarkRow(nextSlaId++, ticketId, "ACCEPT", assignedAt.toString(), dueAt, notifiedAt));
                            }
                        } else {
                            // 阶段：ASSIGNED -> ACCEPTED
                            cursor = advanceTime(cursor, 15 + rng.nextInt(180), ChronoUnit.MINUTES, ref);
                            ticketVersion++;
                            currentStatus = TicketStatus.ACCEPTED;
                            acceptedAt = cursor;
                            events.add(new TicketEventRow(
                                    nextEventId++, ticketId, ticketVersion, "accept",
                                    TicketStatus.ASSIGNED.name(), TicketStatus.ACCEPTED.name(),
                                    assigneeId, "ENGINEER", "PARTICIPANTS",
                                    "工程师已接单", writeJson(EventPayload.empty()), cursor
                            ));

                            // 如果需要采购，在 ACCEPTED 阶段登记收货（停留在 ACCEPTED 且要求未收齐的除外）
                            if (savedProcurement && poBuilder != null) {
                                if (slot.targetStatus() == TicketStatus.ACCEPTED && slot.materialsMode() == MaterialsMode.ORDERED_ONLY) {
                                    // 保持 ORDERED 未到货
                                } else if (slot.targetStatus() == TicketStatus.ACCEPTED && slot.materialsMode() == MaterialsMode.PARTIAL_ONLY) {
                                    // 只登记部分到货
                                    cursor = advanceTime(cursor, 6 + rng.nextInt(24), ChronoUnit.HOURS, ref);
                                    ReceiptOutcome outcome = recordPartialReceipt(
                                            seed, ticketNo, 1, poBuilder, poItems, reporterId, cursor,
                                            ticketId, currentStatus, ticketVersion, nextEventId, nextReceiptId,
                                            events, materialReceipts, materialReceiptItems
                                    );
                                    ticketVersion = outcome.ticketVersion();
                                    nextEventId = outcome.nextEventId();
                                    nextReceiptId = outcome.nextReceiptId();
                                } else {
                                    // 完整收齐（按 ~25% 概率分批到货）
                                    boolean canSplit = totalQuantity(poItems) >= 2;
                                    boolean doPartial = canSplit && rng.nextDouble() < policy.distribution().partialReceiptRate();
                                    if (doPartial) {
                                        cursor = advanceTime(cursor, 8 + rng.nextInt(24), ChronoUnit.HOURS, ref);
                                        ReceiptOutcome first = recordPartialReceipt(
                                                seed, ticketNo, 1, poBuilder, poItems, reporterId, cursor,
                                                ticketId, currentStatus, ticketVersion, nextEventId, nextReceiptId,
                                                events, materialReceipts, materialReceiptItems
                                        );
                                        ticketVersion = first.ticketVersion();
                                        nextEventId = first.nextEventId();
                                        nextReceiptId = first.nextReceiptId();
                                    }
                                    cursor = advanceTime(cursor, 6 + rng.nextInt(30), ChronoUnit.HOURS, ref);
                                    ReceiptOutcome complete = recordRemainingReceipt(
                                            seed, ticketNo, doPartial ? 2 : 1, poBuilder, poItems, reporterId, cursor,
                                            ticketId, currentStatus, ticketVersion, nextEventId, nextReceiptId,
                                            events, materialReceipts, materialReceiptItems
                                    );
                                    ticketVersion = complete.ticketVersion();
                                    nextEventId = complete.nextEventId();
                                    nextReceiptId = complete.nextReceiptId();
                                }
                            }

                            if (slot.targetStatus() != TicketStatus.ACCEPTED) {
                                // 阶段：ACCEPTED -> IN_PROGRESS
                                if (slot.targetStatus() == TicketStatus.IN_PROGRESS && "REPAIR".equals(slot.slaOverdueKind())) {
                                    Instant overdueStart = ref.minus(84 + rng.nextInt(36), ChronoUnit.HOURS);
                                    if (overdueStart.isAfter(cursor)) {
                                        cursor = overdueStart;
                                    } else {
                                        cursor = cursor.plus(10, ChronoUnit.MINUTES);
                                    }
                                } else if (slot.targetStatus() == TicketStatus.IN_PROGRESS) {
                                    Instant recentStart = ref.minus(6 + rng.nextInt(18), ChronoUnit.HOURS);
                                    cursor = recentStart.isAfter(cursor) ? recentStart : cursor.plus(15, ChronoUnit.MINUTES);
                                } else {
                                    cursor = advanceTime(cursor, 30 + rng.nextInt(240), ChronoUnit.MINUTES, ref);
                                }

                                ticketVersion++;
                                currentStatus = TicketStatus.IN_PROGRESS;
                                firstStartedAt = cursor;
                                events.add(new TicketEventRow(
                                        nextEventId++, ticketId, ticketVersion, "start",
                                        TicketStatus.ACCEPTED.name(), TicketStatus.IN_PROGRESS.name(),
                                        assigneeId, "ENGINEER", "PARTICIPANTS",
                                        "工程师已到店开始检修", writeJson(EventPayload.empty()), cursor
                                ));

                                // 改派（~8%，在 IN_PROGRESS 阶段发生，随后新工程师接单开工）
                                if (slot.targetStatus() != TicketStatus.IN_PROGRESS
                                        && rng.nextDouble() < policy.distribution().reassignRate()) {
                                    cursor = advanceTime(cursor, 30 + rng.nextInt(180), ChronoUnit.MINUTES, ref);
                                    long reassignedEngineer = pickEngineer(rng, assigneeId);
                                    ticketVersion++;
                                    currentStatus = TicketStatus.ASSIGNED;
                                    assigneeId = reassignedEngineer;
                                    assignedAt = cursor;
                                    events.add(new TicketEventRow(
                                            nextEventId++, ticketId, ticketVersion, "reassign",
                                            TicketStatus.IN_PROGRESS.name(), TicketStatus.ASSIGNED.name(),
                                            hqActorId, "HQ_ADMIN", "PARTICIPANTS",
                                            "现场故障较复杂，改派专长工程师接手处理", writeJson(EventPayload.empty()), cursor
                                    ));

                                    cursor = advanceTime(cursor, 20 + rng.nextInt(90), ChronoUnit.MINUTES, ref);
                                    ticketVersion++;
                                    currentStatus = TicketStatus.ACCEPTED;
                                    events.add(new TicketEventRow(
                                            nextEventId++, ticketId, ticketVersion, "accept",
                                            TicketStatus.ASSIGNED.name(), TicketStatus.ACCEPTED.name(),
                                            assigneeId, "ENGINEER", "PARTICIPANTS",
                                            "新工程师已接单", writeJson(EventPayload.empty()), cursor
                                    ));

                                    cursor = advanceTime(cursor, 25 + rng.nextInt(120), ChronoUnit.MINUTES, ref);
                                    ticketVersion++;
                                    currentStatus = TicketStatus.IN_PROGRESS;
                                    events.add(new TicketEventRow(
                                            nextEventId++, ticketId, ticketVersion, "start",
                                            TicketStatus.ACCEPTED.name(), TicketStatus.IN_PROGRESS.name(),
                                            assigneeId, "ENGINEER", "PARTICIPANTS",
                                            "新工程师到店继续施工", writeJson(EventPayload.empty()), cursor
                                    ));
                                }

                                if (slot.targetStatus() == TicketStatus.IN_PROGRESS) {
                                    if ("REPAIR".equals(slot.slaOverdueKind())) {
                                        Instant dueAt = firstStartedAt.plus(policy.slaHours().repair(), ChronoUnit.HOURS);
                                        Instant notifiedAt = clampToRef(dueAt.plus(10, ChronoUnit.MINUTES), ref);
                                        slaMarks.add(new SlaMarkRow(
                                                nextSlaId++, ticketId, "REPAIR",
                                                firstStartedAt.toString() + ":" + assigneeId, dueAt, notifiedAt
                                        ));
                                    }
                                } else {
                                    // 阶段：IN_PROGRESS -> WAITING_ACCEPTANCE (submit-result + 最小合法 JPG)
                                    int resultAttempt = 1;
                                    if (slot.targetStatus() == TicketStatus.WAITING_ACCEPTANCE && "ACCEPTANCE".equals(slot.slaOverdueKind())) {
                                        Instant overdueSubmit = ref.minus(30 + rng.nextInt(24), ChronoUnit.HOURS);
                                        cursor = overdueSubmit.isAfter(cursor) ? overdueSubmit : cursor.plus(30, ChronoUnit.MINUTES);
                                    } else if (slot.targetStatus() == TicketStatus.WAITING_ACCEPTANCE) {
                                        Instant recentSubmit = ref.minus(2 + rng.nextInt(6), ChronoUnit.HOURS);
                                        cursor = recentSubmit.isAfter(cursor) ? recentSubmit : cursor.plus(30, ChronoUnit.MINUTES);
                                    } else {
                                        cursor = advanceTime(cursor, 45 + rng.nextInt(300), ChronoUnit.MINUTES, ref);
                                    }

                                    String replacementSn = "REPLACEMENT".equals(savedPlan)
                                            ? "SN-NEW-" + ticketNo + "-" + String.format("%04d", rng.nextInt(10000))
                                            : null;
                                    BigDecimal laborSuggested = randomMoney(rng, 120, 560);
                                    BigDecimal otherSuggested = rng.nextDouble() < 0.35 ? randomMoney(rng, 20, 120) : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

                                    ticketVersion++;
                                    currentStatus = TicketStatus.WAITING_ACCEPTANCE;
                                    completedRepairAt = cursor;
                                    submittedForAcceptanceAt = cursor;
                                    EventPayload resultPayload = new EventPayload(
                                            1, null, null,
                                            "已完成" + catSpec.name() + "检修与运行复测，核心指标恢复正常。",
                                            replacementSn, laborSuggested.toPlainString(), otherSuggested.toPlainString()
                                    );
                                    TicketEventRow resultEvt = new TicketEventRow(
                                            nextEventId++, ticketId, ticketVersion, "submit-result",
                                            TicketStatus.IN_PROGRESS.name(), TicketStatus.WAITING_ACCEPTANCE.name(),
                                            assigneeId, "ENGINEER", "PARTICIPANTS",
                                            "工程师提交维修结果", writeJson(resultPayload), cursor
                                    );
                                    events.add(resultEvt);
                                    attachments.add(buildResultAttachment(seed, ticketNo, resultAttempt, assigneeId, store.id(), ticketId, resultEvt.id(), cursor));

                                    // 验收退回（~10%，仅在最终 COMPLETED 工单上触发退回再提交）
                                    if (slot.targetStatus() == TicketStatus.COMPLETED
                                            && rng.nextDouble() < policy.distribution().acceptanceReturnRate()) {
                                        cursor = advanceTime(cursor, 30 + rng.nextInt(240), ChronoUnit.MINUTES, ref);
                                        ticketVersion++;
                                        currentStatus = TicketStatus.IN_PROGRESS;
                                        events.add(new TicketEventRow(
                                                nextEventId++, ticketId, ticketVersion, "return",
                                                TicketStatus.WAITING_ACCEPTANCE.name(), TicketStatus.IN_PROGRESS.name(),
                                                reporterId, "STORE_MANAGER", "PARTICIPANTS",
                                                "试运行两小时后仍有轻微异响，退回请复检紧固", writeJson(EventPayload.empty()), cursor
                                        ));

                                        cursor = advanceTime(cursor, 40 + rng.nextInt(180), ChronoUnit.MINUTES, ref);
                                        resultAttempt++;
                                        ticketVersion++;
                                        currentStatus = TicketStatus.WAITING_ACCEPTANCE;
                                        completedRepairAt = cursor;
                                        submittedForAcceptanceAt = cursor;
                                        EventPayload secondPayload = new EventPayload(
                                                1, null, null,
                                                "复检并加固固定支架，连续试运行稳定无异常。",
                                                replacementSn, laborSuggested.toPlainString(), otherSuggested.toPlainString()
                                        );
                                        TicketEventRow secondResultEvt = new TicketEventRow(
                                                nextEventId++, ticketId, ticketVersion, "submit-result",
                                                TicketStatus.IN_PROGRESS.name(), TicketStatus.WAITING_ACCEPTANCE.name(),
                                                assigneeId, "ENGINEER", "PARTICIPANTS",
                                                "工程师提交维修结果", writeJson(secondPayload), cursor
                                        );
                                        events.add(secondResultEvt);
                                        attachments.add(buildResultAttachment(seed, ticketNo, resultAttempt, assigneeId, store.id(), ticketId, secondResultEvt.id(), cursor));
                                    }

                                    if (slot.targetStatus() == TicketStatus.WAITING_ACCEPTANCE) {
                                        if ("ACCEPTANCE".equals(slot.slaOverdueKind())) {
                                            Instant dueAt = submittedForAcceptanceAt.plus(policy.slaHours().acceptance(), ChronoUnit.HOURS);
                                            Instant notifiedAt = clampToRef(dueAt.plus(10, ChronoUnit.MINUTES), ref);
                                            slaMarks.add(new SlaMarkRow(
                                                    nextSlaId++, ticketId, "ACCEPTANCE",
                                                    submittedForAcceptanceAt.toString(), dueAt, notifiedAt
                                            ));
                                        }
                                    } else {
                                        // 阶段：WAITING_ACCEPTANCE -> COMPLETED
                                        cursor = advanceTime(cursor, 30 + rng.nextInt(360), ChronoUnit.MINUTES, ref);
                                        boolean hqProxyConfirm = rng.nextDouble() < 0.08;
                                        long confirmActor = hqProxyConfirm ? hqActorId : reporterId;
                                        String confirmRole = hqProxyConfirm ? "HQ_ADMIN" : "STORE_MANAGER";
                                        String confirmNote = hqProxyConfirm ? "门店盘点忙碌，总部电话核实无误后代验收" : "门店现场验收正常";

                                        // 若为 REPLACEMENT，生成新设施并退役旧设施
                                        if ("REPLACEMENT".equals(savedPlan) && !poItems.isEmpty()) {
                                            MutablePurchaseItem replacementItem = poItems.stream()
                                                    .filter(it -> "REPLACEMENT".equals(it.purpose))
                                                    .findFirst()
                                                    .orElseThrow();
                                            long newAssetId = nextAssetId++;
                                            String newAssetCode = ticketNo + "-R-" + String.format("%06x", newAssetId * 7919L & 0xFFFFFFL);
                                            MutableAsset replacementAsset = new MutableAsset(
                                                    newAssetId, store.id(), catSpec.id(), newAssetCode,
                                                    replacementItem.name, snapshot.zone(), replacementItem.brand, replacementItem.model,
                                                    replacementSn, "ACTIVE", "NORMAL", replacementItem.id, null, cursor, cursor
                                            );
                                            assets.add(replacementAsset);
                                            replacementAssetId = newAssetId;
                                            if (chosenAsset != null) {
                                                chosenAsset.lifecycle = "RETIRED";
                                                chosenAsset.healthStatus = "FAULTY";
                                                chosenAsset.replacedByAssetId = newAssetId;
                                                chosenAsset.updatedAt = cursor;
                                            }
                                        }

                                        ticketVersion++;
                                        currentStatus = TicketStatus.COMPLETED;
                                        completedAt = cursor;
                                        events.add(new TicketEventRow(
                                                nextEventId++, ticketId, ticketVersion, "confirm",
                                                TicketStatus.WAITING_ACCEPTANCE.name(), TicketStatus.COMPLETED.name(),
                                                confirmActor, confirmRole, "PARTICIPANTS",
                                                confirmNote, writeJson(EventPayload.empty()), cursor
                                        ));

                                        // 已完成工单 ~85% 已确认费用、~15% 待确认费用
                                        if (rng.nextDouble() < policy.distribution().costConfirmedRate()) {
                                            cursor = advanceTime(cursor, 20 + rng.nextInt(480), ChronoUnit.MINUTES, ref);
                                            costConfirmations.add(new CostConfirmationRow(
                                                    ticketId, laborSuggested, otherSuggested,
                                                    "总部财务核对采购单与现场人工费用无误", hqActorId, cursor
                                            ));
                                            ticketVersion++;
                                            events.add(new TicketEventRow(
                                                    nextEventId++, ticketId, ticketVersion, "costs-confirmed",
                                                    TicketStatus.COMPLETED.name(), TicketStatus.COMPLETED.name(),
                                                    hqActorId, "HQ_ADMIN", "HQ_ONLY",
                                                    "总部已确认维修费用", writeJson(EventPayload.empty()), cursor
                                            ));
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 落盘采购单与明细
                    if (poBuilder != null) {
                        purchaseOrders.add(poBuilder.build());
                        for (MutablePurchaseItem item : poItems) {
                            purchaseItems.add(item.toRow());
                        }
                    }
                }
            }

            // 更新设施状态与活动设施占用
            if (chosenAsset != null) {
                if (currentStatus.terminal()) {
                    assetBusyUntil.put(chosenAsset.id, cursor);
                    if (currentStatus == TicketStatus.COMPLETED) {
                        assetCompletedHistory.computeIfAbsent(chosenAsset.id, k -> new ArrayList<>()).add(completedAt);
                        if (!"REPLACEMENT".equals(savedPlan)) {
                            chosenAsset.healthStatus = "NORMAL";
                            chosenAsset.updatedAt = completedAt;
                        }
                    } else if (!"RETIRED".equals(chosenAsset.lifecycle)) {
                        chosenAsset.healthStatus = "NORMAL";
                        chosenAsset.updatedAt = cursor;
                    }
                } else {
                    activeOccupiedAssets.add(chosenAsset.id);
                    activeAssets.add(new ActiveAssetRow(chosenAsset.id, ticketId));
                    chosenAsset.healthStatus = (currentStatus == TicketStatus.IN_PROGRESS || currentStatus == TicketStatus.WAITING_ACCEPTANCE)
                            ? "REPAIRING" : "FAULTY";
                    chosenAsset.updatedAt = cursor;
                }
            }

            tickets.add(new TicketRow(
                    ticketId, ticketNo, store.id(), reporterId,
                    chosenAsset == null ? null : chosenAsset.id,
                    replacementAssetId,
                    ticketCategoryId, reportedCategory,
                    faultText.title(), faultText.description(), snapshotJson,
                    reporter.displayName(), reporter.contactPhone(),
                    priority, currentStatus, savedPlan, savedProcurement,
                    assigneeId, assignedAt, acceptedAt, firstStartedAt,
                    completedRepairAt, submittedForAcceptanceAt, completedAt,
                    submittedAt, ticketVersion
            ));
        }

        List<AssetRow> assetRows = assets.stream().map(MutableAsset::toRow).toList();
        return new SyntheticDataset(
                seed, policy.version(), effectiveNoiseRate, ref,
                stores, users, members, memberStores, categories, assetRows,
                tickets, activeAssets, events, purchaseOrders, purchaseItems,
                materialReceipts, materialReceiptItems, costConfirmations,
                attachments, slaMarks, notifications
        );
    }

    private List<StoreRow> buildStores(Instant ref) {
        Instant created = ref.minus(2500, ChronoUnit.DAYS);
        List<StoreRow> list = new ArrayList<>();
        int count = policy.distribution().storeCount();
        for (int i = 0; i < count; i++) {
            StoreTemplate tpl = STORE_TEMPLATES.get(i % STORE_TEMPLATES.size());
            String code = String.format("ST-%02d", i + 1);
            String region = REGIONS.get(i % REGIONS.size());
            String name = i < STORE_TEMPLATES.size() ? tpl.name() : (region + "-分店" + (i + 1));
            String address = i < STORE_TEMPLATES.size() ? tpl.address() : (region + "核心商圈" + (i + 1) + "号");
            String finalRegion = i < STORE_TEMPLATES.size() ? tpl.region() : region;
            list.add(new StoreRow(i + 1L, code, name, finalRegion, address, "ACTIVE", created));
        }
        return list;
    }

    private void buildAccounts(Instant ref, String demoPassword, List<UserRow> users,
                               List<MemberRow> members, List<MemberStoreRow> memberStores) {
        Instant created = ref.minus(2400, ChronoUnit.DAYS);
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(10);
        // 所有演示账号使用同一密码独立加盐哈希；若需极速生成（25 次强度 10 约 1.5s），完全可接受
        long userId = 1L;

        // 2 名总部管理员
        for (int i = 1; i <= policy.distribution().hqAdminCount(); i++) {
            String email = (i == 1) ? "hq@repair-seed.example" : ("hq" + i + "@repair-seed.example");
            String name = (i == 1) ? "林致远（总部主理）" : ("周明轩（总部审核" + i + "）");
            String phone = String.format("1380000%04d", i);
            users.add(new UserRow(userId, phone, email, name, encoder.encode(demoPassword), created));
            members.add(new MemberRow(userId, "HQ_ADMIN", "ACTIVE", name, phone, created));
            userId++;
        }

        // 15 名门店经理（store01..store12 单店，store13..store15 多店）
        int storeCount = policy.distribution().storeCount();
        int managerCount = policy.distribution().storeManagerCount();
        for (int i = 1; i <= managerCount; i++) {
            String email = String.format("store%02d@repair-seed.example", i);
            String name = i <= MANAGER_NAMES.length ? MANAGER_NAMES[i - 1] : ("门店经理" + i);
            String phone = String.format("1380100%04d", i);
            users.add(new UserRow(userId, phone, email, name, encoder.encode(demoPassword), created));
            members.add(new MemberRow(userId, "STORE_MANAGER", "ACTIVE", name, phone, created));
            long primaryStoreId = ((i - 1) % storeCount) + 1L;
            memberStores.add(new MemberStoreRow(userId, primaryStoreId));
            // 最后 3 名经理管理 2 家门店，覆盖多店管理，同时确保 store01 严格单店
            if (i >= managerCount - 2 && storeCount >= 3) {
                long extraStoreId = (primaryStoreId % storeCount) + 1L;
                if (extraStoreId == 1L) {
                    extraStoreId = storeCount - 1L;
                }
                if (extraStoreId != primaryStoreId) {
                    memberStores.add(new MemberStoreRow(userId, extraStoreId));
                }
            }
            userId++;
        }

        // 8 名工程师
        for (int i = 1; i <= policy.distribution().engineerCount(); i++) {
            String email = String.format("eng%02d@repair-seed.example", i);
            String name = i <= ENGINEER_NAMES.length ? ENGINEER_NAMES[i - 1] : ("维修工程师" + i);
            String phone = String.format("1380200%04d", i);
            users.add(new UserRow(userId, phone, email, name, encoder.encode(demoPassword), created));
            members.add(new MemberRow(userId, "ENGINEER", "ACTIVE", name, phone, created));
            userId++;
        }
    }

    private List<CategoryRow> buildCategories(Instant ref) {
        Instant created = ref.minus(2400, ChronoUnit.DAYS);
        List<CategoryRow> list = new ArrayList<>();
        // id=1 对应 V011 迁移预置的 STORE_REPORTED_INTERNAL
        list.add(new CategoryRow(1L, "STORE_REPORTED_INTERNAL", "门店填报", "ACTIVE", created));
        for (CategorySpec spec : CATEGORY_SPECS) {
            list.add(new CategoryRow(spec.id(), spec.code(), spec.name(), "ACTIVE", created));
        }
        return list;
    }

    private List<MutableAsset> buildInitialAssets(Random rng, Instant ref, List<StoreRow> stores) {
        List<MutableAsset> list = new ArrayList<>();
        int min = policy.distribution().assetsPerStoreMin();
        int max = policy.distribution().assetsPerStoreMax();
        long assetId = 1L;
        for (StoreRow store : stores) {
            // 每店 20-50 台，围绕均值 ~30 台波动
            int span = Math.max(1, max - min + 1);
            int raw = min + (int) Math.round((rng.nextDouble() * 0.5 + rng.nextDouble() * 0.5) * (span - 1));
            int count = Math.max(min, Math.min(max, raw - 4));
            if (count < min) count = min;

            for (int j = 0; j < count; j++) {
                CategorySpec spec = j < CATEGORY_SPECS.size()
                        ? CATEGORY_SPECS.get(j)
                        : pickCategoryWeighted(rng, false);
                String assetCode = String.format("%s-%s-%03d", store.code(), spec.code().substring(0, 3), j + 1);
                String name = spec.assetNames().get(rng.nextInt(spec.assetNames().size()));
                String zone = spec.zones().get(rng.nextInt(spec.zones().size()));
                String brand = spec.brands().get(rng.nextInt(spec.brands().size()));
                String model = spec.models().get(rng.nextInt(spec.models().size()));
                String sn = String.format("SN-%s-%05d", store.code(), assetId);

                // 35% 设施建档 >= 4.3 年（触发建档年限规则），65% 在 1.2–3.6 年间
                long ageDays = (rng.nextDouble() < 0.35)
                        ? 1570L + rng.nextInt(600)
                        : 440L + rng.nextInt(860);
                Instant createdAt = ref.minus(ageDays, ChronoUnit.DAYS);
                list.add(new MutableAsset(
                        assetId++, store.id(), spec.id(), assetCode, name, zone, brand, model,
                        sn, "ACTIVE", "NORMAL", null, null, createdAt, createdAt
                ));
            }
        }
        return list;
    }

    private List<TicketSlot> buildTicketSlots(Random rng, Instant ref) {
        int total = policy.distribution().totalTickets();
        int recent90Target = policy.distribution().recent90DaysTargetTickets();
        int activeCount = Math.max(policy.distribution().recent30DaysTargetActiveTickets(),
                Math.max(policy.distribution().recent30DaysMinActiveTickets(),
                        7 * policy.distribution().minPerNonTerminalStatus()));
        int terminalCount = total - activeCount;

        int rejectedTarget = (int) Math.round(terminalCount * policy.distribution().rejectedRatio());
        int cancelledTarget = (int) Math.round(terminalCount * policy.distribution().cancelledRatio());
        int completedTarget = terminalCount - rejectedTarget - cancelledTarget;

        int undecidedTotalTarget = (int) Math.round(total * policy.distribution().undecidedRatio());
        int undecidedInSubmitted = 2;
        int undecidedInCompleted = Math.max(10, undecidedTotalTarget - undecidedInSubmitted);

        List<TicketSlot> slots = new ArrayList<>(total);

        // 1) 构建 28 张近 30 天活跃工单（7 个非终态各 4 张，覆盖 4 类 SLA 超时且各 >= 1）
        TicketStatus[] nonTerminals = {
                TicketStatus.SUBMITTED,
                TicketStatus.WAITING_PROCUREMENT,
                TicketStatus.READY_FOR_DISPATCH,
                TicketStatus.ASSIGNED,
                TicketStatus.ACCEPTED,
                TicketStatus.IN_PROGRESS,
                TicketStatus.WAITING_ACCEPTANCE
        };
        int perStatus = activeCount / nonTerminals.length;
        int extraActive = activeCount % nonTerminals.length;
        int storeCursor = 0;

        for (int sIdx = 0; sIdx < nonTerminals.length; sIdx++) {
            TicketStatus st = nonTerminals[sIdx];
            int countForStatus = perStatus + (sIdx < extraActive ? 1 : 0);
            for (int k = 0; k < countForStatus; k++) {
                int storeIndex = (storeCursor++) % policy.distribution().storeCount();
                Instant submittedAt;
                SlotKind kind = SlotKind.NORMAL_DECIDABLE;
                String slaKind = null;
                boolean reqProcOnly = false;
                boolean reqNoProcOnly = false;
                boolean createDraftPo = false;
                MaterialsMode matMode = MaterialsMode.FULL;

                switch (st) {
                    case SUBMITTED -> {
                        if (k == 0) {
                            submittedAt = ref.minus(12, ChronoUnit.HOURS);
                            slaKind = "REVIEW";
                        } else if (k == 1) {
                            submittedAt = ref.minus(1, ChronoUnit.HOURS);
                        } else if (k == 2) {
                            submittedAt = ref.minus(14, ChronoUnit.HOURS);
                            kind = SlotKind.UNDECIDED;
                            slaKind = "REVIEW";
                        } else {
                            submittedAt = ref.minus(90, ChronoUnit.MINUTES);
                            kind = SlotKind.UNDECIDED;
                        }
                    }
                    case WAITING_PROCUREMENT -> {
                        submittedAt = ref.minus(2 + k * 2L, ChronoUnit.DAYS);
                        reqProcOnly = true;
                        createDraftPo = (k % 2 == 0);
                    }
                    case READY_FOR_DISPATCH -> {
                        submittedAt = ref.minus(3 + k * 2L, ChronoUnit.DAYS);
                        if (k % 2 == 0) reqNoProcOnly = true;
                        else reqProcOnly = true;
                    }
                    case ASSIGNED -> {
                        submittedAt = ref.minus(4 + k * 2L, ChronoUnit.DAYS);
                        if (k < 2) slaKind = "ACCEPT";
                        if (k % 2 == 1) reqProcOnly = true;
                    }
                    case ACCEPTED -> {
                        submittedAt = ref.minus(5 + k * 2L, ChronoUnit.DAYS);
                        if (k == 0) {
                            reqProcOnly = true;
                            matMode = MaterialsMode.ORDERED_ONLY;
                        } else if (k == 1) {
                            reqProcOnly = true;
                            matMode = MaterialsMode.PARTIAL_ONLY;
                        } else if (k == 2) {
                            reqProcOnly = true;
                            matMode = MaterialsMode.FULL;
                        } else {
                            reqNoProcOnly = true;
                        }
                    }
                    case IN_PROGRESS -> {
                        if (k < 2) {
                            submittedAt = ref.minus(8 + k * 3L, ChronoUnit.DAYS);
                            slaKind = "REPAIR";
                        } else {
                            submittedAt = ref.minus(4 + k, ChronoUnit.DAYS);
                        }
                    }
                    case WAITING_ACCEPTANCE -> {
                        if (k < 2) {
                            submittedAt = ref.minus(9 + k * 2L, ChronoUnit.DAYS);
                            slaKind = "ACCEPTANCE";
                        } else {
                            submittedAt = ref.minus(5 + k, ChronoUnit.DAYS);
                        }
                    }
                    default -> throw new IllegalStateException("Unexpected non-terminal: " + st);
                }

                long catId = pickCategoryWeighted(rng, isSummer(submittedAt)).id();
                slots.add(new TicketSlot(
                        submittedAt, storeIndex, catId, st, kind, slaKind,
                        reqProcOnly, reqNoProcOnly, false, createDraftPo, matMode
                ));
            }
        }

        // 2) 构建其余 692 张终态工单（其中近 90 天占 recent90Target - activeCount = 172 张，91–365 天占 520 张）
        int recent90Terminal = recent90Target - activeCount;
        int olderTerminal = terminalCount - recent90Terminal;

        List<TicketStatus> terminalStatuses = new ArrayList<>(terminalCount);
        for (int i = 0; i < rejectedTarget; i++) terminalStatuses.add(TicketStatus.REJECTED);
        for (int i = 0; i < cancelledTarget; i++) terminalStatuses.add(TicketStatus.CANCELLED);
        for (int i = 0; i < completedTarget; i++) terminalStatuses.add(TicketStatus.COMPLETED);
        Collections.shuffle(terminalStatuses, rng);

        // 挑选哪些 COMPLETED 工单为 UNDECIDED（信息不足但历史上人工审核兜底走完流程）
        List<Integer> completedIndices = new ArrayList<>();
        for (int i = 0; i < terminalStatuses.size(); i++) {
            if (terminalStatuses.get(i) == TicketStatus.COMPLETED) {
                completedIndices.add(i);
            }
        }
        Collections.shuffle(completedIndices, rng);
        Set<Integer> undecidedTerminalIdx = new HashSet<>(
                completedIndices.subList(0, Math.min(undecidedInCompleted, completedIndices.size()))
        );

        // 生成近 90 天终态时间戳 [ref - 89天, ref - 4天]（留出 4 天余量让事件在 ref 之前走完）
        List<Instant> terminalTimestamps = new ArrayList<>(terminalCount);
        for (int i = 0; i < recent90Terminal; i++) {
            long minSeconds = Duration.ofDays(4).getSeconds();
            long maxSeconds = Duration.ofDays(89).getSeconds();
            long offset = minSeconds + (long) (rng.nextDouble() * (maxSeconds - minSeconds));
            terminalTimestamps.add(ref.minusSeconds(offset));
        }

        // 生成 91–365 天终态时间戳（夏季月份总工单量略微加权以支撑冷柜 2.2x 倍率）
        List<Instant> olderTimestamps = buildOlderTimestampsWithSummerBoost(rng, ref, olderTerminal);
        terminalTimestamps.addAll(olderTimestamps);
        Collections.shuffle(terminalTimestamps, rng);

        for (int i = 0; i < terminalCount; i++) {
            Instant ts = terminalTimestamps.get(i);
            TicketStatus st = terminalStatuses.get(i);
            int storeIndex = rng.nextInt(policy.distribution().storeCount());
            SlotKind kind;
            if (st == TicketStatus.REJECTED) {
                kind = SlotKind.REJECTED;
            } else if (undecidedTerminalIdx.contains(i)) {
                kind = SlotKind.UNDECIDED;
            } else {
                kind = SlotKind.NORMAL_DECIDABLE;
            }
            boolean hqCancel = (st == TicketStatus.CANCELLED) && (rng.nextDouble() < 0.45);
            long catId = pickCategoryWeighted(rng, isSummer(ts)).id();
            slots.add(new TicketSlot(
                    ts, storeIndex, catId, st, kind, null,
                    hqCancel, false, hqCancel, false, MaterialsMode.FULL
            ));
        }

        slots.sort(Comparator.comparing(TicketSlot::submittedAt));
        return slots;
    }

    private List<Instant> buildOlderTimestampsWithSummerBoost(Random rng, Instant ref, int count) {
        // 将 [ref - 365d, ref - 91d] 按天划分，夏季月份权重 1.18，其余 1.0
        List<Long> dayOffsets = new ArrayList<>();
        List<Double> weights = new ArrayList<>();
        double totalWeight = 0.0;
        for (long d = 91; d <= 364; d++) {
            Instant candidate = ref.minus(d, ChronoUnit.DAYS);
            double w = isSummer(candidate) ? 1.18 : 1.0;
            dayOffsets.add(d);
            weights.add(w);
            totalWeight += w;
        }
        List<Instant> result = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            double pick = rng.nextDouble() * totalWeight;
            double acc = 0.0;
            long chosenDay = 180;
            for (int j = 0; j < dayOffsets.size(); j++) {
                acc += weights.get(j);
                if (pick <= acc) {
                    chosenDay = dayOffsets.get(j);
                    break;
                }
            }
            long secInDay = rng.nextInt(86400);
            result.add(ref.minus(chosenDay, ChronoUnit.DAYS).plusSeconds(secInDay));
        }
        return result;
    }

    private boolean isSummer(Instant instant) {
        int month = instant.atOffset(ZoneOffset.UTC).getMonthValue();
        return policy.distribution().freezerSummerMonths().contains(month);
    }

    private CategorySpec pickCategoryWeighted(Random rng, boolean summer) {
        double mult = summer ? policy.distribution().freezerSummerMultiplier() : 1.0;
        double total = 0.0;
        for (CategorySpec spec : CATEGORY_SPECS) {
            total += "FREEZER".equals(spec.code()) ? spec.baseWeight() * mult : spec.baseWeight();
        }
        double pick = rng.nextDouble() * total;
        double acc = 0.0;
        for (CategorySpec spec : CATEGORY_SPECS) {
            acc += "FREEZER".equals(spec.code()) ? spec.baseWeight() * mult : spec.baseWeight();
            if (pick <= acc) {
                return spec;
            }
        }
        return CATEGORY_SPECS.get(0);
    }

    private MutableAsset pickAvailableAsset(
            Random rng, List<MutableAsset> assets, long storeId, long categoryId, Instant submittedAt,
            int repeatWindowDays, boolean preferRepeat,
            Map<Long, List<Instant>> completedHistory, Map<Long, Instant> busyUntil, Set<Long> activeOccupied
    ) {
        List<MutableAsset> repeatCandidates = new ArrayList<>();
        List<MutableAsset> normalCandidates = new ArrayList<>();
        for (MutableAsset asset : assets) {
            if (asset.storeId != storeId || asset.categoryId != categoryId) continue;
            if (!"ACTIVE".equals(asset.lifecycle)) continue;
            if (activeOccupied.contains(asset.id)) continue;
            if (asset.createdAt.isAfter(submittedAt.minus(1, ChronoUnit.DAYS))) continue;
            Instant lastBusy = busyUntil.get(asset.id);
            if (lastBusy != null && !lastBusy.isBefore(submittedAt.minus(2, ChronoUnit.HOURS))) continue;

            int recentDone = countCompletedWithinDays(completedHistory.get(asset.id), submittedAt, repeatWindowDays);
            if (recentDone > 0) {
                repeatCandidates.add(asset);
            } else {
                normalCandidates.add(asset);
            }
        }
        if (preferRepeat && !repeatCandidates.isEmpty()) {
            return repeatCandidates.get(rng.nextInt(repeatCandidates.size()));
        }
        if (!normalCandidates.isEmpty()) {
            return normalCandidates.get(rng.nextInt(normalCandidates.size()));
        }
        if (!repeatCandidates.isEmpty()) {
            return repeatCandidates.get(rng.nextInt(repeatCandidates.size()));
        }
        return null;
    }

    private MutableAsset pickAnyAvailableStoreAsset(
            Random rng, List<MutableAsset> assets, long storeId, Instant submittedAt,
            Map<Long, Instant> busyUntil, Set<Long> activeOccupied
    ) {
        List<MutableAsset> candidates = new ArrayList<>();
        for (MutableAsset asset : assets) {
            if (asset.storeId != storeId || !"ACTIVE".equals(asset.lifecycle)) continue;
            if (activeOccupied.contains(asset.id)) continue;
            if (asset.createdAt.isAfter(submittedAt.minus(1, ChronoUnit.DAYS))) continue;
            Instant lastBusy = busyUntil.get(asset.id);
            if (lastBusy != null && !lastBusy.isBefore(submittedAt.minus(2, ChronoUnit.HOURS))) continue;
            candidates.add(asset);
        }
        return candidates.isEmpty() ? null : candidates.get(rng.nextInt(candidates.size()));
    }

    private int countCompletedWithinDays(List<Instant> history, Instant asOf, int days) {
        if (history == null || history.isEmpty()) return 0;
        Instant start = asOf.minus(days, ChronoUnit.DAYS);
        int count = 0;
        for (Instant t : history) {
            if (!t.isBefore(start) && t.isBefore(asOf)) {
                count++;
            }
        }
        return count;
    }

    private FaultText generateFaultText(Random rng, TicketSlot slot, CategorySpec catSpec,
                                        boolean hasAsset, int completedInWindow, Double assetAgeYears) {
        ReviewPolicy.Rules rules = policy.rules();

        if (slot.kind() == SlotKind.UNDECIDED) {
            String kw = rules.undecidedKeywords().get(rng.nextInt(rules.undecidedKeywords().size()));
            return new FaultText(catSpec.name() + "异常", kw);
        }
        if (slot.kind() == SlotKind.REJECTED) {
            String kw = rules.rejectedKeywords().get(rng.nextInt(rules.rejectedKeywords().size()));
            return new FaultText(
                    catSpec.name() + "报修核查-" + kw,
                    "门店反馈" + catSpec.name() + "异常，经核查属于" + kw + "，无需派单维修。"
            );
        }

        // 针对固定要求“无需采购”的活跃槽位，生成直修类故障
        if (slot.requiresNoProcurementOnly()) {
            return buildDirectRepairText(rng, catSpec);
        }

        // 若满足重复核心故障或超年限重度损坏，按一定概率自然触发 REPLACEMENT 规则
        boolean eligibleRepeat = completedInWindow >= policy.thresholds().repeatCompletedThreshold();
        boolean eligibleAged = assetAgeYears != null && assetAgeYears >= policy.thresholds().assetAgeYearsThreshold();

        if (eligibleRepeat && rng.nextDouble() < 0.75) {
            String coreKw = pickCoreKeywordForCategory(rng, catSpec);
            return new FaultText(
                    catSpec.name() + "反复出现" + coreKw,
                    "该台" + catSpec.name() + "近半年多次维修，今日再次发生" + coreKw + "，影响门店正常运营。"
            );
        }
        if (eligibleAged && rng.nextDouble() < 0.28) {
            String heavyKw = rules.heavyComponentKeywords().get(rng.nextInt(rules.heavyComponentKeywords().size()));
            return new FaultText(
                    catSpec.name() + heavyKw + "评估",
                    "设备已连续服役多年，现场巡检发现" + heavyKw + "，故障较重请总部评估。"
            );
        }

        double roll = rng.nextDouble();
        if (slot.requiresProcurementOnly()) {
            return roll < 0.28 ? buildSevereReplacementText(rng, catSpec) : buildPartRepairText(rng, catSpec);
        }

        if (roll < 0.08) {
            return buildSevereReplacementText(rng, catSpec);
        } else if (roll < 0.50) {
            return buildPartRepairText(rng, catSpec);
        } else {
            return buildDirectRepairText(rng, catSpec);
        }
    }

    private FaultText buildSevereReplacementText(Random rng, CategorySpec catSpec) {
        String severeKw = policy.rules().replacementSevereKeywords()
                .get(rng.nextInt(policy.rules().replacementSevereKeywords().size()));
        boolean urgent = "FREEZER".equals(catSpec.code()) || "ICE_MAKER".equals(catSpec.code());
        String urgentNote = urgent ? "，柜温持续飙升请加急处理" : "";
        return new FaultText(
                catSpec.name() + severeKw,
                "门店" + catSpec.name() + "发生严重故障，现场检查确认" + severeKw + urgentNote + "，建议更换整机。"
        );
    }

    private FaultText buildPartRepairText(Random rng, CategorySpec catSpec) {
        String partKw = catSpec.typicalParts().get(rng.nextInt(catSpec.typicalParts().size()));
        String urgentNote = "";
        if ("FREEZER".equals(catSpec.code()) && rng.nextDouble() < 0.35) {
            urgentNote = "，核心制冷失效导致食材存在风险";
        } else if ("POS_IT".equals(catSpec.code()) && rng.nextDouble() < 0.30) {
            urgentNote = "，导致收银瘫痪无法结账";
        } else if ("ELECTRICAL".equals(catSpec.code()) && rng.nextDouble() < 0.30) {
            urgentNote = "，出现电路跳闸存在安全隐患";
        }
        return new FaultText(
                catSpec.name() + partKw + "故障需更换",
                "门店" + catSpec.name() + "运行异常，排查定位为" + partKw + "损坏" + urgentNote + "，申请采购配件更换。"
        );
    }

    private FaultText buildDirectRepairText(Random rng, CategorySpec catSpec) {
        String directKw = policy.rules().directRepairKeywords()
                .get(rng.nextInt(policy.rules().directRepairKeywords().size()));
        return new FaultText(
                catSpec.name() + "需现场" + directKw,
                "门店" + catSpec.name() + "轻微异常，初步排查只需现场" + directKw + "处理即可恢复正常。"
        );
    }

    private String pickCoreKeywordForCategory(Random rng, CategorySpec catSpec) {
        return switch (catSpec.code()) {
            case "FREEZER", "ICE_MAKER" -> rng.nextBoolean() ? "核心制冷失效" : "压缩机故障";
            case "POS_IT" -> "收银瘫痪";
            case "HVAC" -> "主控板故障";
            case "KITCHEN" -> "加热总成故障";
            default -> "核心电机故障";
        };
    }

    private List<PurchaseItemRow> buildPurchaseItems(
            Random rng, long poId, String plan, CategorySpec catSpec, long hqActorId, Instant confirmedAt,
            long startItemId, boolean requireSplittable
    ) {
        List<PurchaseItemRow> items = new ArrayList<>();
        long itemId = startItemId;
        String brand = catSpec.brands().get(rng.nextInt(catSpec.brands().size()));
        String model = catSpec.models().get(rng.nextInt(catSpec.models().size()));

        if ("REPLACEMENT".equals(plan)) {
            BigDecimal price = randomMoney(rng, catSpec.minReplacePrice().intValue(), catSpec.maxReplacePrice().intValue());
            items.add(new PurchaseItemRow(
                    itemId++, poId, "REPLACEMENT",
                    catSpec.assetNames().get(rng.nextInt(catSpec.assetNames().size())),
                    brand, model, 1, price, 0, true, hqActorId, confirmedAt
            ));
            // 约 35% 替换采购（或需要支持分批收货时必选）附带 1 条安装辅材（严格保持 REPLACEMENT 仅 1 条 qty=1）
            if (requireSplittable || rng.nextDouble() < 0.35) {
                items.add(new PurchaseItemRow(
                        itemId++, poId, "PART",
                        catSpec.name() + "安装辅材套装", brand, "KIT-STD",
                        1, randomMoney(rng, 80, 260), 0, true, hqActorId, confirmedAt
                ));
            }
        } else {
            int lineCount = (requireSplittable || rng.nextDouble() < 0.55) ? 2 : 1;
            List<String> parts = new ArrayList<>(catSpec.typicalParts());
            Collections.shuffle(parts, rng);
            for (int k = 0; k < lineCount; k++) {
                String partName = parts.get(k % parts.size());
                int qty = (lineCount == 1 && rng.nextDouble() < 0.45) ? 2 : (1 + rng.nextInt(2));
                BigDecimal unitPrice = randomMoney(rng, 65, 880);
                items.add(new PurchaseItemRow(
                        itemId++, poId, "PART", partName,
                        brand, model + "-P" + (k + 1), qty, unitPrice, 0, true, hqActorId, confirmedAt
                ));
            }
        }
        return items;
    }

    private ReceiptOutcome recordPartialReceipt(
            long seed, String ticketNo, int seq, PurchaseOrderBuilder po, List<MutablePurchaseItem> items,
            long receiverId, Instant receivedAt, long ticketId, TicketStatus currentStatus, int ticketVersion,
            long nextEventId, long nextReceiptId,
            List<TicketEventRow> events, List<MaterialReceiptRow> receipts, List<MaterialReceiptItemRow> receiptItems
    ) {
        long receiptId = nextReceiptId++;
        ticketVersion++;
        TicketEventRow evt = new TicketEventRow(
                nextEventId++, ticketId, ticketVersion, "materials-received",
                currentStatus.name(), currentStatus.name(),
                receiverId, "STORE_MANAGER", "PARTICIPANTS",
                "已登记部分材料到货", writeJson(EventPayload.empty()), receivedAt
        );
        events.add(evt);
        String reqKey = deterministicUuid("seed:" + seed + ":receipt:" + ticketNo + ":" + seq);
        receipts.add(new MaterialReceiptRow(receiptId, po.id, receiverId, receivedAt, "首批配件已签收", reqKey, evt.id(), receivedAt));

        boolean recorded = false;
        for (MutablePurchaseItem item : items) {
            int remaining = item.quantity - item.receivedQuantity;
            if (remaining <= 0) continue;
            if (!recorded) {
                int take = (items.size() > 1 && totalQuantity(items) > remaining) ? remaining : Math.max(1, remaining / 2);
                if (take >= remaining && totalQuantity(items) == remaining) {
                    take = remaining - 1;
                }
                if (take > 0) {
                    item.receivedQuantity += take;
                    receiptItems.add(new MaterialReceiptItemRow(receiptId, item.id, take));
                    recorded = true;
                }
            }
        }
        po.status = PurchaseStatus.PARTIALLY_RECEIVED;
        po.version++;
        po.updatedAt = receivedAt;
        return new ReceiptOutcome(ticketVersion, nextEventId, nextReceiptId);
    }

    private ReceiptOutcome recordRemainingReceipt(
            long seed, String ticketNo, int seq, PurchaseOrderBuilder po, List<MutablePurchaseItem> items,
            long receiverId, Instant receivedAt, long ticketId, TicketStatus currentStatus, int ticketVersion,
            long nextEventId, long nextReceiptId,
            List<TicketEventRow> events, List<MaterialReceiptRow> receipts, List<MaterialReceiptItemRow> receiptItems
    ) {
        long receiptId = nextReceiptId++;
        ticketVersion++;
        TicketEventRow evt = new TicketEventRow(
                nextEventId++, ticketId, ticketVersion, "materials-received",
                currentStatus.name(), currentStatus.name(),
                receiverId, "STORE_MANAGER", "PARTICIPANTS",
                "所需材料已全部收齐", writeJson(EventPayload.empty()), receivedAt
        );
        events.add(evt);
        String reqKey = deterministicUuid("seed:" + seed + ":receipt:" + ticketNo + ":" + seq);
        receipts.add(new MaterialReceiptRow(receiptId, po.id, receiverId, receivedAt, "全部材料已清点收齐", reqKey, evt.id(), receivedAt));

        for (MutablePurchaseItem item : items) {
            int remaining = item.quantity - item.receivedQuantity;
            if (remaining > 0) {
                item.receivedQuantity += remaining;
                receiptItems.add(new MaterialReceiptItemRow(receiptId, item.id, remaining));
            }
        }
        po.status = PurchaseStatus.RECEIVED;
        po.receivedAt = receivedAt;
        po.version++;
        po.updatedAt = receivedAt;
        return new ReceiptOutcome(ticketVersion, nextEventId, nextReceiptId);
    }

    private AttachmentRow buildResultAttachment(long seed, String ticketNo, int attempt,
                                                long uploaderId, long storeId, long ticketId,
                                                long boundEventId, Instant createdAt) {
        String id = deterministicUuid("seed:" + seed + ":result-photo:" + ticketNo + ":" + attempt);
        byte[] jpeg = MinimalJpegGenerator.generateMinimalJpeg(ticketNo + "-" + attempt);
        String sha256 = MinimalJpegGenerator.sha256Hex(jpeg);
        String objectKey = id + ".jpg";
        return new AttachmentRow(
                id, uploaderId, storeId, ticketId, null, "RESULT",
                "LOCAL", objectKey, "image/jpeg", jpeg.length, sha256,
                "BOUND", createdAt.plus(24, ChronoUnit.HOURS), boundEventId, createdAt, jpeg
        );
    }

    private long pickEngineer(Random rng, Long excludeEngineerId) {
        int engineerCount = policy.distribution().engineerCount();
        long baseEngineerId = 1L + policy.distribution().hqAdminCount() + policy.distribution().storeManagerCount();
        int totalWeight = 0;
        for (int i = 0; i < engineerCount; i++) {
            long engId = baseEngineerId + i;
            if (excludeEngineerId != null && excludeEngineerId == engId) continue;
            totalWeight += ENGINEER_WEIGHTS[i % ENGINEER_WEIGHTS.length];
        }
        int pick = rng.nextInt(Math.max(1, totalWeight));
        int acc = 0;
        for (int i = 0; i < engineerCount; i++) {
            long engId = baseEngineerId + i;
            if (excludeEngineerId != null && excludeEngineerId == engId) continue;
            acc += ENGINEER_WEIGHTS[i % ENGINEER_WEIGHTS.length];
            if (pick < acc) {
                return engId;
            }
        }
        return baseEngineerId;
    }

    private static boolean isReviewedByHq(TicketSlot slot) {
        if (slot.targetStatus() == TicketStatus.SUBMITTED) return false;
        return !(slot.targetStatus() == TicketStatus.CANCELLED && !slot.hqCancelInProcurement());
    }

    private static int totalQuantity(List<MutablePurchaseItem> items) {
        int sum = 0;
        for (MutablePurchaseItem item : items) sum += item.quantity;
        return sum;
    }

    private static BigDecimal randomAdjustment(Random rng) {
        if (rng.nextDouble() < 0.55) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        int yuan = -20 + rng.nextInt(91); // [-20, +70]
        return BigDecimal.valueOf(yuan).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal computeTotal(List<PurchaseItemRow> items, BigDecimal adjustment) {
        BigDecimal sum = adjustment;
        for (PurchaseItemRow item : items) {
            sum = sum.add(item.unitPrice().multiply(BigDecimal.valueOf(item.quantity())));
        }
        return sum.max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal randomMoney(Random rng, int minYuan, int maxYuan) {
        int span = Math.max(1, maxYuan - minYuan + 1);
        int yuan = minYuan + rng.nextInt(span);
        return BigDecimal.valueOf(yuan).setScale(2, RoundingMode.HALF_UP);
    }

    private static Instant advanceTime(Instant cursor, long amount, ChronoUnit unit, Instant ref) {
        Instant next = cursor.plus(amount, unit);
        return next.isAfter(ref) ? ref : next;
    }

    private static Instant clampToRef(Instant value, Instant ref) {
        return value.isAfter(ref) ? ref : value;
    }

    private static String deterministicUuid(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).toString().toLowerCase(Locale.ROOT);
    }

    private static String writeJson(Object obj) {
        try {
            return JSON.writeValueAsString(obj);
        } catch (Exception ex) {
            throw new IllegalStateException("序列化 JSON 失败", ex);
        }
    }

    private enum SlotKind { NORMAL_DECIDABLE, UNDECIDED, REJECTED }
    private enum MaterialsMode { FULL, ORDERED_ONLY, PARTIAL_ONLY }

    private record StoreTemplate(String code, String name, String region, String address) {}
    private record CategorySpec(
            long id, String code, String name, int baseWeight,
            List<String> assetNames, List<String> zones, List<String> brands, List<String> models,
            List<String> freeTextCategories, List<String> typicalParts,
            BigDecimal minReplacePrice, BigDecimal maxReplacePrice
    ) {}
    private record FaultText(String title, String description) {}
    private record TicketSlot(
            Instant submittedAt, int storeIndex, long categoryId, TicketStatus targetStatus,
            SlotKind kind, String slaOverdueKind, boolean requiresProcurementOnly,
            boolean requiresNoProcurementOnly, boolean hqCancelInProcurement,
            boolean createDraftPurchaseOrder, MaterialsMode materialsMode
    ) {}
    private record ReceiptOutcome(int ticketVersion, long nextEventId, long nextReceiptId) {}

    private static final class MutableAsset {
        final long id;
        final long storeId;
        final long categoryId;
        final String assetCode;
        final String name;
        final String zone;
        final String brand;
        final String model;
        final String serialNumber;
        String lifecycle;
        String healthStatus;
        final Long sourcePurchaseItemId;
        Long replacedByAssetId;
        final Instant createdAt;
        Instant updatedAt;

        MutableAsset(long id, long storeId, long categoryId, String assetCode, String name, String zone,
                     String brand, String model, String serialNumber, String lifecycle, String healthStatus,
                     Long sourcePurchaseItemId, Long replacedByAssetId, Instant createdAt, Instant updatedAt) {
            this.id = id;
            this.storeId = storeId;
            this.categoryId = categoryId;
            this.assetCode = assetCode;
            this.name = name;
            this.zone = zone;
            this.brand = brand;
            this.model = model;
            this.serialNumber = serialNumber;
            this.lifecycle = lifecycle;
            this.healthStatus = healthStatus;
            this.sourcePurchaseItemId = sourcePurchaseItemId;
            this.replacedByAssetId = replacedByAssetId;
            this.createdAt = createdAt;
            this.updatedAt = updatedAt;
        }

        AssetRow toRow() {
            return new AssetRow(
                    id, storeId, assetCode, name, zone, brand, model, serialNumber,
                    lifecycle, healthStatus, sourcePurchaseItemId, replacedByAssetId, createdAt, updatedAt
            );
        }
    }

    private static final class MutablePurchaseItem {
        final long id;
        final long purchaseOrderId;
        final String purpose;
        final String name;
        final String brand;
        final String model;
        final int quantity;
        final BigDecimal unitPrice;
        int receivedQuantity;
        final boolean specConfirmed;
        final Long specConfirmedBy;
        final Instant specConfirmedAt;

        MutablePurchaseItem(PurchaseItemRow row) {
            this.id = row.id();
            this.purchaseOrderId = row.purchaseOrderId();
            this.purpose = row.purpose();
            this.name = row.name();
            this.brand = row.brand();
            this.model = row.model();
            this.quantity = row.quantity();
            this.unitPrice = row.unitPrice();
            this.receivedQuantity = row.receivedQuantity();
            this.specConfirmed = row.specConfirmed();
            this.specConfirmedBy = row.specConfirmedBy();
            this.specConfirmedAt = row.specConfirmedAt();
        }

        PurchaseItemRow toRow() {
            return new PurchaseItemRow(
                    id, purchaseOrderId, purpose, name, brand, model, quantity,
                    unitPrice, receivedQuantity, specConfirmed, specConfirmedBy, specConfirmedAt
            );
        }
    }

    private static final class PurchaseOrderBuilder {
        final long id;
        final long ticketId;
        PurchaseStatus status;
        final String orderNumber;
        final String supplier;
        final Instant orderedAt;
        final String currency;
        final BigDecimal adjustmentAmount;
        final BigDecimal confirmedTotal;
        Instant receivedAt;
        int version;
        final Instant createdAt;
        Instant updatedAt;

        PurchaseOrderBuilder(long id, long ticketId, PurchaseStatus status, String orderNumber, String supplier,
                             Instant orderedAt, String currency, BigDecimal adjustmentAmount, BigDecimal confirmedTotal,
                             Instant receivedAt, int version, Instant createdAt, Instant updatedAt) {
            this.id = id;
            this.ticketId = ticketId;
            this.status = status;
            this.orderNumber = orderNumber;
            this.supplier = supplier;
            this.orderedAt = orderedAt;
            this.currency = currency;
            this.adjustmentAmount = adjustmentAmount;
            this.confirmedTotal = confirmedTotal;
            this.receivedAt = receivedAt;
            this.version = version;
            this.createdAt = createdAt;
            this.updatedAt = updatedAt;
        }

        PurchaseOrderRow build() {
            return new PurchaseOrderRow(
                    id, ticketId, status, orderNumber, supplier, orderedAt, currency,
                    adjustmentAmount, confirmedTotal, receivedAt, version, createdAt, updatedAt
            );
        }
    }
}
