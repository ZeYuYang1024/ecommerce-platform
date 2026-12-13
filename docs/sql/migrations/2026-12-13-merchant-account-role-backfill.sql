USE ecommerce_auth;

-- 补齐旧审核消费者已创建、但从未分配过角色的商家账号。软删除的角色绑定也算分配记录。
INSERT INTO admin_user_role (id, admin_user_id, role_id, deleted)
SELECT UUID_SHORT(), account.id, merchant_role.id, 0
FROM admin_user account
JOIN ecommerce_merchant.merchant shop ON shop.id = account.merchant_id
JOIN role merchant_role ON merchant_role.code = 'merchant' AND merchant_role.deleted = 0
LEFT JOIN admin_user_role previous_binding ON previous_binding.admin_user_id = account.id
WHERE account.type = 'merchant'
  AND account.username = CONCAT('m_', shop.id)
  AND account.status = 1 AND account.deleted = 0
  AND shop.status = 1 AND shop.deleted = 0
  AND previous_binding.id IS NULL
ON DUPLICATE KEY UPDATE deleted = admin_user_role.deleted;
