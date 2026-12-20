package com.gaofeng.repair.seed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.gaofeng.repair.seed.SeedInvariantVerifier.CheckResult;
import com.gaofeng.repair.seed.SeedInvariantVerifier.DistributionStats;
import com.gaofeng.repair.seed.SeedInvariantVerifier.ReplayStats;
import com.gaofeng.repair.seed.SeedInvariantVerifier.VerificationReport;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

public final class RepairSeedCli {

    private static final ObjectMapper JSON = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(SerializationFeature.INDENT_OUTPUT);

    private RepairSeedCli() {}

    public static void main(String[] args) {
        try {
            int exitCode = run(args, System.getenv());
            if (exitCode != 0) {
                System.exit(exitCode);
            }
        } catch (Exception ex) {
            System.err.println("[ERROR] " + ex.getMessage());
            System.exit(1);
        }
    }

    static int run(String[] args, Map<String, String> env) throws Exception {
        Instant started = Instant.now();
        SeedConfig config = SeedConfig.parse(args, env);
        ReviewPolicy policy = ReviewPolicy.load(config.policyPath());
        long seed = config.seedOverride() != null ? config.seedOverride() : policy.defaultSeed();
        Instant referenceTime = config.referenceTimeOverride() != null ? config.referenceTimeOverride() : policy.referenceTime();

        String targetDb = DatabaseIsolationGuard.extractDatabaseName(config.jdbcUrl());

        if ("seed".equals(config.command())) {
            SyntheticDataGenerator generator = new SyntheticDataGenerator(policy);
            SyntheticDataset dataset = generator.generate(seed, config.noiseRateOverride(), referenceTime, config.demoPassword());

            SeedDatabaseWriter.writeToDatabase(
                    config.jdbcUrl(),
                    config.dbUsername(),
                    config.dbPassword(),
                    dataset,
                    config.storageDir(),
                    false
            );

            VerificationReport report;
            try (Connection verifyConn = DriverManager.getConnection(config.jdbcUrl(), config.dbUsername(), config.dbPassword())) {
                DatabaseIsolationGuard.verifyConnectedDatabase(verifyConn, false);
                SeedInvariantVerifier verifier = new SeedInvariantVerifier(policy);
                report = verifier.verifyDatabase(verifyConn, config.storageDir(), referenceTime);
            }

            long elapsedMs = Duration.between(started, Instant.now()).toMillis();
            printReport("SEED + VERIFY", targetDb, seed, dataset.effectiveNoiseRate(), config.storageDir(), elapsedMs, report);
            writeJsonIfRequested(config.reportJsonPath(), report);
            return report.allPassed() ? 0 : 2;
        } else {
            VerificationReport report;
            try (Connection verifyConn = DriverManager.getConnection(config.jdbcUrl(), config.dbUsername(), config.dbPassword())) {
                DatabaseIsolationGuard.verifyConnectedDatabase(verifyConn, false);
                SeedInvariantVerifier verifier = new SeedInvariantVerifier(policy);
                report = verifier.verifyDatabase(verifyConn, config.storageDir(), referenceTime);
            }
            long elapsedMs = Duration.between(started, Instant.now()).toMillis();
            printReport("VERIFY ONLY", targetDb, seed, policy.noise().totalRate(), config.storageDir(), elapsedMs, report);
            writeJsonIfRequested(config.reportJsonPath(), report);
            return report.allPassed() ? 0 : 2;
        }
    }

    private static void writeJsonIfRequested(Path reportPath, VerificationReport report) throws Exception {
        if (reportPath == null) return;
        Path normalized = reportPath.toAbsolutePath().normalize();
        if (normalized.getParent() != null) {
            Files.createDirectories(normalized.getParent());
        }
        Files.writeString(normalized, JSON.writeValueAsString(report));
        System.out.println("结构化校验报告已写入: " + normalized);
    }

