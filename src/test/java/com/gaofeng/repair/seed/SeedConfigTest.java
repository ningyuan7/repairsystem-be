package com.gaofeng.repair.seed;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SeedConfigTest {

    @Test
    void rejectsMissingOrBlankDemoPasswordWithClearHint() {
        assertThatThrownBy(() -> SeedConfig.resolveDemoPassword(Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("REPAIR_SEED_DEMO_PASSWORD");

        assertThatThrownBy(() -> SeedConfig.resolveDemoPassword(Map.of("REPAIR_SEED_DEMO_PASSWORD", "   ")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("REPAIR_SEED_DEMO_PASSWORD");
    }

    @Test
    void rejectsWeakDemoPassword() {
        assertThatThrownBy(() -> SeedConfig.resolveDemoPassword(Map.of("REPAIR_SEED_DEMO_PASSWORD", "12345")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parsesValidSeedCommandAndCliOverridesWithoutHardcodedPassword() {
        Map<String, String> env = new HashMap<>();
        env.put("REPAIR_SEED_DEMO_PASSWORD", "UnitTestPass2026!");
        env.put("REPAIR_SEED_DB_URL", "jdbc:mysql://localhost:3306/repair_seed?connectionTimeZone=UTC");
        env.put("REPAIR_SEED_DB_USERNAME", "seed_user");
        env.put("REPAIR_SEED_DB_PASSWORD", "env_only_secret");

        SeedConfig config = SeedConfig.parse(
                new String[]{"seed", "--seed=20261217", "--noise-rate=0.05", "--storage-dir=target/test-seed-files"},
                env
        );

        assertThat(config.command()).isEqualTo("seed");
        assertThat(config.demoPassword()).isEqualTo("UnitTestPass2026!");
        assertThat(config.seedOverride()).isEqualTo(20261217L);
        assertThat(config.noiseRateOverride()).isEqualTo(0.05);
        assertThat(config.storageDir().toString()).contains("test-seed-files");
    }

    @Test
    void acceptsRepairSystemUrlWithinRepairNamespace() {
        Map<String, String> env = Map.of(
                "REPAIR_SEED_DEMO_PASSWORD", "UnitTestPass2026!",
                "REPAIR_SEED_DB_URL", "jdbc:mysql://localhost:3306/repair_system?connectionTimeZone=UTC",
                "REPAIR_SEED_DB_USERNAME", "repair",
                "REPAIR_SEED_DB_PASSWORD", "env_only_secret"
        );

        SeedConfig config = SeedConfig.parse(new String[]{"seed"}, env);
        assertThat(config.jdbcUrl()).contains("/repair_system");
        assertThat(DatabaseIsolationGuard.extractDatabaseName(config.jdbcUrl())).isEqualTo("repair_system");
    }

    @Test
    void verifyCommandDoesNotRequireDemoPassword() {
        Map<String, String> env = Map.of(
                "REPAIR_SEED_DB_URL", "jdbc:mysql://localhost:3306/repair_system",
                "REPAIR_SEED_DB_USERNAME", "seed_user",
                "REPAIR_SEED_DB_PASSWORD", "env_only_secret"
        );

        SeedConfig config = SeedConfig.parse(new String[]{"verify"}, env);
        assertThat(config.command()).isEqualTo("verify");
        assertThat(config.demoPassword()).isNull();
    }

    @Test
    void parseHardRejectsNonRepairDatabaseUrl() {
        Map<String, String> env = Map.of(
                "REPAIR_SEED_DEMO_PASSWORD", "UnitTestPass2026!",
                "REPAIR_SEED_DB_URL", "jdbc:mysql://localhost:3306/prod_db",
                "REPAIR_SEED_DB_USERNAME", "repair",
                "REPAIR_SEED_DB_PASSWORD", "secret"
        );

        assertThatThrownBy(() -> SeedConfig.parse(new String[]{"seed"}, env))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("repair_");
    }
}
