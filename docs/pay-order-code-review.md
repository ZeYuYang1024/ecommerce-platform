# 支付前订单响应审查

基线 `origin/master@35ce6e82`。静态审查确认设计可行。

## 风险与修正边界

`PaymentServiceImpl.pay`（82–120 行）仅在 `source != null` 时检查订单响应业务码。未注入账本或 `RefundLedger.verify` 未启用时，来源为空。若无已支付记录，非 200 响应仍携带有效 ID、待支付状态、未过期且金额匹配的订单，普通路径就会进入事务，写入支付记录并将 `order-paid` 事件加入 Outbox。

建议在响应判空后、读取 data 前统一拒绝 `getCode() != 200`，沿用 `PAYMENT_NOT_FOUND`。保留来源核验、重复支付检查、订单查询的顺序。非空来源（含 V2）仍须核对订单号和买家，保留状态、有效期及金额校验。

## 覆盖缺口与建议

`PaymentServiceImplTest.shouldRejectPaymentWhenOrderLookupFails` 仅返回 `Result.ok(null)`，只断言异常类型。`PaymentSnapshotConsumerTest` 的 404 样例无数据，`RefundLedgerMySqlTest` 的支付用例返回成功。均无法识别失败响应携带有效订单的情况。

- 普通和 V2 路径分别使用身份匹配、可支付的订单，仅将业务码从 200 改为 500。确认调用订单查询，精确断言 `PAYMENT_NOT_FOUND`，且未进入事务、未插入支付记录、未入队。
- 同一订单用 200 验证支付和事件写入成功。V2 另用 200 分别验证订单号、买家不符时拒绝。
- 变异复测时恢复原条件，普通路径失败响应测试应报错。删除全部业务码校验时，两条路径的失败响应测试均应报错。
- 如需回滚，整体撤销支付服务校验及配套单测的修复提交，无需回滚数据库。
