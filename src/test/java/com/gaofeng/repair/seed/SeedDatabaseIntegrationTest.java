package com.gaofeng.repair.seed;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.core.env.StandardEnvironment;
import org.yaml.snakeyaml.Yaml;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 端到端数据库集成测试：
 * - 当设置环境变量 REPAIR_SEED_DB_URL（指向已有合法 repair_* 库，如 repair_system / repair_seed）时，
 *   直接针对该库执行两次幂等写入与不变量校验（不要求 CREATE DATABASE / DROP 权限，且不删库）。
 * - 否则在 -Drepair.integration=true 模式下，创建隔离临时库 repair_test_<uuid> 验证完整流程并清理临时库。
 */
@EnabledIf("isDatabaseTestEnabled")
class SeedDatabaseIntegrationTest {

    private static final String TEST_DEMO_PASSWORD = "SeedIntegrationPass2026!";

    static boolean isDatabaseTestEnabled() {
        String seedUrl = System.getenv(SeedConfig.ENV_DB_URL);
        if (seedUrl != null && !seedUrl.isBlank()) {
            return true;
        }
        return "true".equalsIgnoreCase(System.getProperty("repair.integration"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void writesAndVerifiesFullSeedDatasetIdempotentlyInRepairDatabase() throws Exception {
        String seedUrl = System.getenv(SeedConfig.ENV_DB_URL);
        boolean useExistingRepairDb = seedUrl != null && !seedUrl.isBlank();

        String jdbcUrl;
        String user;
        String password;
        String host = null;
        String tempDatabase = null;
        Path storageRoot;
        Path storageDir;

        if (useExistingRepairDb) {
            jdbcUrl = seedUrl.strip();
            DatabaseIsolationGuard.validateTestTargetDatabase(jdbcUrl);
            user = System.getenv(SeedConfig.ENV_DB_USERNAME);
            password = System.getenv(SeedConfig.ENV_DB_PASSWORD);
            assertThat(user).as("环境变量 %s 未设置", SeedConfig.ENV_DB_USERNAME).isNotBlank();
            assertThat(password).as("环境变量 %s 未设置", SeedConfig.ENV_DB_PASSWORD).isNotNull();

            String runTag = "seed-it-" + UUID.randomUUID().toString().replace("-", "");
            storageRoot = Path.of("target/repair-test-files", runTag).toAbsolutePath().normalize();
            storageDir = storageRoot.resolve("seed-private");
        } else {
            Map<String, Object> config = Map.of();
            Path testConfiguration = Path.of("config/repair-test.yml");
            if (Files.exists(testConfiguration)) {
                try (var stream = Files.newInputStream(testConfiguration)) {
                    config = new Yaml().load(stream);
                }
            }
            Map<String, Object> spring = (Map<String, Object>) config.getOrDefault("spring", Map.of());
            Map<String, Object> source = new HashMap<>((Map<String, Object>) spring.getOrDefault("datasource", Map.of()));
            source.put("url", System.getenv().getOrDefault("REPAIR_TEST_DB_URL",
                    source.getOrDefault("url", "jdbc:mysql://localhost:3306/repair_test").toString()));
            source.put("username", System.getenv().getOrDefault("REPAIR_TEST_DB_USERNAME",
                    source.getOrDefault("username", "repair_test").toString()));
            source.put("password", System.getenv().getOrDefault("REPAIR_TEST_DB_PASSWORD",
                    source.getOrDefault("password", "").toString()));

            StandardEnvironment env = new StandardEnvironment();
            String baseUrl = env.resolveRequiredPlaceholders((String) source.get("url"));
            host = baseUrl.substring(0, baseUrl.indexOf('/', "jdbc:mysql://".length()));
            user = env.resolveRequiredPlaceholders((String) source.get("username"));
            password = env.resolveRequiredPlaceholders(String.valueOf(source.get("password")));

            tempDatabase = "repair_test_" + UUID.randomUUID().toString().replace("-", "");
            jdbcUrl = host + "/" + tempDatabase + "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&characterEncoding=utf8";
            storageRoot = Path.of("target/repair-test-files", tempDatabase).toAbsolutePath().normalize();
            storageDir = storageRoot.resolve("seed-private");
        }

        String demoPassword = System.getenv(SeedConfig.ENV_DEMO_PASSWORD);
        if (demoPassword == null || demoPassword.isBlank()) {
            demoPassword = TEST_DEMO_PASSWORD;
        }

        try {
            ReviewPolicy policy = ReviewPolicy.load(ReviewPolicy.defaultPolicyPath());
            SyntheticDataGenerator generator = new SyntheticDataGenerator(policy);
            SyntheticDataset dataset = generator.generate(policy.defaultSeed(), null, null, demoPassword);

            // 第一次导入 + 校验
            SeedDatabaseWriter.writeToDatabase(jdbcUrl, user, password, dataset, storageDir, true);
            SeedInvariantVerifier.VerificationReport firstReport;
            try (Connection verifyConn = DriverManager.getConnection(jdbcUrl, user, password)) {
                DatabaseIsolationGuard.verifyConnectedDatabase(verifyConn, true);
                SeedInvariantVerifier verifier = new SeedInvariantVerifier(policy);
                firstReport = verifier.verifyDatabase(verifyConn, storageDir, dataset.referenceTime());
            }

            assertThat(firstReport.allPassed()).as("首次导入数据库级校验失败: %s", firstReport.checks()).isTrue();
            assertThat(firstReport.tableCounts().get("repair_tickets")).isEqualTo(720);
            assertThat(firstReport.replayStats().agreementRate()).isBetween(0.87, 0.93);
            assertThat(firstReport.replayStats().undecidedTickets()).isPositive();

            // 相同种子第二次幂等重跑 + 校验（确认无 DROP/TRUNCATE 权限也可 100% 幂等重跑）
            SeedDatabaseWriter.writeToDatabase(jdbcUrl, user, password, dataset, storageDir, true);
            SeedInvariantVerifier.VerificationReport secondReport;
            try (Connection verifyConn = DriverManager.getConnection(jdbcUrl, user, password)) {
                DatabaseIsolationGuard.verifyConnectedDatabase(verifyConn, true);
                SeedInvariantVerifier verifier = new SeedInvariantVerifier(policy);
                secondReport = verifier.verifyDatabase(verifyConn, storageDir, dataset.referenceTime());
            }

            assertThat(secondReport.allPassed()).as("幂等重跑数据库级校验失败: %s", secondReport.checks()).isTrue();
            assertThat(secondReport.tableCounts()).isEqualTo(firstReport.tableCounts());
            assertThat(secondReport.dataDigest()).isEqualTo(firstReport.dataDigest());
        } finally {
            if (!useExistingRepairDb && tempDatabase != null && host != null) {
                try (Connection server = DriverManager.getConnection(
                        host + "/?connectionTimeZone=UTC&connectTimeout=3000&socketTimeout=10000", user, password)) {
                    server.createStatement().execute("DROP DATABASE IF EXISTS `" + tempDatabase + "`");
                }
            }
            if (Files.isDirectory(storageRoot)) {
                try (var walk = Files.walk(storageRoot)) {
                    for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(p);
                    }
                }
            }
        }
    }
}
