package com.gaofeng.repair.seed;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class SeedDatabaseWriterTest {

    @Test
    void clearBusinessTablesUsesDeleteAndAlterWithoutDropOrTruncateAndPreservesFlywayHistory() throws Exception {
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        when(conn.getCatalog()).thenReturn("repair_system");
        when(conn.getAutoCommit()).thenReturn(true);
        when(conn.createStatement()).thenReturn(stmt);

        SeedDatabaseWriter.clearBusinessTables(conn, false);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(stmt, atLeastOnce()).execute(sqlCaptor.capture());
        List<String> executed = sqlCaptor.getAllValues();

        assertThat(executed.get(0)).isEqualTo("SET FOREIGN_KEY_CHECKS = 0");
        assertThat(executed).contains("SET FOREIGN_KEY_CHECKS = 1");

        // 严禁出现 DROP 或 TRUNCATE，以适配无 DROP 权限的最小权限数据库账号
        for (String sql : executed) {
            String upper = sql.toUpperCase(Locale.ROOT);
            assertThat(upper).doesNotContain("DROP ");
            assertThat(upper).doesNotContain("TRUNCATE ");
            assertThat(upper).doesNotContain("FLYWAY_SCHEMA_HISTORY");
        }

        // 保留系统锁元数据表，不执行 DELETE FROM `repair_system_locks`
        assertThat(executed).noneMatch(s -> s.toLowerCase(Locale.ROOT).contains("delete from `repair_system_locks`"));

        // 核心业务表均通过 DELETE FROM 清空并重置 AUTO_INCREMENT
        assertThat(executed).contains(
                "DELETE FROM `repair_tickets`",
                "DELETE FROM `repair_assets`",
                "DELETE FROM `repair_categories`",
                "DELETE FROM `repair_stores`",
                "DELETE FROM `users`",
                "ALTER TABLE `repair_tickets` AUTO_INCREMENT = 1",
                "ALTER TABLE `repair_assets` AUTO_INCREMENT = 1",
                "ALTER TABLE `users` AUTO_INCREMENT = 1"
        );
    }

    @Test
    void clearBusinessTablesRestoresForeignKeyChecksWhenDeleteFails() throws Exception {
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        when(conn.getCatalog()).thenReturn("repair_system");
        when(conn.getAutoCommit()).thenReturn(true);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.execute("DELETE FROM `repair_tickets`")).thenThrow(new SQLException("simulated delete error"));

        assertThatThrownBy(() -> SeedDatabaseWriter.clearBusinessTables(conn, false))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("simulated delete error");

        verify(stmt).execute("SET FOREIGN_KEY_CHECKS = 0");
        verify(stmt).execute("SET FOREIGN_KEY_CHECKS = 1");
    }

    @Test
    void clearBusinessTablesHardRejectsNonRepairCatalogBeforeRunningAnySql() throws Exception {
        Connection conn = mock(Connection.class);
        when(conn.getCatalog()).thenReturn("other_db");

        assertThatThrownBy(() -> SeedDatabaseWriter.clearBusinessTables(conn, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("repair_");

        verify(conn, never()).createStatement();
    }
}
