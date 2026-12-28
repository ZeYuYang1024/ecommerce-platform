-- Fresh install only, after 2026-11-28-checkout-operations and subsequent order migrations.
-- Existing first release: use ecommerce-order/upgrade-checkout-v1.sql instead.
USE ecommerce_order;
-- Run once with old writers drained. Enable audited buckets separately.
CREATE TABLE checkout_gate (
 bucket_id INT PRIMARY KEY, generation BIGINT NOT NULL DEFAULT 1, enabled BOOLEAN NOT NULL DEFAULT FALSE
) ENGINE=InnoDB;
INSERT INTO checkout_gate(bucket_id) WITH RECURSIVE buckets(n) AS
 (SELECT 0 UNION ALL SELECT n+1 FROM buckets WHERE n<99) SELECT n FROM buckets;

CREATE TABLE checkout_route (
 order_no VARCHAR(64) PRIMARY KEY, user_id BIGINT NOT NULL, client_request_id VARCHAR(64),
 issue_nonce VARCHAR(128), fingerprint CHAR(64), origin VARCHAR(16) NOT NULL, phase VARCHAR(16) NOT NULL,
 intent_id CHAR(36) UNIQUE, bucket_id INT, generation VARCHAR(36), points INT NOT NULL DEFAULT 0,
 user_coupon_id BIGINT, points_hash CHAR(64), coupon_hash CHAR(64),
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), expires DATETIME(6),
 UNIQUE(user_id,client_request_id), UNIQUE(user_id,issue_nonce), KEY(phase,expires), KEY(bucket_id,generation)
) ENGINE=InnoDB CHARSET=ascii COLLATE=ascii_bin;
INSERT INTO checkout_route(order_no,user_id,client_request_id,fingerprint,origin,phase,points,user_coupon_id)
 SELECT order_no,user_id,client_request_id,checkout_fingerprint,IF(seckill_item_id IS NULL,'HISTORICAL','SECKILL'),
 'CREATED',COALESCE(points_used,0),user_coupon_id FROM `order` WHERE deleted=0;

CREATE TABLE checkout_intent (
 intent_id CHAR(36) PRIMARY KEY, order_no VARCHAR(64) NOT NULL UNIQUE, order_id BIGINT UNIQUE,
 decision VARCHAR(8) NOT NULL, reason_code VARCHAR(64), version BIGINT NOT NULL DEFAULT 1,
 snapshot MEDIUMBLOB, snapshot_hash CHAR(64), snapshot_version INT DEFAULT 1,
 required_mask INT NOT NULL DEFAULT 0, prepared_mask INT NOT NULL DEFAULT 0,
 reservation_no VARCHAR(128), coupon_receipt VARCHAR(128), deadline DATETIME(6),
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), decided_at DATETIME(6),
 KEY(decision,deadline,intent_id)
) ENGINE=InnoDB CHARSET=ascii COLLATE=ascii_bin;
CREATE TABLE checkout_work (
 intent_id CHAR(36), kind VARCHAR(24), state VARCHAR(12) DEFAULT 'READY',
 target_revision BIGINT DEFAULT 1, acked_revision BIGINT DEFAULT 0,
 owner CHAR(36), epoch BIGINT DEFAULT 0, attempts INT DEFAULT 0, receipt_hash CHAR(64),
 next_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6), lease_until DATETIME(6),
 updated_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 PRIMARY KEY(intent_id,kind), KEY(state,next_at,intent_id), KEY(state,lease_until,intent_id)
) ENGINE=InnoDB CHARSET=ascii COLLATE=ascii_bin;
CREATE TABLE checkout_outcome (
 order_no VARCHAR(64) PRIMARY KEY, intent_id CHAR(36) NOT NULL UNIQUE, revision BIGINT NOT NULL,
 payload JSON NOT NULL, updated_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB CHARSET=ascii COLLATE=ascii_bin;
CREATE TABLE checkout_refund (
 refund_no VARCHAR(128) PRIMARY KEY, order_no VARCHAR(64) NOT NULL, before_status INT, evidence JSON NOT NULL,
 KEY(order_no)
) ENGINE=InnoDB CHARSET=ascii COLLATE=ascii_bin;
CREATE TABLE checkout_refund_request (
 order_no VARCHAR(64), correlation VARCHAR(192), amount DECIMAL(18,2), PRIMARY KEY(order_no,correlation)
) ENGINE=InnoDB CHARSET=ascii COLLATE=ascii_bin;
CREATE TABLE checkout_inbox (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, order_no VARCHAR(64) NOT NULL, payload JSON NOT NULL,
 created_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6), KEY(order_no)
) ENGINE=InnoDB CHARSET=ascii COLLATE=ascii_bin;
-- Independent autocommit before legacy RPC. No FK to the locked route.
CREATE TABLE checkout_legacy_send (
 generation CHAR(36) PRIMARY KEY, order_no VARCHAR(64) NOT NULL,
 sent_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB CHARSET=ascii COLLATE=ascii_bin;
CREATE TABLE checkout_gate_log (
 bucket_id INT, generation BIGINT, enabled BOOLEAN NOT NULL, ticket VARCHAR(128) NOT NULL,
 changed_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6), PRIMARY KEY(bucket_id,generation)
) ENGINE=InnoDB;
CREATE TABLE checkout_payment_scan (
 scan_id INT PRIMARY KEY, cursor_value TEXT, epoch BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB;
INSERT INTO checkout_payment_scan(scan_id) VALUES(1);
CREATE TABLE checkout_payment_gap (
 refund_no VARCHAR(128) PRIMARY KEY, order_no VARCHAR(64) NOT NULL, reason VARCHAR(32) NOT NULL,
 detected_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6), KEY(order_no)
) ENGINE=InnoDB CHARSET=ascii COLLATE=ascii_bin;

CREATE TABLE checkout_activation (
 id INT PRIMARY KEY, activated BOOLEAN NOT NULL DEFAULT FALSE
) ENGINE=InnoDB;
INSERT INTO checkout_activation VALUES(1,FALSE);
CREATE TABLE checkout_legacy_cancel (
 order_no VARCHAR(64) PRIMARY KEY, user_id BIGINT NOT NULL, generation VARCHAR(36) NOT NULL,
 user_coupon_id BIGINT NOT NULL, payload JSON NOT NULL
) ENGINE=InnoDB CHARSET=ascii COLLATE=ascii_bin;
