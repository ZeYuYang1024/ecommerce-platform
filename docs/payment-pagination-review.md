# 支付列表分页审查（18ae5722）

**结论：方案 B 可行，无需迁移。** `PaymentServiceImpl.listAll` 和 `listByMerchant`（第 376、391 行）均只按 `created_at DESC` 排序。同一时间的记录跨越分页边界时，两次查询可能采用不同顺序，导致跨页重复或遗漏。

`Payment` 映射到 `payment`，从 `BaseEntity` 继承 `createdAt` 和标有 `@TableId(type = IdType.ASSIGN_ID)` 的 `Long id`。`docs/init.sql` 确认该表的 `id` 是非空 BIGINT 主键。两处均可追加 `.orderByDesc(Payment::getId)`，使同一时间内按唯一键降序排列。保留商家订单范围、空范围直接返回、可选状态过滤、分页参数和 VO 转换。仅在结果集和排序键固定时保证稳定翻页，并发写入仍可能使偏移量分页发生漂移。

## 断言影响

- `AdminPaymentListHttpTest` 的无状态 SQL 全等断言和有状态 `STATUS_QUERY` 正则全匹配都会失败。两处均需匹配完整双列排序，保留状态参数绑定校验。
- `PaymentServiceImplTest` 的商家查询 `endsWith` 需覆盖有无状态两种分支，保留订单范围与参数校验。空范围不执行查询。`MerchantPaymentListHttpTest` 模拟服务，只验证 HTTP 层，无法发现排序回退。
- 两组测试均应检查实际 wrapper 的 `getSqlSegment()`，统一逗号空白后严格匹配 `ORDER BY created_at DESC,id DESC`。后续分别移除各查询的次排序，确认对应测试失败，恢复后复测。此处仅做静态审查。

如需回退，使用 `git revert` 按提交顺序从新到旧撤销本次分页排序实现及对应测试的提交，无需回退数据库结构。
