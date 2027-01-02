# 退款请求冲突回滚审查

设计可行。对照 7fec00df 与 origin/master 6e6e854f，RefundLedger、支付迁移 DDL 和退款调用路径一致。需修正事务描述：record 标注 MANDATORY，经代理调用必须加入已有事务，自身不开新事务。手工退款重复请求会被 completed 提前拦截，补偿重放会复用已有全额退款号，正常入口难以指定第二个退款号。

## 建议构造

沿用 RefundLedgerMySqlTest 的代理和同一数据源的事务管理器，以 TransactionTemplate 模拟调用方，测试外层不包事务。

1. 事务一提交 A/payA、用户 701、实付 17、退款及累计均为 3 的 PARTIAL 成功事件 R1，来源 MANUAL，固定 outcomeKey。保存两表原文和关联 id。
2. 事务二仅换退款号为 R2。InnoDB 事实表以 refund_no 为主键，R2 可先插入并通过校验。关联表的 uq_request_result(origin, request_key, refund_status) 命中旧行，空更新后锁读仍为 R1。让异常逸出回调，在事务外精确断言 IllegalStateException 和消息 `Conflicting refund request`。
3. 事务外直查 checkout_refund_evidence 和 checkout_refund_attempt，各仅一行，R2 不存在，旧 id、R1 指向及两表原文不变。第三个事务重放 R1，提交后重复上述检查。

现有 rollbackAndZero 注入 outbox 写失败，远端 RefundLedgerRecordTest 模拟 JDBC 判断冲突，均未验证该冲突后的实际落盘。新增用例可检出孤立事实，覆盖范围限于调用方事务中的账本写入，不证明业务入口可触发冲突或并发锁行为。本次仅静态核查，未运行数据库。
