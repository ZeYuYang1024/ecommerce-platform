# RefundLedger.record 写入重放审查

**建议实施计划 B–D。** 两条基线的 `ecommerce-payment` 中 `RefundLedger.java` 完全一致，119–160 行可直接用模拟 JDBC 和序列化器驱动，无需改生产代码。

## 双基线覆盖

- 本地 `7fec00df` 的账本测试仅有 `RefundLedgerMySqlTest`。本地保存的 `origin/master` 快照 `833d00d9` 另有 Attempt、Page、Source、FullRefund 四组测试。计划所述相邻覆盖仅在后者齐全，Attempt 检查的是 `completed` 的关联判断。
- 两版 MySQL 流程均涉及多关联、回滚、失败后成功及重试。两版测试源码均未发现针对 `record` 两种冲突消息的逐字段断言。流程通过仍可能漏掉某个比较条件被删除的回归。

## 建议断言

启用时先序列化。两表均先插入，重复键时保留原行，再按键执行 `FOR UPDATE` 读回。模拟时按操作、表、绑定键和顺序核验，忽略 SQL 空白。每例从匹配行仅改一列，断言 `IllegalStateException` 和完整消息。

| 路径 | 锁读键 | 读回比较与边界 |
| --- | --- | --- |
| 仅 SUCCESS 先写 evidence | refund_no | payment_no、order_no、user_id、refund_type 逐项相等。paid_amount、refund_amount、cumulative_amount 用 BigDecimal.compareTo，异标度同值应通过。任一冲突报 `Conflicting refund evidence`，不得读写 attempt。 |
| 成功匹配后或非成功直接写 attempt | origin、request_key、refund_status | order_no、user_id 相等，refund_no、refund_attempt、after_sale_id 用 Objects.equals，覆盖空值匹配及单侧为空。冲突报 `Conflicting refund request`。 |

非成功须有合法通过例且不访问 evidence。禁用时序列化器和 JDBC 均无交互。manual_refund_key、original_message、occurred_ms 未参与读回比较，勿将其列为冲突条件。

## 风险与验收

模拟读回可验证拒绝冲突和调用顺序，无法证明重复键实际保留原值、并发锁或事务回滚，尤其是 attempt 冲突前可能已写 evidence。保留 MySQL 流程覆盖。后续离线运行新增测试，在隔离副本分别删除一项金额比较和一项请求比较，确认对应冲突用例各自失败。本审查仅静态核查，未执行变异或数据库操作。
