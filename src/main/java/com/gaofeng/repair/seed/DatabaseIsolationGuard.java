package com.gaofeng.repair.seed;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.regex.Pattern;

public final class DatabaseIsolationGuard {

    public static final String ALLOWED_SEED_DATABASE = "repair_seed";
    public static final String ALLOWED_DATABASE_PREFIX = "repair_";
    private static final String JDBC_MYSQL_PREFIX = "jdbc:mysql://";
    private static final Pattern ALLOWED_REPAIR_DB_PATTERN = Pattern.compile("^repair_[a-z0-9_]{1,57}$");

    private DatabaseIsolationGuard() {}

    public static String extractDatabaseName(String jdbcUrl) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            throw new IllegalArgumentException("数据库 URL 不能为空；仅允许连接合法的 repair_* 目标库（如 repair_seed、repair_system、repair_test_*）");
        }
        String trimmed = jdbcUrl.strip();
        if (!trimmed.startsWith(JDBC_MYSQL_PREFIX)) {
            throw new IllegalArgumentException("仅支持 MySQL JDBC URL 且目标库必须匹配 repair_*，当前: " + sanitizeUrl(trimmed));
        }
        int slashIndex = trimmed.indexOf('/', JDBC_MYSQL_PREFIX.length());
        if (slashIndex < 0 || slashIndex == trimmed.length() - 1) {
            throw new IllegalArgumentException("JDBC URL 必须明确指定 repair_* 目标库");
        }
        int queryIndex = trimmed.indexOf('?', slashIndex + 1);
        String dbName = queryIndex < 0 ? trimmed.substring(slashIndex + 1) : trimmed.substring(slashIndex + 1, queryIndex);
        if (dbName.isBlank() || dbName.contains("/")) {
            throw new IllegalArgumentException("JDBC URL 中的数据库名非法；仅允许连接合法的 repair_* 目标库");
        }
        return dbName;
    }

    public static String extractServerPrefix(String jdbcUrl) {
        extractDatabaseName(jdbcUrl);
        String trimmed = jdbcUrl.strip();
        int slashIndex = trimmed.indexOf('/', JDBC_MYSQL_PREFIX.length());
        return trimmed.substring(0, slashIndex);
    }

    public static boolean isAllowedRepairDatabaseName(String dbName) {
        return dbName != null && ALLOWED_REPAIR_DB_PATTERN.matcher(dbName).matches();
    }

    public static String validateCliTargetDatabase(String jdbcUrl) {
        String dbName = extractDatabaseName(jdbcUrl);
        if (!isAllowedRepairDatabaseName(dbName)) {
            throw new IllegalArgumentException(
                    "目标库隔离硬拦截：合成数据生成器仅允许操作合法的 repair_* 库（如 repair_seed、repair_system、repair_test_*），"
                            + "严禁写入其他库（检测到目标库: '" + dbName + "'）");
        }
        return dbName;
    }

    static String validateTestTargetDatabase(String jdbcUrl) {
        String dbName = extractDatabaseName(jdbcUrl);
        if (!isAllowedRepairDatabaseName(dbName)) {
            throw new IllegalArgumentException(
                    "集成测试隔离硬拦截：测试模式仅允许操作合法的 repair_* 库（如 repair_test_*、repair_system、repair_seed），"
                            + "检测到目标库: '" + dbName + "'");
        }
        return dbName;
    }

    public static void verifyConnectedDatabase(Connection connection, boolean allowTestDatabase) throws SQLException {
        String catalog = connection.getCatalog();
        if (catalog == null || catalog.isBlank()) {
            try (Statement stmt = connection.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT DATABASE()")) {
                if (rs.next()) {
                    catalog = rs.getString(1);
                }
            }
        }
        if (!isAllowedRepairDatabaseName(catalog)) {
            throw new IllegalStateException(
                    "目标库会话二次校验失败：仅允许连接合法的 repair_* 库，检测到当前会话库为 '"
                            + catalog + "'，已硬中断写入");
        }
    }

    private static String sanitizeUrl(String url) {
        int queryIdx = url.indexOf('?');
        return queryIdx < 0 ? url : url.substring(0, queryIdx);
    }
}
