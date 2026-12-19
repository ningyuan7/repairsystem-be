package com.gaofeng.repair.seed;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DatabaseIsolationGuardTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "jdbc:mysql://localhost:3306/repair_seed?connectionTimeZone=UTC&characterEncoding=utf8",
            "jdbc:mysql://localhost:3306/repair_system?connectionTimeZone=UTC",
            "jdbc:mysql://127.0.0.1:3306/repair_system",
            "jdbc:mysql://localhost:3306/repair_test_0123456789abcdef0123456789abcdef?connectionTimeZone=UTC",
            "jdbc:mysql://localhost:3306/repair_dev_01"
    })
    void cliGuardAllowsAnyValidRepairPrefixedDatabase(String jdbcUrl) {
        String db = DatabaseIsolationGuard.validateCliTargetDatabase(jdbcUrl);
        assertThat(db).startsWith("repair_");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "jdbc:mysql://localhost:3306/mysql",
            "jdbc:mysql://localhost:3306/prod_db",
            "jdbc:mysql://localhost:3306/other_db",
            "jdbc:mysql://localhost:3306/information_schema",
            "jdbc:mysql://localhost:3306/repair",
            "jdbc:mysql://localhost:3306/repair_",
            "jdbc:mysql://localhost:3306/REPAIR_SEED",
            "jdbc:mysql://localhost:3306/repair-system",
            "jdbc:mysql://localhost:3306/repair_system;DROP",
            "jdbc:mysql://localhost:3306/repair_system`",
            "jdbc:mysql://localhost:3306/",
            "jdbc:mysql://localhost:3306",
            "jdbc:postgresql://localhost:5432/repair_seed",
            ""
    })
    void cliGuardHardRejectsNonRepairAndInvalidDatabases(String jdbcUrl) {
        assertThatThrownBy(() -> DatabaseIsolationGuard.validateCliTargetDatabase(jdbcUrl))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("repair_");
    }

    @Test
    void testGuardPermitsValidRepairPrefixedDatabasesAndRejectsOthers() {
        String uuidDb = "jdbc:mysql://localhost:3306/repair_test_0123456789abcdef0123456789abcdef?connectionTimeZone=UTC";
        assertThat(DatabaseIsolationGuard.validateTestTargetDatabase(uuidDb))
                .isEqualTo("repair_test_0123456789abcdef0123456789abcdef");

        assertThat(DatabaseIsolationGuard.validateTestTargetDatabase("jdbc:mysql://localhost:3306/repair_system"))
                .isEqualTo("repair_system");

        assertThat(DatabaseIsolationGuard.validateTestTargetDatabase("jdbc:mysql://localhost:3306/repair_seed"))
                .isEqualTo("repair_seed");

        assertThatThrownBy(() -> DatabaseIsolationGuard.validateTestTargetDatabase(
                "jdbc:mysql://localhost:3306/prod_db"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DatabaseIsolationGuard.validateTestTargetDatabase(
                "jdbc:mysql://localhost:3306/mysql"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void verifyConnectedDatabaseAllowsRepairPrefixedCatalogsAndRejectsOthers() throws Exception {
        Connection badConn = mock(Connection.class);
        when(badConn.getCatalog()).thenReturn("prod_db");
        assertThatThrownBy(() -> DatabaseIsolationGuard.verifyConnectedDatabase(badConn, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("repair_");

        Connection mysqlConn = mock(Connection.class);
        when(mysqlConn.getCatalog()).thenReturn("mysql");
        assertThatThrownBy(() -> DatabaseIsolationGuard.verifyConnectedDatabase(mysqlConn, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("repair_");

        Connection repairSeedConn = mock(Connection.class);
        when(repairSeedConn.getCatalog()).thenReturn("repair_seed");
        DatabaseIsolationGuard.verifyConnectedDatabase(repairSeedConn, false);

        Connection repairSystemConn = mock(Connection.class);
        when(repairSystemConn.getCatalog()).thenReturn("repair_system");
        DatabaseIsolationGuard.verifyConnectedDatabase(repairSystemConn, false);
    }
}
