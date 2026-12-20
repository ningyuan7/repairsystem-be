package com.gaofeng.repair.seed;

import com.gaofeng.repair.seed.SyntheticDataset.*;
import org.flywaydb.core.Flyway;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class SeedDatabaseWriter {

    private SeedDatabaseWriter() {}

    public static void writeToDatabase(String jdbcUrl, String username, String password,
                                       SyntheticDataset dataset, Path storageDir, boolean allowTestDatabase)
            throws SQLException, IOException {
        String targetDb = allowTestDatabase
                ? DatabaseIsolationGuard.validateTestTargetDatabase(jdbcUrl)
                : DatabaseIsolationGuard.validateCliTargetDatabase(jdbcUrl);
        String serverPrefix = DatabaseIsolationGuard.extractServerPrefix(jdbcUrl);

        // 1. 优先直接连接已存在的目标库（避免无 CREATE DATABASE 权限账号报 ERROR 1044）；
        //    仅在目标库尚不存在且直连失败时尝试按需建库（绝不执行 DROP DATABASE）
        boolean targetExists = false;
        SQLException directConnectError = null;
        try (Connection probe = DriverManager.getConnection(jdbcUrl, username, password)) {
            DatabaseIsolationGuard.verifyConnectedDatabase(probe, allowTestDatabase);
            targetExists = true;
        } catch (SQLException ex) {
            directConnectError = ex;
        }

        if (!targetExists) {
            try (Connection serverConn = DriverManager.getConnection(
                    serverPrefix + "/?connectionTimeZone=UTC&connectTimeout=5000&socketTimeout=30000", username, password);
                 Statement stmt = serverConn.createStatement()) {
                stmt.execute("CREATE DATABASE IF NOT EXISTS `" + targetDb + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            } catch (SQLException createEx) {
                throw new SQLException("无法访问或创建目标库 '" + targetDb
                        + "'（请确认目标库已存在且账号具备该库 DML/ALTER 权限，或具备建库权限）：直连错误="
                        + (directConnectError == null ? "none" : directConnectError.getMessage())
                        + "；建库错误=" + createEx.getMessage(), createEx);
            }
        }

        // 2. 复用现有 Flyway V001-V011 迁移校验/初始化表结构（严禁 flyway.clean()，零 DROP 权限要求、零新增迁移）
        Flyway flyway = Flyway.configure()
                .dataSource(jdbcUrl, username, password)
                .locations("classpath:db/repair/migration")
                .cleanDisabled(true)
                .validateOnMigrate(true)
                .load();
        flyway.migrate();

        // 3. 连接目标库执行二次库名强校验：先以无 DROP/TRUNCATE 方式幂等清空业务表，再按外键顺序事务写入全部数据
        try (Connection conn = DriverManager.getConnection(jdbcUrl, username, password)) {
            DatabaseIsolationGuard.verifyConnectedDatabase(conn, allowTestDatabase);
            try (Statement st = conn.createStatement()) {
                st.execute("SET time_zone = '+00:00'");
            }
            clearBusinessTables(conn, allowTestDatabase);
            conn.setAutoCommit(false);
            try {
                insertStores(conn, dataset.stores());
                insertUsers(conn, dataset.users());
                insertMembers(conn, dataset.members());
                insertMemberStores(conn, dataset.memberStores());
                insertCategories(conn, dataset.categories());

                // 先插入全部资产（含替换新设施；source_purchase_item_id 与 replaced_by_asset_id 暂置 NULL，
                // 避免后续工单引用替换新设施时触发 repair_tickets.asset_id 外键缺失）
                insertAssets(conn, dataset.assets(), false);

                // 插入工单（replacement_asset_id 暂置 NULL）
                insertTickets(conn, dataset.tickets());
                insertActiveAssets(conn, dataset.activeAssets());
                insertTicketEvents(conn, dataset.ticketEvents());

                // 插入采购单与明细
                insertPurchaseOrders(conn, dataset.purchaseOrders());
                insertPurchaseItems(conn, dataset.purchaseItems());

                // 回填替换新设施的 source_purchase_item_id、旧设施 replaced_by_asset_id 与工单 replacement_asset_id
                updateAssetPurchaseSources(conn, dataset.assets());
                updateReplacedAssets(conn, dataset.assets());
                updateTicketReplacementAssets(conn, dataset.tickets());

                // 插入收货、费用确认、附件元数据、SLA 标记与通知
                insertMaterialReceipts(conn, dataset.materialReceipts());
                insertMaterialReceiptItems(conn, dataset.materialReceiptItems());
                insertCostConfirmations(conn, dataset.costConfirmations());
                insertAttachments(conn, dataset.attachments());
                insertSlaMarks(conn, dataset.slaMarks());
                insertNotifications(conn, dataset.notifications());

                conn.commit();
            } catch (Exception ex) {
                conn.rollback();
                throw ex;
            }
        }

        // 4. 清理并写出最小合法 JPG 到被 .gitignore 忽略的私有附件目录
        writeAttachmentFiles(storageDir, dataset.attachments());
    }

    private static final List<String> BUSINESS_TABLES_DELETE_ORDER = List.of(
            "repair_delivery_jobs",
            "repair_notifications",
            "repair_sla_marks",
            "repair_ocr_jobs",
            "repair_cost_confirmations",
            "repair_attachments",
            "repair_material_receipt_items",
            "repair_material_receipts",
            "repair_purchase_items",
            "repair_purchase_orders",
            "repair_active_assets",
            "repair_ticket_events",
            "repair_tickets",
            "repair_assets",
            "repair_categories",
            "repair_idempotency_records",
            "repair_audit_logs",
            "repair_invitations",
            "repair_login_sessions",
            "login_logs",
            "repair_member_stores",
            "repair_members",
            "repair_stores",
            "users",
            "repair_cdc_heartbeat"
    );

    private static final List<String> AUTO_INCREMENT_TABLES = List.of(
            "repair_delivery_jobs",
            "repair_notifications",
            "repair_sla_marks",
            "repair_material_receipts",
            "repair_purchase_items",
            "repair_purchase_orders",
            "repair_ticket_events",
            "repair_tickets",
            "repair_assets",
            "repair_categories",
            "repair_idempotency_records",
            "repair_audit_logs",
            "login_logs",
            "repair_stores",
            "users"
    );

    /**
     * 幂等清空全部业务表数据并重置自增序列：
     * 保留表结构、flyway_schema_history 与 repair_system_locks，
     * 严禁使用 DROP / TRUNCATE，仅依赖 DELETE 与 ALTER 权限，确保最小权限账号可 100% 幂等重跑。
     */
    static void clearBusinessTables(Connection conn, boolean allowTestDatabase) throws SQLException {
        DatabaseIsolationGuard.verifyConnectedDatabase(conn, allowTestDatabase);
        boolean previousAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("SET FOREIGN_KEY_CHECKS = 0");
            try {
                for (String table : BUSINESS_TABLES_DELETE_ORDER) {
                    stmt.execute("DELETE FROM `" + table + "`");
                }
                stmt.execute("INSERT IGNORE INTO `repair_system_locks`(`lock_name`) VALUES ('hq-role-management')");
                conn.commit();
            } catch (SQLException ex) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    ex.addSuppressed(rollbackEx);
                }
                throw ex;
            } finally {
                stmt.execute("SET FOREIGN_KEY_CHECKS = 1");
            }
            for (String table : AUTO_INCREMENT_TABLES) {
                stmt.execute("ALTER TABLE `" + table + "` AUTO_INCREMENT = 1");
            }
        } finally {
            conn.setAutoCommit(previousAutoCommit);
        }
    }

    private static void writeAttachmentFiles(Path storageDir, List<AttachmentRow> attachments) throws IOException {
        Path normalized = storageDir.toAbsolutePath().normalize();
        Files.createDirectories(normalized);
        try (var stream = Files.list(normalized)) {
            for (Path existing : stream.toList()) {
                if (Files.isRegularFile(existing) && existing.getFileName().toString().matches("[a-f0-9-]{36}\\.jpg")) {
                    Files.deleteIfExists(existing);
                }
            }
        }
        for (AttachmentRow att : attachments) {
            if (!att.objectKey().matches("[a-f0-9-]{36}\\.jpg")) {
                throw new IllegalStateException("非法附件 objectKey: " + att.objectKey());
            }
            Path target = normalized.resolve(att.objectKey()).normalize();
            if (!target.getParent().equals(normalized)) {
                throw new IllegalStateException("附件路径逃逸: " + target);
            }
            Files.write(target, att.jpegBytes(), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        }
    }

    private static void insertStores(Connection conn, List<StoreRow> rows) throws SQLException {
        String sql = "INSERT INTO repair_stores(id,code,name,region,address,status,version,created_at,updated_at) VALUES(?,?,?,?,?,?,0,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (StoreRow r : rows) {
                ps.setLong(1, r.id());
                ps.setString(2, r.code());
                ps.setString(3, r.name());
                ps.setString(4, r.region());
                ps.setString(5, r.address());
                ps.setString(6, r.status());
                ps.setTimestamp(7, ts(r.createdAt()));
                ps.setTimestamp(8, ts(r.createdAt()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertUsers(Connection conn, List<UserRow> rows) throws SQLException {
        String sql = "INSERT INTO users(id,phone,email,password_hash,nickname,avatar,tags_json,created_at,updated_at) VALUES(?,?,?,?,?,'','[]',?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (UserRow r : rows) {
                ps.setLong(1, r.id());
                ps.setString(2, r.phone());
                ps.setString(3, r.email());
                ps.setString(4, r.passwordHash());
                ps.setString(5, r.nickname());
                ps.setTimestamp(6, ts(r.createdAt()));
                ps.setTimestamp(7, ts(r.createdAt()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertMembers(Connection conn, List<MemberRow> rows) throws SQLException {
        String sql = "INSERT INTO repair_members(user_id,role,status,display_name,contact_phone,version,auth_version,created_at,updated_at) VALUES(?,?,?,?,?,0,0,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (MemberRow r : rows) {
                ps.setLong(1, r.userId());
                ps.setString(2, r.role());
                ps.setString(3, r.status());
                ps.setString(4, r.displayName());
                ps.setString(5, r.contactPhone());
                ps.setTimestamp(6, ts(r.createdAt()));
                ps.setTimestamp(7, ts(r.createdAt()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertMemberStores(Connection conn, List<MemberStoreRow> rows) throws SQLException {
        String sql = "INSERT INTO repair_member_stores(user_id,store_id) VALUES(?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (MemberStoreRow r : rows) {
                ps.setLong(1, r.userId());
                ps.setLong(2, r.storeId());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertCategories(Connection conn, List<CategoryRow> rows) throws SQLException {
        // 业务表清空后全量显式插入（含 id=1 的 STORE_REPORTED_INTERNAL 及全部标准分类）
        String sql = "INSERT INTO repair_categories(id,code,name,status,version,created_at,updated_at) VALUES(?,?,?,?,0,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (CategoryRow r : rows) {
                ps.setLong(1, r.id());
                ps.setString(2, r.code());
                ps.setString(3, r.name());
                ps.setString(4, r.status());
                ps.setTimestamp(5, ts(r.createdAt()));
                ps.setTimestamp(6, ts(r.createdAt()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertAssets(Connection conn, List<AssetRow> rows, boolean includePurchaseSource) throws SQLException {
        if (rows.isEmpty()) return;
        String sql = "INSERT INTO repair_assets(id,store_id,asset_code,name,zone,brand,model,serial_number,lifecycle,health_status,"
                + "source_purchase_item_id,replaced_by_asset_id,version,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,NULL,0,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (AssetRow r : rows) {
                ps.setLong(1, r.id());
                ps.setLong(2, r.storeId());
                ps.setString(3, r.assetCode());
                ps.setString(4, r.name());
                ps.setString(5, r.zone());
                ps.setString(6, r.brand());
                ps.setString(7, r.model());
                ps.setString(8, r.serialNumber());
                ps.setString(9, r.lifecycle());
                ps.setString(10, r.healthStatus());
                if (includePurchaseSource && r.sourcePurchaseItemId() != null) {
                    ps.setLong(11, r.sourcePurchaseItemId());
                } else {
                    ps.setNull(11, Types.BIGINT);
                }
                ps.setTimestamp(12, ts(r.createdAt()));
                ps.setTimestamp(13, ts(r.updatedAt()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void updateAssetPurchaseSources(Connection conn, List<AssetRow> rows) throws SQLException {
        List<AssetRow> sourced = new ArrayList<>();
        for (AssetRow r : rows) {
            if (r.sourcePurchaseItemId() != null) sourced.add(r);
        }
        if (sourced.isEmpty()) return;
        String sql = "UPDATE repair_assets SET source_purchase_item_id=? WHERE id=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (AssetRow r : sourced) {
                ps.setLong(1, r.sourcePurchaseItemId());
                ps.setLong(2, r.id());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void updateReplacedAssets(Connection conn, List<AssetRow> rows) throws SQLException {
        List<AssetRow> replaced = new ArrayList<>();
        for (AssetRow r : rows) {
            if (r.replacedByAssetId() != null) replaced.add(r);
        }
        if (replaced.isEmpty()) return;
        String sql = "UPDATE repair_assets SET replaced_by_asset_id=? WHERE id=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (AssetRow r : replaced) {
                ps.setLong(1, r.replacedByAssetId());
                ps.setLong(2, r.id());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertTickets(Connection conn, List<TicketRow> rows) throws SQLException {
        String sql = "INSERT INTO repair_tickets(id,ticket_no,store_id,reporter_id,asset_id,replacement_asset_id,"
                + "category_id,reported_category,title,description,facility_snapshot,contact_name,contact_phone,"
                + "priority,status,resolution_plan,procurement_required,assignee_id,assigned_at,accepted_at,"
                + "first_started_at,completed_repair_at,submitted_for_acceptance_at,completed_at,submitted_at,version) "
                + "VALUES(?,?,?,?,?,NULL,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (TicketRow r : rows) {
                ps.setLong(1, r.id());
                ps.setString(2, r.ticketNo());
                ps.setLong(3, r.storeId());
                ps.setLong(4, r.reporterId());
                setNullableLong(ps, 5, r.assetId());
                ps.setLong(6, r.categoryId());
                ps.setString(7, r.reportedCategory());
                ps.setString(8, r.title());
                ps.setString(9, r.description());
                ps.setString(10, r.facilitySnapshot());
                ps.setString(11, r.contactName());
                ps.setString(12, r.contactPhone());
                ps.setString(13, r.priority());
                ps.setString(14, r.status().name());
                ps.setString(15, r.resolutionPlan());
                ps.setBoolean(16, r.procurementRequired());
                setNullableLong(ps, 17, r.assigneeId());
                ps.setTimestamp(18, ts(r.assignedAt()));
                ps.setTimestamp(19, ts(r.acceptedAt()));
                ps.setTimestamp(20, ts(r.firstStartedAt()));
                ps.setTimestamp(21, ts(r.completedRepairAt()));
                ps.setTimestamp(22, ts(r.submittedForAcceptanceAt()));
                ps.setTimestamp(23, ts(r.completedAt()));
                ps.setTimestamp(24, ts(r.submittedAt()));
                ps.setInt(25, r.version());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void updateTicketReplacementAssets(Connection conn, List<TicketRow> rows) throws SQLException {
        List<TicketRow> replaced = rows.stream().filter(t -> t.replacementAssetId() != null).toList();
        if (replaced.isEmpty()) return;
        String sql = "UPDATE repair_tickets SET replacement_asset_id=? WHERE id=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (TicketRow r : replaced) {
                ps.setLong(1, r.replacementAssetId());
                ps.setLong(2, r.id());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertActiveAssets(Connection conn, List<ActiveAssetRow> rows) throws SQLException {
        if (rows.isEmpty()) return;
        String sql = "INSERT INTO repair_active_assets(asset_id,ticket_id) VALUES(?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (ActiveAssetRow r : rows) {
                ps.setLong(1, r.assetId());
                ps.setLong(2, r.ticketId());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertTicketEvents(Connection conn, List<TicketEventRow> rows) throws SQLException {
        String sql = "INSERT INTO repair_ticket_events(id,ticket_id,ticket_version,action,from_status,to_status,"
                + "actor_id,actor_role,visibility,note,payload,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int batch = 0;
            for (TicketEventRow r : rows) {
                ps.setLong(1, r.id());
                ps.setLong(2, r.ticketId());
                ps.setInt(3, r.ticketVersion());
                ps.setString(4, r.action());
                ps.setString(5, r.fromStatus());
                ps.setString(6, r.toStatus());
                ps.setLong(7, r.actorId());
                ps.setString(8, r.actorRole());
                ps.setString(9, r.visibility());
                ps.setString(10, r.note());
                ps.setString(11, r.payload());
                ps.setTimestamp(12, ts(r.createdAt()));
                ps.addBatch();
                if (++batch % 500 == 0) ps.executeBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertPurchaseOrders(Connection conn, List<PurchaseOrderRow> rows) throws SQLException {
        if (rows.isEmpty()) return;
        String sql = "INSERT INTO repair_purchase_orders(id,ticket_id,status,order_number,supplier,ordered_at,currency,"
                + "adjustment_amount,confirmed_total,received_at,version,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (PurchaseOrderRow r : rows) {
                ps.setLong(1, r.id());
                ps.setLong(2, r.ticketId());
                ps.setString(3, r.status().name());
                ps.setString(4, r.orderNumber());
                ps.setString(5, r.supplier());
                ps.setTimestamp(6, ts(r.orderedAt()));
                ps.setString(7, r.currency());
                ps.setBigDecimal(8, r.adjustmentAmount());
                ps.setBigDecimal(9, r.confirmedTotal());
                ps.setTimestamp(10, ts(r.receivedAt()));
                ps.setInt(11, r.version());
                ps.setTimestamp(12, ts(r.createdAt()));
                ps.setTimestamp(13, ts(r.updatedAt()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertPurchaseItems(Connection conn, List<PurchaseItemRow> rows) throws SQLException {
        if (rows.isEmpty()) return;
        String sql = "INSERT INTO repair_purchase_items(id,purchase_order_id,purpose,name,brand,model,quantity,"
                + "unit_price,received_quantity,spec_confirmed,spec_confirmed_by,spec_confirmed_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (PurchaseItemRow r : rows) {
                ps.setLong(1, r.id());
                ps.setLong(2, r.purchaseOrderId());
                ps.setString(3, r.purpose());
                ps.setString(4, r.name());
                ps.setString(5, r.brand());
                ps.setString(6, r.model());
                ps.setInt(7, r.quantity());
                ps.setBigDecimal(8, r.unitPrice());
                ps.setInt(9, r.receivedQuantity());
                ps.setBoolean(10, r.specConfirmed());
                setNullableLong(ps, 11, r.specConfirmedBy());
                ps.setTimestamp(12, ts(r.specConfirmedAt()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertMaterialReceipts(Connection conn, List<MaterialReceiptRow> rows) throws SQLException {
        if (rows.isEmpty()) return;
        String sql = "INSERT INTO repair_material_receipts(id,purchase_order_id,receiver_id,received_at,note,request_key,event_id,created_at) VALUES(?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (MaterialReceiptRow r : rows) {
                ps.setLong(1, r.id());
                ps.setLong(2, r.purchaseOrderId());
                ps.setLong(3, r.receiverId());
                ps.setTimestamp(4, ts(r.receivedAt()));
                ps.setString(5, r.note());
                ps.setString(6, r.requestKey());
                setNullableLong(ps, 7, r.eventId());
                ps.setTimestamp(8, ts(r.createdAt()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertMaterialReceiptItems(Connection conn, List<MaterialReceiptItemRow> rows) throws SQLException {
        if (rows.isEmpty()) return;
        String sql = "INSERT INTO repair_material_receipt_items(receipt_id,purchase_item_id,quantity) VALUES(?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (MaterialReceiptItemRow r : rows) {
                ps.setLong(1, r.receiptId());
                ps.setLong(2, r.purchaseItemId());
                ps.setInt(3, r.quantity());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertCostConfirmations(Connection conn, List<CostConfirmationRow> rows) throws SQLException {
        if (rows.isEmpty()) return;
        String sql = "INSERT INTO repair_cost_confirmations(ticket_id,labor_amount,other_amount,note,confirmed_by,confirmed_at,version) VALUES(?,?,?,?,?,?,0)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (CostConfirmationRow r : rows) {
                ps.setLong(1, r.ticketId());
                ps.setBigDecimal(2, r.laborAmount());
                ps.setBigDecimal(3, r.otherAmount());
                ps.setString(4, r.note());
                ps.setLong(5, r.confirmedBy());
                ps.setTimestamp(6, ts(r.confirmedAt()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertAttachments(Connection conn, List<AttachmentRow> rows) throws SQLException {
        if (rows.isEmpty()) return;
        String sql = "INSERT INTO repair_attachments(id,uploader_id,store_id,ticket_id,purchase_order_id,purpose,"
                + "storage_backend,object_key,content_type,size,sha256,status,expires_at,bound_event_id,created_at) "
                + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (AttachmentRow r : rows) {
                ps.setString(1, r.id());
                ps.setLong(2, r.uploaderId());
                setNullableLong(ps, 3, r.storeId());
                setNullableLong(ps, 4, r.ticketId());
                setNullableLong(ps, 5, r.purchaseOrderId());
                ps.setString(6, r.purpose());
                ps.setString(7, r.storageBackend());
                ps.setString(8, r.objectKey());
                ps.setString(9, r.contentType());
                ps.setInt(10, r.size());
                ps.setString(11, r.sha256());
                ps.setString(12, r.status());
                ps.setTimestamp(13, ts(r.expiresAt()));
                setNullableLong(ps, 14, r.boundEventId());
                ps.setTimestamp(15, ts(r.createdAt()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertSlaMarks(Connection conn, List<SlaMarkRow> rows) throws SQLException {
        if (rows.isEmpty()) return;
        String sql = "INSERT INTO repair_sla_marks(id,ticket_id,kind,cycle_key,due_at,notified_at) VALUES(?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (SlaMarkRow r : rows) {
                ps.setLong(1, r.id());
                ps.setLong(2, r.ticketId());
                ps.setString(3, r.kind());
                ps.setString(4, r.cycleKey());
                ps.setTimestamp(5, ts(r.dueAt()));
                ps.setTimestamp(6, ts(r.notifiedAt()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void insertNotifications(Connection conn, List<NotificationRow> rows) throws SQLException {
        if (rows.isEmpty()) return;
        String sql = "INSERT INTO repair_notifications(id,recipient_id,event_id,type,message,ticket_id,is_read,read_at,created_at) VALUES(?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int batch = 0;
            for (NotificationRow r : rows) {
                ps.setLong(1, r.id());
                ps.setLong(2, r.recipientId());
                ps.setLong(3, r.eventId());
                ps.setString(4, r.type());
                ps.setString(5, r.message());
                ps.setLong(6, r.ticketId());
                ps.setBoolean(7, r.isRead());
                ps.setTimestamp(8, ts(r.readAt()));
                ps.setTimestamp(9, ts(r.createdAt()));
                ps.addBatch();
                if (++batch % 500 == 0) ps.executeBatch();
            }
            ps.executeBatch();
        }
    }

    private static Timestamp ts(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static void setNullableLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) ps.setNull(index, Types.BIGINT);
        else ps.setLong(index, value);
    }
}
