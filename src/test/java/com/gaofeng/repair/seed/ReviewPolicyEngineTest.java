package com.gaofeng.repair.seed;

import com.gaofeng.repair.seed.ReviewPolicyEngine.DecisionType;
import com.gaofeng.repair.seed.ReviewPolicyEngine.ReviewContext;
import com.gaofeng.repair.seed.ReviewPolicyEngine.ReviewDecision;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewPolicyEngineTest {

    @Test
    void loadsPolicyFileWithVersionAndConfiguredThresholds() throws Exception {
        ReviewPolicy policy = ReviewPolicy.load(ReviewPolicy.defaultPolicyPath());
        assertThat(policy.version()).isEqualTo("1.0.0");
        assertThat(policy.defaultSeed()).isEqualTo(20261217L);
        assertThat(policy.thresholds().repeatHistoryDays()).isEqualTo(180);
        assertThat(policy.thresholds().repeatCompletedThreshold()).isEqualTo(2);
        assertThat(policy.thresholds().assetAgeYearsThreshold()).isEqualTo(4);
        assertThat(policy.distribution().rejectedRatio()).isEqualTo(0.04);
        assertThat(policy.noise().totalRate()).isEqualTo(0.10);
        assertThat(policy.noise().repairPartSwapRate()).isEqualTo(0.06);
        assertThat(policy.noise().partReplacementSwapRate()).isEqualTo(0.04);
    }

    @Test
    void evaluatesUndecidedWhenInsufficientInformationAndNoHistory() throws Exception {
        ReviewPolicyEngine engine = new ReviewPolicyEngine(ReviewPolicy.load(ReviewPolicy.defaultPolicyPath()));
        ReviewDecision decision = engine.evaluate(new ReviewContext(
                "冷柜", "后厨冷柜", null, null,
                "设备异常", "原因不明，待现场排查",
                false, 0, null
        ));

        assertThat(decision.decisionType()).isEqualTo(DecisionType.UNDECIDED);
        assertThat(decision.resolutionPlan()).isNull();
        assertThat(decision.procurementRequired()).isNull();
    }

    @Test
    void evaluatesRejectedForFalseAlarmsAndDuplicates() throws Exception {
        ReviewPolicyEngine engine = new ReviewPolicyEngine(ReviewPolicy.load(ReviewPolicy.defaultPolicyPath()));
        ReviewDecision decision = engine.evaluate(new ReviewContext(
                "照明电气", "前厅照明灯", "雷士", "NVC-88",
                "前厅照明异常", "门店核实属于误报，插座未插电源，已自行恢复无需维修。",
                true, 0, 1.5
        ));

        assertThat(decision.decisionType()).isEqualTo(DecisionType.REJECTED);
        assertThat(decision.resolutionPlan()).isNull();
        assertThat(decision.procurementRequired()).isFalse();
    }

    @Test
    void evaluatesReplacementForAllThreeConfiguredConditions() throws Exception {
        ReviewPolicy policy = ReviewPolicy.load(ReviewPolicy.defaultPolicyPath());
        ReviewPolicyEngine engine = new ReviewPolicyEngine(policy);

        // (a) 整机报废 / 核心总成不可修
        ReviewDecision severe = engine.evaluate(new ReviewContext(
                "冷柜", "立式冷柜", "星星", "XF-600",
                "冷柜核心总成烧毁", "箱体严重老化且核心总成烧毁，评估为整机报废，柜温持续飙升。",
                true, 0, 1.2
        ));
        assertThat(severe.decisionType()).isEqualTo(DecisionType.REPLACEMENT);
        assertThat(severe.resolutionPlan()).isEqualTo("REPLACEMENT");
        assertThat(severe.procurementRequired()).isTrue();
        assertThat(severe.priority()).isEqualTo("URGENT");

        // (b) 同设施过去 180 天已完成维修 >= 2 次且再次核心故障
        ReviewDecision repeatCore = engine.evaluate(new ReviewContext(
                "制冰机", "商用制冰机", "雪人", "XR-200",
                "制冰机核心制冷失效", "该设施近半年多次维修，今日再次出现压缩机故障导致制冰停机。",
                true, 2, 2.0
        ));
        assertThat(repeatCore.decisionType()).isEqualTo(DecisionType.REPLACEMENT);
        assertThat(repeatCore.procurementRequired()).isTrue();
        assertThat(repeatCore.priority()).isEqualTo("URGENT");

        // (c) 建档 >= 4 年且触发重度部件损坏
        ReviewDecision agedHeavy = engine.evaluate(new ReviewContext(
                "空调", "商用风管机", "格力", "FGR-72",
                "风管机压缩机损坏", "运行噪音剧烈并停机，检测为压缩机损坏需要整体处置。",
                true, 0, 4.3
        ));
        assertThat(agedHeavy.decisionType()).isEqualTo(DecisionType.REPLACEMENT);
        assertThat(agedHeavy.procurementRequired()).isTrue();
        assertThat(agedHeavy.priority()).isEqualTo("NORMAL");
    }

    @Test
    void evaluatesPartRepairAndDirectRepairAndRespectsPolicyThresholdsWithoutHardcoding() throws Exception {
        ReviewPolicy basePolicy = ReviewPolicy.load(ReviewPolicy.defaultPolicyPath());
        ReviewPolicyEngine engine = new ReviewPolicyEngine(basePolicy);

        ReviewDecision part = engine.evaluate(new ReviewContext(
                "收银IT", "热敏小票打印机", "佳博", "GP-80",
                "收银小票机打印头故障", "门店反馈收银瘫痪，小票机打印头老化缺行需更换打印头。",
                true, 0, 1.8
        ));
        assertThat(part.decisionType()).isEqualTo(DecisionType.PART_REPAIR);
        assertThat(part.resolutionPlan()).isEqualTo("PART_REPAIR");
        assertThat(part.procurementRequired()).isTrue();
        assertThat(part.priority()).isEqualTo("URGENT");

        ReviewDecision repair = engine.evaluate(new ReviewContext(
                "空调", "前厅风管机", "美的", "MD-50",
                "空调排水管堵塞疏通", "内机滴水，现场检查排水管积垢，需要疏通与清洁滤网。",
                true, 0, 2.1
        ));
        assertThat(repair.decisionType()).isEqualTo(DecisionType.REPAIR);
        assertThat(repair.resolutionPlan()).isEqualTo("REPAIR");
        assertThat(repair.procurementRequired()).isFalse();
        assertThat(repair.priority()).isEqualTo("NORMAL");

        // 证明阈值来自策略文件而非代码硬编码：把建档年限阈值改为 10 年，4.3 年设备不再命中替换
        ReviewPolicy stricterPolicy = new ReviewPolicy(
                basePolicy.version(), basePolicy.description(), basePolicy.defaultSeed(), basePolicy.referenceTime(),
                new ReviewPolicy.Thresholds(180, 5, 10, 12),
                basePolicy.slaHours(), basePolicy.distribution(), basePolicy.noise(), basePolicy.rules()
        );
        ReviewPolicyEngine stricterEngine = new ReviewPolicyEngine(stricterPolicy);
        ReviewDecision downgraded = stricterEngine.evaluate(new ReviewContext(
                "冷柜", "立式冷柜", "星星", "XF-600",
                "冷柜压缩机损坏需换温控器与压缩机配件", "门店反映温控器异常并伴随压缩机损坏风险，需更换压缩机配件。",
                true, 2, 4.3
        ));
        assertThat(downgraded.decisionType()).isEqualTo(DecisionType.PART_REPAIR);
    }
}
