SET @ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.TABLES WHERE TABLE_SCHEMA = 'ecommerce_order' AND TABLE_NAME = 'order'
) AND NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ecommerce_order' AND TABLE_NAME = 'order' AND COLUMN_NAME = 'coupon_discount_amount'
), 'ALTER TABLE ecommerce_order.`order` ADD COLUMN coupon_discount_amount DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT ''coupon discount amount'' AFTER original_amount', 'DO 0');
PREPARE order_coupon_checkout FROM @ddl;
EXECUTE order_coupon_checkout;
DEALLOCATE PREPARE order_coupon_checkout;

SET @ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.TABLES WHERE TABLE_SCHEMA = 'ecommerce_order' AND TABLE_NAME = 'order'
) AND NOT EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ecommerce_order' AND TABLE_NAME = 'order' AND COLUMN_NAME = 'user_coupon_id'
), 'ALTER TABLE ecommerce_order.`order` ADD COLUMN user_coupon_id BIGINT NULL COMMENT ''used user coupon id'' AFTER coupon_discount_amount', 'DO 0');
PREPARE order_coupon_checkout FROM @ddl;
EXECUTE order_coupon_checkout;
DEALLOCATE PREPARE order_coupon_checkout;
