CREATE TABLE repair_after_sales_orders (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 type VARCHAR(16) NOT NULL,
 source_ticket_id BIGINT UNSIGNED NOT NULL,
 source_purchase_order_id BIGINT UNSIGNED,
 source_asset_id BIGINT UNSIGNED,
 status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
 in_warranty BOOLEAN NOT NULL DEFAULT FALSE,
 reason VARCHAR(500) NOT NULL DEFAULT '',
 reject_reason VARCHAR(500),
 close_note VARCHAR(500),
 created_by BIGINT UNSIGNED NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 closed_at DATETIME(3),
 version INT UNSIGNED NOT NULL DEFAULT 0,
 INDEX idx_after_sales_ticket(source_ticket_id, status),
 INDEX idx_after_sales_po(source_purchase_order_id, status),
 CHECK(type IN ('REPAIR', 'EXCHANGE', 'RETURN')),
 CHECK(status IN ('OPEN', 'REVIEWING', 'APPROVED', 'REJECTED', 'IN_PROGRESS', 'CLOSED')),
 FOREIGN KEY(source_ticket_id) REFERENCES repair_tickets(id),
 FOREIGN KEY(source_purchase_order_id) REFERENCES repair_purchase_orders(id),
 FOREIGN KEY(source_asset_id) REFERENCES repair_assets(id),
 FOREIGN KEY(created_by) REFERENCES repair_members(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE repair_after_sales_items (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 order_id BIGINT UNSIGNED NOT NULL,
 purchase_item_id BIGINT UNSIGNED,
 asset_id BIGINT UNSIGNED,
 qty INT NOT NULL DEFAULT 1,
 disposition VARCHAR(32) NOT NULL DEFAULT 'RETURN',
 active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN disposition <> 'CLOSED' THEN 1 ELSE NULL END) STORED,
 UNIQUE(purchase_item_id, active_slot),
 CHECK(qty >= 1),
 INDEX idx_after_sales_items_order(order_id),
 FOREIGN KEY(order_id) REFERENCES repair_after_sales_orders(id),
 FOREIGN KEY(purchase_item_id) REFERENCES repair_purchase_items(id),
 FOREIGN KEY(asset_id) REFERENCES repair_assets(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE repair_warranty_policies (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 category_code VARCHAR(64) NOT NULL,
 parts_days INT NOT NULL,
 labor_days INT NOT NULL,
 effective_from DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE(category_code, effective_from),
 CHECK(parts_days >= 0),
 CHECK(labor_days >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE repair_cost_reversals (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 original_ticket_id BIGINT UNSIGNED NOT NULL,
 original_purchase_order_id BIGINT UNSIGNED,
 cost_type VARCHAR(16) NOT NULL,
 after_sales_order_id BIGINT UNSIGNED NOT NULL,
 amount DECIMAL(14,2) NOT NULL,
 reason VARCHAR(500) NOT NULL DEFAULT '',
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE(after_sales_order_id, cost_type),
 INDEX idx_cost_reversal_ticket(original_ticket_id),
 INDEX idx_cost_reversal_po(original_purchase_order_id),
 CHECK(cost_type IN ('PURCHASE', 'LABOR')),
 CHECK(amount <= 0),
 FOREIGN KEY(original_ticket_id) REFERENCES repair_tickets(id),
 FOREIGN KEY(original_purchase_order_id) REFERENCES repair_purchase_orders(id),
 FOREIGN KEY(after_sales_order_id) REFERENCES repair_after_sales_orders(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE repair_asset_reversals (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 asset_id BIGINT UNSIGNED NOT NULL,
 from_state VARCHAR(32) NOT NULL,
 to_state VARCHAR(32) NOT NULL,
 after_sales_order_id BIGINT UNSIGNED NOT NULL,
 reason VARCHAR(500) NOT NULL DEFAULT '',
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE(after_sales_order_id, asset_id),
 INDEX idx_asset_reversal_asset(asset_id),
 FOREIGN KEY(asset_id) REFERENCES repair_assets(id),
 FOREIGN KEY(after_sales_order_id) REFERENCES repair_after_sales_orders(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE repair_outbox_events (
 id CHAR(36) PRIMARY KEY,
 aggregate_type VARCHAR(64) NOT NULL,
 aggregate_id VARCHAR(64) NOT NULL,
 event_type VARCHAR(64) NOT NULL,
 payload JSON NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 processed_at DATETIME(3),
 INDEX idx_outbox_status_created(status, created_at),
 CHECK(status IN ('PENDING', 'PROCESSED', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO repair_warranty_policies(category_code, parts_days, labor_days, effective_from) VALUES
('冷柜', 180, 90, '2026-01-01 00:00:00.000'),
('空调', 180, 90, '2026-01-01 00:00:00.000'),
('收银设备', 365, 180, '2026-01-01 00:00:00.000'),
('照明', 90, 30, '2026-01-01 00:00:00.000'),
('货架', 365, 0, '2026-01-01 00:00:00.000'),
('其他', 90, 30, '2026-01-01 00:00:00.000');
