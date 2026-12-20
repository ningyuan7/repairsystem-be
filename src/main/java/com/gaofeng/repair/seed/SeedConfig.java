package com.gaofeng.repair.seed;

import com.gaofeng.repair.access.service.InvitationService;
import com.gaofeng.repair.common.RepairException;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;

public record SeedConfig(
        String command,
        String jdbcUrl,
        String dbUsername,
        String dbPassword,
        String demoPassword,
        Path policyPath,
        Path storageDir,
        Long seedOverride,
        Double noiseRateOverride,
        Instant referenceTimeOverride,
        Path reportJsonPath
) {
    public static final String ENV_DEMO_PASSWORD = "REPAIR_SEED_DEMO_PASSWORD";
    public static final String ENV_DB_URL = "REPAIR_SEED_DB_URL";
    public static final String ENV_DB_USERNAME = "REPAIR_SEED_DB_USERNAME";
    public static final String ENV_DB_PASSWORD = "REPAIR_SEED_DB_PASSWORD";
    public static final String ENV_STORAGE_DIR = "REPAIR_SEED_STORAGE_DIR";

    private static final String DEFAULT_SEED_DB_URL =
            "jdbc:mysql://localhost:3306/repair_seed?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&characterEncoding=utf8&connectTimeout=5000&socketTimeout=30000";
    private static final String DEFAULT_STORAGE_DIR = "data/repair-seed-private";

    public static SeedConfig parse(String[] args, Map<String, String> env) {
        String command = "seed";
        int idx = 0;
        if (args != null && args.length > 0 && !args[0].startsWith("--")) {
            command = args[0].strip().toLowerCase(Locale.ROOT);
            idx = 1;
        }
        if (!"seed".equals(command) && !"verify".equals(command)) {
            throw new IllegalArgumentException("不支持的子命令: " + command + "（仅支持 seed 或 verify）");
        }

        String jdbcUrl = firstNonBlank(env.get(ENV_DB_URL), DEFAULT_SEED_DB_URL);
        String dbUsername = env.get(ENV_DB_USERNAME);
        String dbPassword = env.get(ENV_DB_PASSWORD);
        Path policyPath = ReviewPolicy.defaultPolicyPath();
        Path storageDir = Path.of(firstNonBlank(env.get(ENV_STORAGE_DIR), DEFAULT_STORAGE_DIR));
        Long seedOverride = null;
        Double noiseRateOverride = null;
        Instant referenceTimeOverride = null;
        Path reportJsonPath = null;

        if (args != null) {
            for (int i = idx; i < args.length; i++) {
                String arg = args[i];
                if (arg.startsWith("--seed=")) {
                    seedOverride = Long.parseLong(arg.substring("--seed=".length()).strip());
                } else if (arg.startsWith("--noise-rate=")) {
                    double rate = Double.parseDouble(arg.substring("--noise-rate=".length()).strip());
                    if (rate < 0.0 || rate > 1.0) {
                        throw new IllegalArgumentException("--noise-rate 必须在 [0.0, 1.0] 范围内");
                    }
                    noiseRateOverride = rate;
                } else if (arg.startsWith("--policy=")) {
                    policyPath = Path.of(arg.substring("--policy=".length()).strip());
                } else if (arg.startsWith("--storage-dir=")) {
                    storageDir = Path.of(arg.substring("--storage-dir=".length()).strip());
                } else if (arg.startsWith("--reference-time=")) {
                    referenceTimeOverride = Instant.parse(arg.substring("--reference-time=".length()).strip());
                } else if (arg.startsWith("--report-json=")) {
                    reportJsonPath = Path.of(arg.substring("--report-json=".length()).strip());
                } else if (arg.startsWith("--db-url=")) {
                    jdbcUrl = arg.substring("--db-url=".length()).strip();
                } else {
                    throw new IllegalArgumentException("未知 CLI 参数: " + arg);
                }
            }
        }

        // CLI 仅允许操作合法的 repair_* 目标库（如 repair_seed、repair_system、repair_test_*）
        DatabaseIsolationGuard.validateCliTargetDatabase(jdbcUrl);

        if (dbUsername == null || dbUsername.isBlank()) {
            throw new IllegalArgumentException("缺少环境变量 " + ENV_DB_USERNAME + "，请先配置 MySQL 用户名（代码不内置凭据）");
        }
        if (dbPassword == null) {
            throw new IllegalArgumentException("缺少环境变量 " + ENV_DB_PASSWORD + "，请先配置 MySQL 密码（代码不内置凭据）");
        }

        String demoPassword = "seed".equals(command) ? resolveDemoPassword(env) : null;

        return new SeedConfig(
                command,
                jdbcUrl,
                dbUsername.strip(),
                dbPassword,
                demoPassword,
                policyPath,
                storageDir,
                seedOverride,
                noiseRateOverride,
                referenceTimeOverride,
                reportJsonPath
        );
    }

    public static String resolveDemoPassword(Map<String, String> env) {
        String password = env == null ? null : env.get(ENV_DEMO_PASSWORD);
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException(
                    "环境变量 " + ENV_DEMO_PASSWORD + " 未设置或为空。严禁使用内置默认密码，"
                            + "请在当前终端先设置该环境变量后重试（PowerShell 示例：$env:REPAIR_SEED_DEMO_PASSWORD = '<你的演示密码>'）。");
        }
        try {
            InvitationService.validatePassword(password);
        } catch (RepairException ex) {
            throw new IllegalArgumentException("环境变量 " + ENV_DEMO_PASSWORD + " 不符合系统密码规则: " + ex.getMessage(), ex);
        }
        return password;
    }

    private static String firstNonBlank(String candidate, String fallback) {
        return (candidate != null && !candidate.isBlank()) ? candidate.strip() : fallback;
    }
}
