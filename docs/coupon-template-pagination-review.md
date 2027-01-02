# 券模板分页独立审查

**结论：通过设计 B，建议按 C 补齐服务层回归测试。** 基于本地基线 `5722272e` 静态审查。固定结果集下，两个入口统一使用 `ORDER BY created_at DESC, id DESC` 可消除同一时间的排序歧义。并发增删或状态变化仍可能使偏移分页漏行或重复。

## 查询与主键依据

- `CouponServiceImpl.java:180–199` 的两个 `listTemplates` 都只按创建时间降序。若同秒创建的模板跨越页边界，两次查询可按不同顺序返回这些模板，导致同一条记录出现在两页。
- [建表定义](init.sql#L402)中 `created_at` 为秒级 `DATETIME`，`id` 为全表非空主键。`CouponTemplate.java:13–15` 映射该表并继承 `BaseEntity.java:9–13` 的 `@TableId Long id` 和 `createdAt`。主键足以在普通及商家结果集中打破并列，无需新增唯一约束。

## 商家边界与测试影响

商家入口必须先调用 `requireMerchantId`。`MerchantTenantSupport.java:15–20` 仅拒绝 `null`，此时应抛出带 `COUPON_FORBIDDEN` 的业务异常且不访问 mapper。非空时必须保留 `merchant_id = ?`，该列由[租户迁移](sql/migrations/2026-05-17-merchant-marketing-tenant-columns.sql#L23)添加。普通入口不加商家条件。共享私有方法每次新建 wrapper，防止条件串用。

`AdminCouponControllerTest.java:52–63` 模拟服务，只验证调用转发。现有 `CouponServiceImplTest` 未覆盖这两个重载。建议捕获实际传给 `selectPage` 的 wrapper 和 Page，交叉覆盖两个入口与 `status = 0`、`status = null`，核对商家和状态等值参数、空状态时无状态条件、精确双列降序、页码和大小原样传入及返回 mapper 的同一页对象。另测商家 ID 为空的拒绝路径。
