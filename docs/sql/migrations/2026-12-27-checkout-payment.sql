-- Run on the payment primary before enabling checkout or installing source credentials.
CREATE TABLE IF NOT EXISTS checkout_refund_evidence (
    refund_no VARCHAR(32) PRIMARY KEY,
    payment_no VARCHAR(32) NOT NULL,
    order_no VARCHAR(32) NOT NULL,
    user_id BIGINT NOT NULL,
    paid_amount DECIMAL(10,2) NOT NULL,
    refund_amount DECIMAL(10,2) NOT NULL,
    cumulative_amount DECIMAL(10,2) NOT NULL,
    refund_type VARCHAR(8) NOT NULL,
    occurred_ms BIGINT NOT NULL,
    original_message TEXT NOT NULL,
    KEY ix_order (order_no, refund_no),
    CHECK (refund_amount >= 0 AND refund_amount <= cumulative_amount AND cumulative_amount <= paid_amount),
    CHECK (refund_type = IF(cumulative_amount = paid_amount, 'FULL', 'PARTIAL'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE IF NOT EXISTS checkout_refund_attempt (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    order_no VARCHAR(32) NOT NULL,
    user_id BIGINT NOT NULL,
    request_key VARCHAR(128) NOT NULL,
    origin VARCHAR(16) NOT NULL,
    after_sale_id BIGINT,
    manual_refund_key VARCHAR(128),
    refund_attempt INT,
    refund_status VARCHAR(8) NOT NULL,
    refund_no VARCHAR(32),
    original_message TEXT NOT NULL,
    recorded_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_request_result (origin, request_key, refund_status),
    KEY ix_feed (refund_status, id),
    KEY ix_order_feed (order_no, refund_status, id),
    KEY ix_refund (refund_no, id),
    FOREIGN KEY (refund_no) REFERENCES checkout_refund_evidence(refund_no),
    CHECK ((refund_status = 'SUCCESS' AND refund_no IS NOT NULL)
        OR (refund_status = 'FAILED' AND refund_no IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

-- Bootstrap only on first installation. A rerun must not recreate a lost guard row.
SET @payment_gate_exists = (SELECT COUNT(*) FROM information_schema.tables
    WHERE table_schema=DATABASE() AND table_name='checkout_payment_gate');
CREATE TABLE IF NOT EXISTS checkout_payment_gate (
    id TINYINT PRIMARY KEY,
    guarded BOOLEAN NOT NULL DEFAULT FALSE,
    CHECK (id=1 AND guarded IN (0,1))
) ENGINE=InnoDB;
INSERT INTO checkout_payment_gate(id,guarded)
SELECT 1, EXISTS(SELECT 1 FROM checkout_refund_attempt) OR EXISTS(SELECT 1 FROM checkout_refund_evidence)
WHERE @payment_gate_exists=0;
