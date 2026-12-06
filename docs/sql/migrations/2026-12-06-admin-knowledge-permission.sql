USE ecommerce_auth;

START TRANSACTION;

INSERT IGNORE INTO permission (id, name, code, type, parent_id, path, icon, sort)
VALUES (UUID_SHORT(), '知识库', 'knowledge', 'menu', 0, '/knowledge', 'Document', 20);

INSERT IGNORE INTO role_permission (id, role_id, permission_id)
SELECT UUID_SHORT(), role_row.id, permission_row.id
FROM role role_row
JOIN permission permission_row ON permission_row.code = 'knowledge' AND permission_row.deleted = 0
WHERE role_row.code IN ('super_admin', 'ops', 'merchant') AND role_row.deleted = 0;

COMMIT;
