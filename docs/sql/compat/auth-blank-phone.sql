-- Optional during a mixed-version rollout. Older auth instances write ''
-- on unbind and then read the row back. Normalize before uk_phone is checked.
-- No backfill is needed. Remove with auth-blank-phone-rollback.sql once
-- all writers store SQL NULL for an unbound phone.
USE ecommerce_auth;

-- Add Java's whitespace separators U+001C..U+001F and the BOM trimmed by JS.
-- Use UTF-8 bytes so NO_BACKSLASH_ESCAPES cannot change the character class.
CREATE TRIGGER IF NOT EXISTS user_blank_phone_insert
BEFORE INSERT ON `user` FOR EACH ROW
SET NEW.phone = IF(NEW.phone REGEXP CONCAT('^[[:space:]', CONVERT(0x1C1D1E1FEFBBBF USING utf8mb4), ']*$'),
                   NULL, NEW.phone);

CREATE TRIGGER IF NOT EXISTS user_blank_phone_update
BEFORE UPDATE ON `user` FOR EACH ROW
SET NEW.phone = IF(NEW.phone REGEXP CONCAT('^[[:space:]', CONVERT(0x1C1D1E1FEFBBBF USING utf8mb4), ']*$'),
                   NULL, NEW.phone);
