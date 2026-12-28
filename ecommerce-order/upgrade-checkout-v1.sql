-- Only for an independently verified first release without either activation or legacy_cancel.
-- Stop writers and recovery first. Do not use for a restored database with missing barriers.
-- In the same mysql session, set @checkout_ticket to the approved reconciliation ticket
-- and @checkout_active to the externally verified prior activation state (0 or 1).
USE ecommerce_order;
DELIMITER //
CREATE PROCEDURE upgrade_checkout_first_release()
BEGIN
    IF COALESCE(TRIM(@checkout_ticket),'')='' OR CHAR_LENGTH(@checkout_ticket)>128
       OR @checkout_active IS NULL OR CAST(@checkout_active AS CHAR) NOT IN ('0','1') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Missing reviewed ticket or activation history';
    END IF;
    IF EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE()
              AND table_name IN ('checkout_activation','checkout_legacy_cancel','checkout_upgrade_audit'))
       OR (SELECT COUNT(*) FROM checkout_gate WHERE bucket_id BETWEEN 0 AND 99 AND enabled=0)<>100
       OR EXISTS(SELECT 1 FROM checkout_route WHERE phase IN ('REGISTERED','LEGACY_READY'))
       OR EXISTS(SELECT 1 FROM checkout_intent WHERE decision='OPEN')
       OR (@checkout_active=0 AND EXISTS(SELECT 1 FROM checkout_route WHERE origin IN ('V2','LEGACY')))
       OR EXISTS(SELECT 1 FROM checkout_intent i LEFT JOIN checkout_route r
                 ON r.intent_id=i.intent_id AND r.order_no=i.order_no WHERE r.intent_id IS NULL)
       OR EXISTS(SELECT 1 FROM checkout_route r LEFT JOIN checkout_intent i
                 ON r.intent_id=i.intent_id AND r.order_no=i.order_no WHERE r.origin='V2' AND i.intent_id IS NULL)
       OR EXISTS(SELECT 1 FROM `order` o LEFT JOIN checkout_route r ON r.order_no=o.order_no
                 WHERE o.deleted=0 AND (r.order_no IS NULL OR r.user_id<>o.user_id)) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Wrong release, unresolved orders or inconsistent history';
    END IF;

    -- DDL commits independently. After interruption inspect the schema before further action.
    CREATE TABLE checkout_upgrade_audit (
        ticket VARCHAR(128) PRIMARY KEY, activated BOOLEAN NOT NULL, operator_name VARCHAR(288) NOT NULL,
        recorded_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
    ) ENGINE=InnoDB;
    CREATE TABLE checkout_legacy_cancel (
        order_no VARCHAR(64) PRIMARY KEY, user_id BIGINT NOT NULL, generation VARCHAR(36) NOT NULL,
        user_coupon_id BIGINT NOT NULL, payload JSON NOT NULL
    ) ENGINE=InnoDB CHARSET=ascii COLLATE=ascii_bin;
    CREATE TABLE checkout_activation (id INT PRIMARY KEY, activated BOOLEAN NOT NULL) ENGINE=InnoDB;
    START TRANSACTION;
    INSERT INTO checkout_upgrade_audit(ticket,activated,operator_name) VALUES(@checkout_ticket,@checkout_active,USER());
    INSERT INTO checkout_activation VALUES(1,@checkout_active);
    COMMIT;
END//
DELIMITER ;
CALL upgrade_checkout_first_release();
DROP PROCEDURE upgrade_checkout_first_release;
