-- Keep the lowest-id active default address for each user before enforcing uniqueness.
UPDATE address a
JOIN address keeper
  ON keeper.user_id = a.user_id
 AND keeper.is_default = 1
 AND keeper.deleted = 0
 AND keeper.id < a.id
SET a.is_default = 0
WHERE a.is_default = 1
  AND a.deleted = 0;

SET @has_default_user_id = (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'address' AND column_name = 'default_user_id'
);
SET @ddl = IF(@has_default_user_id = 0,
    'ALTER TABLE address ADD COLUMN default_user_id BIGINT GENERATED ALWAYS AS (CASE WHEN is_default = 1 AND deleted = 0 THEN user_id ELSE NULL END) STORED',
    'SELECT 1');
PREPARE address_default_column FROM @ddl;
EXECUTE address_default_column;
DEALLOCATE PREPARE address_default_column;

SET @has_default_user_index = (
    SELECT COUNT(*) FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'address' AND index_name = 'uk_address_one_default_per_user'
);
SET @ddl = IF(@has_default_user_index = 0,
    'ALTER TABLE address ADD UNIQUE KEY uk_address_one_default_per_user (default_user_id)',
    'SELECT 1');
PREPARE address_default_index FROM @ddl;
EXECUTE address_default_index;
DEALLOCATE PREPARE address_default_index;
