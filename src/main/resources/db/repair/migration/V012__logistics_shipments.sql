CREATE TABLE repair_shipments (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 direction VARCHAR(16) NOT NULL DEFAULT 'FORWARD',
 purchase_order_id BIGINT UNSIGNED,
 after_sales_order_id BIGINT UNSIGNED,
 carrier_code VARCHAR(32) NOT NULL,
 waybill_no VARCHAR(128) NOT NULL,
 parcel_count INT NOT NULL DEFAULT 1,
 state VARCHAR(32) NOT NULL DEFAULT 'CREATED',
 projected_state VARCHAR(32) NOT NULL DEFAULT 'CREATED',
 eta DATETIME(3),
 last_event_time DATETIME(3),
 version INT UNSIGNED NOT NULL DEFAULT 0,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE(carrier_code, waybill_no),
 INDEX(purchase_order_id, id),
 INDEX(state, last_event_time),
 CHECK(direction IN ('FORWARD', 'REVERSE')),
 CHECK(parcel_count BETWEEN 1 AND 99),
 CHECK(state IN ('CREATED','PICKED_UP','IN_TRANSIT','OUT_FOR_DELIVERY','DELIVERED','EXCEPTION','RETURNED','UNKNOWN')),
 CHECK(projected_state IN ('CREATED','PICKED_UP','IN_TRANSIT','OUT_FOR_DELIVERY','DELIVERED','EXCEPTION','RETURNED','UNKNOWN')),
 FOREIGN KEY(purchase_order_id) REFERENCES repair_purchase_orders(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE repair_shipment_parcels (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 shipment_id BIGINT UNSIGNED NOT NULL,
 seq INT NOT NULL,
 state VARCHAR(32) NOT NULL DEFAULT 'CREATED',
 delivered_at DATETIME(3),
 received_by VARCHAR(128),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE(shipment_id, seq),
 CHECK(seq >= 1),
 CHECK(state IN ('CREATED','PICKED_UP','IN_TRANSIT','OUT_FOR_DELIVERY','DELIVERED','EXCEPTION','RETURNED','UNKNOWN')),
 FOREIGN KEY(shipment_id) REFERENCES repair_shipments(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE repair_shipment_events (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 shipment_id BIGINT UNSIGNED NOT NULL,
 parcel_id BIGINT UNSIGNED,
 parcel_seq INT NOT NULL DEFAULT 1,
 carrier_code VARCHAR(32) NOT NULL,
 raw_status VARCHAR(128) NOT NULL,
 event_time DATETIME(3) NOT NULL,
 ingest_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 location VARCHAR(255) NOT NULL DEFAULT '',
 idempotency_key CHAR(64) NOT NULL,
 normalized_state VARCHAR(32) NOT NULL,
 map_version VARCHAR(32) NOT NULL DEFAULT 'v1',
 is_out_of_order BOOLEAN NOT NULL DEFAULT FALSE,
 is_late BOOLEAN NOT NULL DEFAULT FALSE,
 received_by VARCHAR(128),
 UNIQUE(idempotency_key),
 INDEX(shipment_id, event_time, id),
 CHECK(normalized_state IN ('CREATED','PICKED_UP','IN_TRANSIT','OUT_FOR_DELIVERY','DELIVERED','EXCEPTION','RETURNED','UNKNOWN')),
 FOREIGN KEY(shipment_id) REFERENCES repair_shipments(id),
 FOREIGN KEY(parcel_id) REFERENCES repair_shipment_parcels(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE repair_shipment_overrides (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 shipment_id BIGINT UNSIGNED NOT NULL,
 target_state VARCHAR(32) NOT NULL,
 overridden_projected_state VARCHAR(32) NOT NULL,
 reason VARCHAR(500) NOT NULL,
 operator_id BIGINT UNSIGNED NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 revoked_at DATETIME(3),
 INDEX(shipment_id, revoked_at, id),
 CHECK(target_state IN ('CREATED','PICKED_UP','IN_TRANSIT','OUT_FOR_DELIVERY','DELIVERED','EXCEPTION','RETURNED')),
 FOREIGN KEY(shipment_id) REFERENCES repair_shipments(id),
 FOREIGN KEY(operator_id) REFERENCES repair_members(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE repair_carrier_status_maps (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 carrier_code VARCHAR(32) NOT NULL,
 raw_status VARCHAR(128) NOT NULL,
 normalized_state VARCHAR(32) NOT NULL,
 map_version VARCHAR(32) NOT NULL DEFAULT 'v1',
 active BOOLEAN NOT NULL DEFAULT TRUE,
 UNIQUE(carrier_code, raw_status, map_version),
 CHECK(normalized_state IN ('CREATED','PICKED_UP','IN_TRANSIT','OUT_FOR_DELIVERY','DELIVERED','EXCEPTION','RETURNED','UNKNOWN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE repair_shipment_alerts (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 shipment_id BIGINT UNSIGNED NOT NULL,
 alert_type VARCHAR(64) NOT NULL,
 severity VARCHAR(16) NOT NULL DEFAULT 'WARN',
 message VARCHAR(500) NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 resolved_at DATETIME(3),
 resolved_by BIGINT UNSIGNED,
 INDEX(shipment_id, status, id),
 CHECK(status IN ('OPEN', 'RESOLVED')),
 FOREIGN KEY(shipment_id) REFERENCES repair_shipments(id),
 FOREIGN KEY(resolved_by) REFERENCES repair_members(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE repair_arrival_drafts (
 id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 shipment_id BIGINT UNSIGNED NOT NULL,
 purchase_order_id BIGINT UNSIGNED NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
 delivered_at DATETIME(3) NOT NULL,
 received_by VARCHAR(128) NOT NULL DEFAULT '',
 parcel_count INT NOT NULL,
 note VARCHAR(500) NOT NULL DEFAULT '',
 confirmed_receipt_id BIGINT UNSIGNED,
 confirmed_by BIGINT UNSIGNED,
 confirmed_at DATETIME(3),
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE(shipment_id),
 INDEX(purchase_order_id, status),
 CHECK(status IN ('PENDING', 'CONFIRMED', 'DISMISSED')),
 FOREIGN KEY(shipment_id) REFERENCES repair_shipments(id),
 FOREIGN KEY(purchase_order_id) REFERENCES repair_purchase_orders(id),
 FOREIGN KEY(confirmed_receipt_id) REFERENCES repair_material_receipts(id),
 FOREIGN KEY(confirmed_by) REFERENCES repair_members(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO repair_carrier_status_maps(carrier_code, raw_status, normalized_state, map_version, active) VALUES
('CARRIER_A', 'CREATED', 'CREATED', 'v1', TRUE),
('CARRIER_A', 'PICKED_UP', 'PICKED_UP', 'v1', TRUE),
('CARRIER_A', 'IN_TRANSIT', 'IN_TRANSIT', 'v1', TRUE),
('CARRIER_A', 'OUT_FOR_DELIVERY', 'OUT_FOR_DELIVERY', 'v1', TRUE),
('CARRIER_A', 'DELIVERED', 'DELIVERED', 'v1', TRUE),
('CARRIER_A', 'EXCEPTION', 'EXCEPTION', 'v1', TRUE),
('CARRIER_A', 'RETURNED', 'RETURNED', 'v1', TRUE),
('CARRIER_B', 'B_ORDER_CREATED', 'CREATED', 'v1', TRUE),
('CARRIER_B', 'B_COLLECTED', 'PICKED_UP', 'v1', TRUE),
('CARRIER_B', 'B_TRANSPORTING', 'IN_TRANSIT', 'v1', TRUE),
('CARRIER_B', 'B_DISPATCHING', 'OUT_FOR_DELIVERY', 'v1', TRUE),
('CARRIER_B', 'B_SIGNED', 'DELIVERED', 'v1', TRUE),
('CARRIER_B', 'B_HOLD', 'EXCEPTION', 'v1', TRUE),
('CARRIER_B', 'B_REJECTED', 'RETURNED', 'v1', TRUE),
('CARRIER_C', 'C_INIT', 'CREATED', 'v1', TRUE),
('CARRIER_C', 'C_PICKUP', 'PICKED_UP', 'v1', TRUE),
('CARRIER_C', 'C_HUB', 'IN_TRANSIT', 'v1', TRUE),
('CARRIER_C', 'C_COURIER', 'OUT_FOR_DELIVERY', 'v1', TRUE),
('CARRIER_C', 'C_POD', 'DELIVERED', 'v1', TRUE),
('CARRIER_C', 'C_ERR', 'EXCEPTION', 'v1', TRUE),
('CARRIER_C', 'C_RET', 'RETURNED', 'v1', TRUE);
