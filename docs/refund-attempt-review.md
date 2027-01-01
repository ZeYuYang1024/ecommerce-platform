# 退款尝试判重审查

基于 `7fec00d`，设计 A 可行，B/C 离线单测无阻碍。

## 调用与判重

`PaymentServiceImpl.refundAfterSale` 在事务前核验来源，事务内锁支付记录并检查归属。仅当来源非空时，才校验请求关联并调用 `RefundLedger.completed`。命中立即返回，冲突抛错，未命中或来源为空才查 Outbox，之后才可能退款。

`AfterSaleRefundRequest.outcomeKey()` 决定第二个查询参数。断言查询表为 `checkout_refund_attempt`，条件为 `origin=? AND request_key=?`，按顺序核对参数。

| 来源 | 首次（0） | 重试（2） |
| --- | --- | --- |
| MANUAL | 原样使用 manualRefundKey | 原样使用 manualRefundKey，不追加次数 |
| AFTER_SALE（ID 为 9） | `9` | `9:2` |

成功和失败都会记录尝试，判重不筛状态。空结果返回 false，所有行关联一致才返回 true。迁移 `2026-12-27-checkout-payment.sql` 的唯一键还包含 `refund_status`，建议补测首行匹配、后行冲突，防止提前返回。

## 覆盖缺口与离线验证

`RefundLedgerMySqlTest` 依赖 `PAYMENT_TEST_PORT`，已覆盖清空 Outbox 后手工部分退款重放和售后重试按次数分别记录。现有测试未直接验证上述查询参数与逐字段冲突。

直接构造真实 ledger，模拟 JdbcTemplate。启动检查可设表数为 0、开关关闭、三个令牌为空，`completed` 本身不检查开关。四组键分别验证空结果和匹配行，预期键写字面量。固定请求与查询参数，每次仅改返回行一列，断言 `IllegalStateException("Conflicting refund association")`。

按列类型构造行，`order_no` 用 String，`user_id` 和 `after_sale_id` 用 Long（BIGINT），`refund_attempt` 用 Integer（INT）。售后 ID 和次数均可为空。覆盖手工 ID 为空、售后 ID 非空的双向空值冲突，以及次数 0 与 NULL 的差异。含空值的行用 HashMap。直接调用不验证事务代理、真实 SQL 或服务调用顺序。
