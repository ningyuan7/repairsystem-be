package com.gaofeng.repair.seed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

public record ReviewPolicy(
        String version,
        String description,
        long defaultSeed,
        Instant referenceTime,
        Thresholds thresholds,
        SlaHours slaHours,
        Distribution distribution,
        Noise noise,
        Rules rules
) {
    public record Thresholds(
            int repeatHistoryDays,
            int repeatCompletedThreshold,
            int assetAgeYearsThreshold,
            int minDescriptionLengthForDecision
    ) {}

    public record SlaHours(
            int review,
            int accept,
            int repair,
            int acceptance
    ) {}

    public record Distribution(
            int storeCount,
            int assetsPerStoreMin,
            int assetsPerStoreMax,
            int hqAdminCount,
            int storeManagerCount,
            int engineerCount,
            int totalTickets,
            int recent90DaysMinTickets,
            int recent90DaysMaxTickets,
            int recent90DaysTargetTickets,
            int recent30DaysMinActiveTickets,
            int recent30DaysTargetActiveTickets,
            int minPerNonTerminalStatus,
            int minPerSlaOverdueKind,
            double rejectedRatio,
            double cancelledRatio,
            double completedRatio,
            double undecidedRatio,
            List<Integer> freezerSummerMonths,
            double freezerSummerMultiplier,
            double repeatFault180dRate,
            double acceptanceReturnRate,
            double reassignRate,
            double withdrawReassignRate,
            double partialReceiptRate,
            double costConfirmedRate
    ) {}

    public record Noise(
            double totalRate,
            double repairPartSwapRate,
            double partReplacementSwapRate
    ) {}

    public record Rules(
            List<String> undecidedKeywords,
            List<String> rejectedKeywords,
            List<String> replacementSevereKeywords,
            List<String> coreFaultKeywords,
            List<String> heavyComponentKeywords,
            List<String> partRepairKeywords,
            List<String> directRepairKeywords,
            List<String> urgentCategories,
            List<String> urgentKeywords
    ) {}

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    public static ReviewPolicy load(Path path) throws IOException {
        if (path == null || !Files.isRegularFile(path)) {
            throw new IOException("规则策略文件不存在: " + path);
        }
        ReviewPolicy policy = MAPPER.readValue(Files.readString(path), ReviewPolicy.class);
        validate(policy);
        return policy;
    }

    private static void validate(ReviewPolicy policy) {
        if (policy.version() == null || policy.version().isBlank()) {
            throw new IllegalArgumentException("规则策略文件缺少 version 字段");
        }
        if (policy.thresholds() == null || policy.slaHours() == null || policy.distribution() == null
                || policy.noise() == null || policy.rules() == null) {
            throw new IllegalArgumentException("规则策略文件缺少必填配置节");
        }
        if (policy.noise().totalRate() < 0.0 || policy.noise().totalRate() > 1.0) {
            throw new IllegalArgumentException("噪声总比例必须在 [0, 1] 之间");
        }
        double ratioSum = policy.distribution().rejectedRatio()
                + policy.distribution().cancelledRatio()
                + policy.distribution().completedRatio();
        if (Math.abs(ratioSum - 1.0) > 1e-6) {
            throw new IllegalArgumentException("终态分布比例之和必须等于 1.0，当前为: " + ratioSum);
        }
    }

    public static Path defaultPolicyPath() {
        return Path.of("seed", "review-policy.json");
    }
}
