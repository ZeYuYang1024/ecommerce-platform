# 对账列表稳定分页审查（A）

**结论：通过。** 建议三个入口共用私有方法，每次新建 wrapper，统一按 `created_at DESC, id DESC` 排序。仅改变同时间批次的相对顺序，无需改表、DTO 或详情查询。

`ReconciliationServiceImpl` 中，`listReconciliations()` 走 `selectList`，分页重载走 `selectPage` 并沿用数据库返回的 total，`listByMerchant` 走 `selectList`。三处当前仅按创建时间降序，同时间批次跨页可能重复或遗漏。

`Reconciliation` 映射到 `reconciliation`，继承 `BaseEntity` 的 `@TableId` 字段。按 `docs/init.sql`，该表的 id 是非空 BIGINT 主键，表内唯一。即使创建时间相同或均为空，id 也能确定先后。稳定分页以数据和商家可见范围不变为前提，不保证并发写入时的快照一致性。

## 测试影响

- `AdminReconciliationQueryTest.queryPage` 精确断言旧单列排序，修改实现后会影响正常页和越界页两例。应更新断言，并为另两个入口捕获实际 wrapper，逐一核对双列及降序方向。模拟返回的记录顺序无法验证 SQL 排序。
- 保留 `ReconciliationServiceImplTest` 的混合商家用例。按查询顺序先过滤再切页，每页两条时第 2 页仅含 C，total 为 3。越界仍保留过滤后的 total，空订单范围应直接返回 total 为 0 的空页。
