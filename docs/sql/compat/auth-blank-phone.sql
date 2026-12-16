-- Optional during a mixed-version rollout. Older auth instances write ''
-- on unbind and then read the row back. Normalize before uk_phone is checked.
-- No backfill is needed. Remove with auth-blank-phone-rollback.sql once
-- all writers store SQL NULL for an unbound phone.
USE ecommerce_auth;

-- Include the BOM (U+FEFF) stripped by JavaScript trim() but not by [:space:].
CREATE TRIGGER IF NOT EXISTS user_blank_phone_insert
BEFORE INSERT ON `user` FOR EACH ROW
SET NEW.phone = IF(NEW.phone REGEXP '^[[:space:]\\x{FEFF}]*$', NULL, NEW.phone);

CREATE TRIGGER IF NOT EXISTS user_blank_phone_update
BEFORE UPDATE ON `user` FOR EACH ROW
SET NEW.phone = IF(NEW.phone REGEXP '^[[:space:]\\x{FEFF}]*$', NULL, NEW.phone);
