package com.gaofeng.repair.aftersales;

import com.gaofeng.repair.aftersales.service.WarrantyCalculator;
import com.gaofeng.repair.aftersales.service.WarrantyCalculator.WarrantyEvaluation;
import com.gaofeng.repair.aftersales.service.WarrantyCalculator.WarrantyRule;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第 6 步（A2）保修期纯函数边界测试（对应 23-after-sales-reversal.md 第 3 节与第 8 节）。
 */
class WarrantyCalculatorTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Test
    void defaultPoliciesShouldMatchSpecification() {
        assertEquals(new WarrantyRule("冷柜", 180, 90), WarrantyCalculator.defaultRule("冷柜"));
        assertEquals(new WarrantyRule("空调", 180, 90), WarrantyCalculator.defaultRule("空调"));
        assertEquals(new WarrantyRule("收银设备", 365, 180), WarrantyCalculator.defaultRule("收银设备"));
        assertEquals(new WarrantyRule("照明", 90, 30), WarrantyCalculator.defaultRule("照明"));
        assertEquals(new WarrantyRule("货架", 365, 0), WarrantyCalculator.defaultRule("货架"));
        assertEquals(new WarrantyRule("其他", 90, 30), WarrantyCalculator.defaultRule("未知品类"));
    }

    @Test
    void boundaryAt235959ShanghaiShouldBeInWarrantyAndNextDay000000ShouldBeExpired() {
        // 2026-01-01 10:00:00 Asia/Shanghai 验收完成，照明人工保修 30 天 -> 截止 2026-01-31 23:59:59 Asia/Shanghai
        Instant completedAt = ZonedDateTime.of(2026, 1, 1, 10, 0, 0, 0, SHANGHAI).toInstant();
        Instant lastSecondInWarranty = ZonedDateTime.of(2026, 1, 31, 23, 59, 59, 0, SHANGHAI).toInstant();
        Instant firstSecondExpired = ZonedDateTime.of(2026, 2, 1, 0, 0, 0, 0, SHANGHAI).toInstant();

        WarrantyEvaluation inEval = WarrantyCalculator.evaluate("照明", completedAt, lastSecondInWarranty, SHANGHAI, null);
        assertTrue(inEval.laborInWarranty(), "当天 23:59:59 应为人工保修内");
        assertTrue(inEval.partsInWarranty(), "当天 23:59:59 应为配件保修内");
        assertTrue(inEval.inWarranty());

        WarrantyEvaluation afterLabor = WarrantyCalculator.evaluate("照明", completedAt, firstSecondExpired, SHANGHAI, null);
        assertFalse(afterLabor.laborInWarranty(), "次日 00:00:00 人工保修应失效");
        assertTrue(afterLabor.partsInWarranty(), "90 天配件保修仍在期内");
        assertTrue(afterLabor.inWarranty());

        // 90 天后（2026-04-02 00:00:00）配件与人工均过保
        Instant allExpired = ZonedDateTime.of(2026, 4, 2, 0, 0, 0, 0, SHANGHAI).toInstant();
        WarrantyEvaluation expiredEval = WarrantyCalculator.evaluate("照明", completedAt, allExpired, SHANGHAI, null);
        assertFalse(expiredEval.partsInWarranty());
        assertFalse(expiredEval.laborInWarranty());
        assertFalse(expiredEval.inWarranty());
    }

    @Test
    void zeroLaborDaysPolicyShouldNeverGrantLaborWarranty() {
        Instant completedAt = ZonedDateTime.of(2026, 6, 1, 12, 0, 0, 0, SHANGHAI).toInstant();
        Instant sameDay = ZonedDateTime.of(2026, 6, 1, 18, 0, 0, 0, SHANGHAI).toInstant();

        WarrantyEvaluation eval = WarrantyCalculator.evaluate("货架", completedAt, sameDay, SHANGHAI, null);
        assertTrue(eval.partsInWarranty());
        assertFalse(eval.laborInWarranty(), "货架人工保修为 0 天");
    }
}
