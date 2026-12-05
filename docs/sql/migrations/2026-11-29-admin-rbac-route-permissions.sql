USE ecommerce_auth;

INSERT IGNORE INTO permission (id, name, code, type, parent_id, path, icon, sort) VALUES
(UUID_SHORT(), '物流管理', 'logistics', 'menu', 0, '/logistics', 'Van', 15),
(UUID_SHORT(), '仓储管理', 'warehouse', 'menu', 0, '/warehouses', 'Box', 16),
(UUID_SHORT(), '会员管理', 'member', 'menu', 0, '/member', 'UserFilled', 17),
(UUID_SHORT(), '搜索管理', 'search', 'menu', 0, '/search', 'Search', 18),
(UUID_SHORT(), '通知管理', 'notification', 'menu', 0, '/notifications', 'Bell', 19);

INSERT INTO role_permission (id, role_id, permission_id)
SELECT UUID_SHORT(), role_row.id, permission_row.id
FROM role role_row
JOIN permission permission_row ON permission_row.code IN (
    'logistics', 'warehouse', 'member', 'search', 'notification'
)
WHERE role_row.code = 'super_admin'
ON DUPLICATE KEY UPDATE deleted = 0;

-- 商家工作台及其商品、库存和店铺页面使用网关的模块级权限。
INSERT INTO role_permission (id, role_id, permission_id)
SELECT UUID_SHORT(), role_row.id, permission_row.id
FROM role role_row
JOIN permission permission_row ON permission_row.code IN ('products', 'orders', 'inventory', 'merchants')
WHERE role_row.code = 'merchant' AND role_row.deleted = 0 AND permission_row.deleted = 0
ON DUPLICATE KEY UPDATE deleted = 0;

INSERT INTO admin_user_role (id, admin_user_id, role_id)
SELECT UUID_SHORT(), admin_row.id, role_row.id
FROM admin_user admin_row
JOIN role role_row ON role_row.code = 'merchant'
WHERE admin_row.type = 'merchant' AND admin_row.deleted = 0
ON DUPLICATE KEY UPDATE deleted = 0;