    private static void printReport(String mode, String targetDb, long seed, double noiseRate, Path storageDir,
                                    long elapsedMs, VerificationReport report) {
        System.out.println("========================================================================");
        System.out.printf(" 门店设施报修系统合成数据报告 [%s]%n", mode);
        System.out.println("========================================================================");
        System.out.printf(" 目标数据库   : %s (repair_* 命名空间隔离校验通过)%n", targetDb);
        System.out.printf(" 规则策略版本 : v%s%n", report.policyVersion());
        System.out.printf(" 随机种子     : %d | 噪声率: %.1f%% | 基准时间: %s%n", seed, noiseRate * 100.0, report.referenceTime());
        System.out.printf(" 附件私有目录 : %s%n", storageDir.toAbsolutePath().normalize());
        System.out.printf(" 数据摘要     : %s%n", report.dataDigest());
        System.out.printf(" 执行耗时     : %d ms%n", elapsedMs);
        System.out.println("------------------------------------------------------------------------");
        System.out.println(" [分表数据量]");
        for (Map.Entry<String, Integer> entry : report.tableCounts().entrySet()) {
            System.out.printf("   %-30s : %d%n", entry.getKey(), entry.getValue());
        }
        DistributionStats d = report.distributionStats();
        System.out.println("------------------------------------------------------------------------");
        System.out.println(" [时间窗口与业务分布]");
        System.out.printf("   工单总量 / 近90天 / 近30天活跃 : %d / %d / %d%n",
                d.totalTickets(), d.recent90DaysTickets(), d.recent30DaysActiveTickets());
        System.out.println("   状态分布 : " + d.statusCounts());
        System.out.println("   SLA 超时 : " + d.slaOverdueCounts());
        System.out.printf("   冷柜夏季(6-8月)月均倍率       : %.2fx%n", d.freezerSummerMultiplierActual());
        System.out.printf("   同设施180天重复故障率         : %.2f%%%n", d.repeatFault180dRateActual() * 100.0);
        System.out.printf("   验收退回率 (return)           : %.2f%%%n", d.acceptanceReturnRateActual() * 100.0);
        System.out.printf("   改派率 (reassign)             : %.2f%%%n", d.reassignRateActual() * 100.0);
        System.out.printf("   撤回重派率 (withdraw)         : %.2f%%%n", d.withdrawReassignRateActual() * 100.0);
        System.out.printf("   采购分批到货率                : %.2f%%%n", d.partialReceiptRateActual() * 100.0);
        System.out.printf("   已完成工单费用确认率          : %.2f%%%n", d.costConfirmedRateActual() * 100.0);

        ReplayStats r = report.replayStats();
        System.out.println("------------------------------------------------------------------------");
        System.out.println(" [无噪声规则按 asOf 回放对照]");
        System.out.printf("   已审核工单总数 : %d | 可判定分母: %d | UNDECIDED(不入分母): %d%n",
                r.totalReviewedTickets(), r.decidableTickets(), r.undecidedTickets());
        System.out.printf("   规则命中数     : %d/%d | 一致率: %.2f%%%n",
                r.matchedTickets(), r.decidableTickets(), r.agreementRate() * 100.0);
        System.out.println("   无噪声规则分类 : " + r.decisionBreakdown());

        System.out.println("------------------------------------------------------------------------");
        System.out.println(" [不变量校验结果]");
        for (CheckResult check : report.checks()) {
            System.out.printf("   [%s] %s - %s%n", check.passed() ? "PASS" : "FAIL", check.name(), check.summary());
            for (int i = 0; i < Math.min(10, check.violations().size()); i++) {
                System.out.println("       ! " + check.violations().get(i));
            }
            if (check.violations().size() > 10) {
                System.out.println("       ... 其余 " + (check.violations().size() - 10) + " 条略");
            }
        }
        System.out.println("========================================================================");
        System.out.println(" 最终结论: " + (report.allPassed() ? "ALL CHECKS PASSED (100%)" : "FAILED"));
        System.out.println("========================================================================");
    }
}
