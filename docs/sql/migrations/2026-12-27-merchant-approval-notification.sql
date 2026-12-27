USE ecommerce_notification;

CREATE TABLE IF NOT EXISTS merchant_approval_notification (
    id                 BIGINT       NOT NULL PRIMARY KEY,
    source             VARCHAR(48)  COLLATE utf8mb4_0900_bin NOT NULL,
    approval_event_id  VARCHAR(19)  COLLATE utf8mb4_0900_bin NOT NULL,
    purpose            VARCHAR(48)  COLLATE utf8mb4_0900_bin NOT NULL,
    merchant_id        BIGINT       NOT NULL,
    status             VARCHAR(12)  NOT NULL,
    template_id        BIGINT       NULL,
    channel_type       VARCHAR(32)  NULL,
    title              VARCHAR(256)         NULL,
    content            TEXT         NULL,
    recipient          VARCHAR(256) NULL,
    notification_log_id BIGINT      NULL,
    attempt_id         BIGINT       NULL,
    claimed_at         DATETIME     NULL,
    completed_at       DATETIME     NULL,
    error_code         VARCHAR(32)  NULL,
    claimed_by         VARCHAR(80)  NULL,
    claim_reason       VARCHAR(48)  NULL,
    created_at         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_approval_notification_event (source, approval_event_id, purpose),
    UNIQUE KEY uk_approval_notification_log (notification_log_id),
    KEY idx_approval_notification_status (status, updated_at),
    CONSTRAINT chk_approval_notification_id CHECK (
        REGEXP_LIKE(approval_event_id, '^[1-9][0-9]{0,18}$', 'c')
        AND (CHAR_LENGTH(approval_event_id) < 19 OR approval_event_id <= '9223372036854775807')
    ),
    CONSTRAINT chk_approval_notification_status CHECK (
        status IN ('READY','SENDING','SENT','FAILED','UNKNOWN','SKIPPED')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Merchant approval notification idempotency ledger';
