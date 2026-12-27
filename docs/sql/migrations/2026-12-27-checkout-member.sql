USE ecommerce_member;
ALTER TABLE points_reservation ADD checkout_key VARCHAR(80) COLLATE utf8mb4_bin NULL UNIQUE;
ALTER TABLE member_order_finance
 ADD applied_revision BIGINT NOT NULL DEFAULT 0,
 ADD applied_outcome JSON, ADD ack_no VARCHAR(36),
 ADD spent INT DEFAULT 0, ADD restored INT DEFAULT 0,
 ADD reward INT DEFAULT 0, ADD reward_reversed INT DEFAULT 0,
 ADD growth INT DEFAULT 0, ADD growth_reversed INT DEFAULT 0;

CREATE TABLE checkout_branch (
 branch_key VARCHAR(80) PRIMARY KEY, order_no VARCHAR(32) NOT NULL UNIQUE,
 user_id BIGINT NOT NULL, identity_json JSON NOT NULL, state VARCHAR(16) NOT NULL,
 receipt_no VARCHAR(36), reason VARCHAR(64), decision_version BIGINT,
 last_revision BIGINT DEFAULT 0,
 updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 KEY scan_state(state,updated_at,branch_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE checkout_legacy (
 order_no VARCHAR(32) PRIMARY KEY, command_json JSON NOT NULL, sealed BOOLEAN DEFAULT FALSE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE checkout_refund (
 refund_no VARCHAR(128) PRIMARY KEY, order_no VARCHAR(32) NOT NULL, evidence JSON NOT NULL,
 applied BOOLEAN DEFAULT FALSE, KEY by_order(order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE checkout_wakeup (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, order_no VARCHAR(32) NOT NULL, event_type VARCHAR(32) NOT NULL, payload JSON NOT NULL,
 KEY by_order(order_no)
) ENGINE=InnoDB;
CREATE TABLE checkout_release_gate (id INT PRIMARY KEY, enabled BOOLEAN NOT NULL);
INSERT INTO checkout_release_gate VALUES(1,TRUE);

-- Upgrade existing checkout installations from this line. Never reset active on rollback.
ALTER TABLE checkout_wakeup ADD created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);
CREATE TABLE checkout_guard (id INT PRIMARY KEY, active BOOLEAN NOT NULL);
INSERT INTO checkout_guard SELECT 1, EXISTS(SELECT 1 FROM checkout_branch)
 OR EXISTS(SELECT 1 FROM checkout_legacy) OR EXISTS(SELECT 1 FROM checkout_wakeup)
 OR EXISTS(SELECT 1 FROM member_order_finance WHERE applied_revision>0);
CREATE TABLE checkout_scan (
 lane VARCHAR(20) PRIMARY KEY, position_key TEXT, scanned BIGINT NOT NULL DEFAULT 0,
 updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)
);
INSERT INTO checkout_scan(lane) VALUES('refund'),('event'),('branch'),('finance'),('legacy');
ALTER TABLE points_reservation ADD INDEX checkout_legacy_scan(status,checkout_key,order_no);
