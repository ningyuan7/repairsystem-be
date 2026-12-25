package com.gaofeng.repair.aftersales.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Map;

/**
 * 保修期纯函数判断（对应 23-after-sales-reversal.md 第 3 节，供售后模块与 Agent 工具复用）。
 * 边界规则：startAt + days 当天 23:59:59（Asia/Shanghai）之前算保修内，次日 00:00:00 起算保修外。
 */
public final class WarrantyCalculator {

    public static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Shanghai");

    public record WarrantyRule(String categoryCode, int partsDays, int laborDays) {}

    public record WarrantyEvaluation(
            String categoryCode,
            int partsDays,
            int laborDays,
            Instant partsExpiresAt,
            Instant laborExpiresAt,
            boolean partsInWarranty,
            boolean laborInWarranty,
            boolean inWarranty
    ) {}

    private static final Map<String, WarrantyRule> DEFAULTS = Map.of(
            "冷柜", new WarrantyRule("冷柜", 180, 90),
            "空调", new WarrantyRule("空调", 180, 90),
            "收银设备", new WarrantyRule("收银设备", 365, 180),
            "照明", new WarrantyRule("照明", 90, 30),
            "货架", new WarrantyRule("货架", 365, 0),
            "其他", new WarrantyRule("其他", 90, 30)
    );

    private WarrantyCalculator() {}

    public static WarrantyRule defaultRule(String categoryName) {
        if (categoryName == null || categoryName.isBlank()) {
            return DEFAULTS.get("其他");
        }
        String key = categoryName.strip();
        return DEFAULTS.getOrDefault(key, DEFAULTS.get("其他"));
    }

    public static WarrantyEvaluation evaluate(
            String categoryName,
            Instant startAt,
            Instant now,
            ZoneId zone,
            WarrantyRule customRule
    ) {
        ZoneId z = zone == null ? DEFAULT_ZONE : zone;
        WarrantyRule rule = customRule != null ? customRule : defaultRule(categoryName);
        if (startAt == null || now == null) {
            return new WarrantyEvaluation(
                    rule.categoryCode(), rule.partsDays(), rule.laborDays(),
                    null, null, false, false, false
            );
        }

        LocalDate baseDate = startAt.atZone(z).toLocalDate();
        Instant partsExp = rule.partsDays() <= 0
                ? null
                : baseDate.plusDays(rule.partsDays()).atTime(LocalTime.of(23, 59, 59)).atZone(z).toInstant();
        Instant laborExp = rule.laborDays() <= 0
                ? null
                : baseDate.plusDays(rule.laborDays()).atTime(LocalTime.of(23, 59, 59)).atZone(z).toInstant();

        boolean partsOk = partsExp != null && !now.isAfter(partsExp);
        boolean laborOk = laborExp != null && !now.isAfter(laborExp);
        return new WarrantyEvaluation(
                rule.categoryCode(),
                rule.partsDays(),
                rule.laborDays(),
                partsExp,
                laborExp,
                partsOk,
                laborOk,
                partsOk || laborOk
        );
    }
}
