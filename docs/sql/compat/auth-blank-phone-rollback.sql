-- Leave already released numbers as NULL to preserve uk_phone uniqueness.
USE ecommerce_auth;

DROP TRIGGER IF EXISTS user_blank_phone_insert;
DROP TRIGGER IF EXISTS user_blank_phone_update;
