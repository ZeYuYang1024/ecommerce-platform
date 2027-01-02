# 订单分页独立审查（A）

**可以实施。** 当前分支与基线 `619686e7` 的订单模块及 `docs/init.sql` 一致。`OrderQueriesImpl` 的四处 `selectPage` 均只按创建时间降序。同秒订单跨页时，数据库可按不同顺序返回并列行。`Order` 继承 `BaseEntity` 的 `@TableId`，初始化脚本第 268 行起定义订单表的 `id` 为非空主键、`created_at` 为秒级 DATETIME。链式追加 `.orderByDesc(Order::getId)` 可使固定结果集形成全序。

- `buyerOrders` 保留用户和可选状态过滤，`buyerSummaries` 保留用户过滤及首页限额（非正数取 5，最多 20）。
- `platformOrders` 保留可选状态，`merchantOrders` 另保留授权订单 ID 空集短路、IN 限定及明细可见性过滤。

SQL 仅改为 `ORDER BY created_at DESC, id DESC`，只改变并列行的相对顺序及边界入选结果。页码、页大小和总数口径不变。初始化表无匹配的联合排序索引，仍可能需要额外排序。本次无需 DDL，也不解决并发写入导致的偏移漂移。

**测试缺口。** `OrderQueriesBehaviorTest` 和 `OrderQueriesMerchantTest` 用任意 wrapper 匹配模拟分页，未校验排序。`OrderMerchantScopeMySqlTest` 的多单首页样例用 `plusSeconds(id)` 错开时间。建议离线捕获四入口传给 mapper 的真实 wrapper，断言完整排序子句及顺序，验证旧实现缺少第二键时测试失败。
