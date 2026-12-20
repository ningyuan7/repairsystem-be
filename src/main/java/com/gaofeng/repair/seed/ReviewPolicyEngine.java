package com.gaofeng.repair.seed;

import java.util.List;
import java.util.Objects;

public final class ReviewPolicyEngine {

    public enum DecisionType {
        UNDECIDED,
        REJECTED,
        REPAIR,
        PART_REPAIR,
        REPLACEMENT
    }

    public record ReviewContext(
            String categoryName,
            String facilityName,
            String brand,
            String model,
            String title,
            String description,
            boolean hasAssetRecord,
            int completedRepairsLastWindow,
            Double assetAgeYears
    ) {}

    public record ReviewDecision(
            DecisionType decisionType,
            String resolutionPlan,
            Boolean procurementRequired,
            String priority,
            String matchedRule
    ) {}

    private final ReviewPolicy policy;

    public ReviewPolicyEngine(ReviewPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
    }

    public ReviewPolicy policy() {
        return policy;
    }

    public ReviewDecision evaluate(ReviewContext context) {
        Objects.requireNonNull(context, "context must not be null");
        String category = safe(context.categoryName());
        String facility = safe(context.facilityName());
        String title = safe(context.title());
        String description = safe(context.description());
        String text = title + " " + description + " " + facility;

        ReviewPolicy.Rules rules = policy.rules();
        ReviewPolicy.Thresholds thresholds = policy.thresholds();

        String priority = evaluatePriority(category, text, rules);

        boolean matchesRejected = containsAny(text, rules.rejectedKeywords());
        boolean missingFacilityMeta = !context.hasAssetRecord()
                && isBlank(context.brand())
                && isBlank(context.model());
        boolean descriptionTooShort = description.strip().length() < thresholds.minDescriptionLengthForDecision();
        boolean matchesUndecidedKeyword = containsAny(text, rules.undecidedKeywords());

        // 1. UNDECIDED（信息不足）：无历史记录且设施信息/故障描述不全，规则引擎必须输出 UNDECIDED，不硬给决策
        if (!matchesRejected
                && context.completedRepairsLastWindow() == 0
                && ((missingFacilityMeta && (descriptionTooShort || matchesUndecidedKeyword))
                || (descriptionTooShort && matchesUndecidedKeyword))) {
            return new ReviewDecision(DecisionType.UNDECIDED, null, null, priority, "R1_UNDECIDED_INSUFFICIENT_INFO");
        }

        // 2. REJECTED：误报 / 非设施问题 / 重复无效报修
        if (matchesRejected) {
            return new ReviewDecision(DecisionType.REJECTED, null, false, priority, "R2_REJECTED_INVALID_REPORT");
        }

        // 3. REPLACEMENT + procurementRequired=true
        if (containsAny(text, rules.replacementSevereKeywords())) {
            return new ReviewDecision(DecisionType.REPLACEMENT, "REPLACEMENT", true, priority, "R3A_REPLACEMENT_SEVERE");
        }
        if (context.completedRepairsLastWindow() >= thresholds.repeatCompletedThreshold()
                && containsAny(text, rules.coreFaultKeywords())) {
            return new ReviewDecision(DecisionType.REPLACEMENT, "REPLACEMENT", true, priority, "R3B_REPLACEMENT_REPEAT_CORE");
        }
        if (context.assetAgeYears() != null
                && context.assetAgeYears() >= thresholds.assetAgeYearsThreshold()
                && containsAny(text, rules.heavyComponentKeywords())) {
            return new ReviewDecision(DecisionType.REPLACEMENT, "REPLACEMENT", true, priority, "R3C_REPLACEMENT_AGED_HEAVY");
        }

        // 4. PART_REPAIR + procurementRequired=true
        if (containsAny(text, rules.partRepairKeywords())) {
            return new ReviewDecision(DecisionType.PART_REPAIR, "PART_REPAIR", true, priority, "R4_PART_REPAIR");
        }

        // 5. REPAIR + procurementRequired=false
        if (containsAny(text, rules.directRepairKeywords())) {
            return new ReviewDecision(DecisionType.REPAIR, "REPAIR", false, priority, "R5_DIRECT_REPAIR");
        }

        // 未命中任何明确规则：归入 UNDECIDED，不硬给决策
        return new ReviewDecision(DecisionType.UNDECIDED, null, null, priority, "R1_UNDECIDED_NO_RULE_MATCH");
    }

    private static String evaluatePriority(String category, String text, ReviewPolicy.Rules rules) {
        if (containsAny(text, rules.urgentKeywords())) {
            return "URGENT";
        }
        boolean urgentCategory = containsAny(category, rules.urgentCategories());
        if (urgentCategory && containsAny(text, rules.coreFaultKeywords())) {
            return "URGENT";
        }
        return "NORMAL";
    }

    private static boolean containsAny(String text, List<String> keywords) {
        if (text == null || text.isEmpty() || keywords == null || keywords.isEmpty()) {
            return false;
        }
        for (String keyword : keywords) {
            if (keyword != null && !keyword.isEmpty() && text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
