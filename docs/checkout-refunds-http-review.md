# 退款补查 HTTP 测试审查

基线 `7fec00df`，设计可行。`RefundLedgerMySqlTest.accessAndBounds` 受 `PAYMENT_TEST_PORT` 限制，直调仅覆盖缺头、会员成功、501 和重复同值头。网关路由测试也未验证支付端参数绑定。建议用 standalone MockMvc、真实 `CheckoutRefundController` 和模拟 `RefundLedger`，独立固定 `GET /internal/checkout/v2/refunds` 与 `X-Checkout-Token`。

- 鉴权先行。订单和会员各用不同的合规假值分别成功。缺头、错误值、重复同值或同时提交两个有效值均应返回 403，至少一例叠加非法分页。用与无效配置相同的短值请求验证拒绝，同时确认另一路有效凭据仍可用。
- 成功时核对一次账本调用。省略参数应传入 `page(null, 0L, 100)`，显式边界为 32 字符订单号、`Long.MAX_VALUE` 和 500。让账本返回与请求不同的字符串游标，核对 `$.data.nextCursor`。
- 持有效凭据逐项验证 400。订单号取空白或 33 字符，游标取负数、20 个零和 19 位溢出值 `9223372036854775808`，limit 取 `01`、`0` 和 `501`。空串 cursor 和 limit 会绑定默认值。所有 400、403 均断言账本零交互。
