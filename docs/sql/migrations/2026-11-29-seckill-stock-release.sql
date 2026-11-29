USE ecommerce_order;

SET @has_seckill_item_id = (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'ecommerce_order' AND TABLE_NAME = 'order'
      AND COLUMN_NAME = 'seckill_item_id'
);
SET @add_seckill_item_id = IF(@has_seckill_item_id = 0,
    'ALTER TABLE `order` ADD COLUMN seckill_item_id BIGINT NULL COMMENT ''秒杀商品ID''',
    'DO 0');
PREPARE stmt FROM @add_seckill_item_id;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

USE ecommerce_seckill;

CREATE TABLE IF NOT EXISTS seckill_stock_release (
    order_no VARCHAR(32) NOT NULL PRIMARY KEY,
    item_id BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='秒杀库存回补幂等记录';
