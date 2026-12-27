USE ecommerce_coupon;

-- Keep the barrier across restarts, including accidental configuration rollback.
CREATE TABLE IF NOT EXISTS checkout_coupon_gate (
    id TINYINT PRIMARY KEY,
    guarded BOOLEAN NOT NULL DEFAULT FALSE,
    release_enabled BOOLEAN NOT NULL DEFAULT TRUE
) ENGINE=InnoDB;
INSERT INTO checkout_coupon_gate(id) VALUES (1) ON DUPLICATE KEY UPDATE id=id;

CREATE TABLE IF NOT EXISTS checkout_branch (
    branch_key VARCHAR(96) PRIMARY KEY,
    order_no VARCHAR(32) NOT NULL UNIQUE,
    protocol TINYINT NOT NULL,
    intent_id VARCHAR(64) NOT NULL,
    user_id BIGINT NOT NULL,
    resource_id BIGINT NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    state VARCHAR(16) NOT NULL,
    reason VARCHAR(64),
    receipt_no CHAR(36) NOT NULL,
    template_id BIGINT,
    discount DECIMAL(20,2),
    used_at DATETIME,
    decision_version BIGINT,
    last_revision BIGINT NOT NULL DEFAULT 0,
    outcome_hash CHAR(64),
    release_receipt CHAR(36),
    updated_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    INDEX idx_state(state, updated_at, branch_key),
    INDEX idx_resource(resource_id, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE IF NOT EXISTS checkout_legacy_coupon (
    order_no VARCHAR(32) PRIMARY KEY,
    generation VARCHAR(128) NOT NULL,
    user_id BIGINT NOT NULL,
    resource_id BIGINT NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    state VARCHAR(16) NOT NULL,
    updated_at DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE IF NOT EXISTS checkout_coupon_inbox (
    order_no VARCHAR(32) NOT NULL,
    resource_id BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0,
    next_try DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY(order_no,resource_id),
    INDEX idx_due(state,next_try)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
