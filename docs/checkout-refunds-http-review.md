# 退款证据读取 HTTP 契约审查

基线 `7fec00df`。方案可行。支付模块已有 `spring-boot-starter-test`，父 POM 保留参数名。用 standalone MockMvc 加载真实 `CheckoutRefundController`，模拟 `RefundLedger` 即可离线验证 MVC 绑定及 JSON 响应。

支付模块的 `RefundLedgerMySqlTest.accessAndBounds` 受 `PAYMENT_TEST_PORT` 条件限制，直调仅验证缺头、会员令牌成功、501 和重复头。显式传入分页值会漏掉默认值回归，也未验证路由、响应字段和拒绝时的账本调用。

- 按公共模块 `CheckoutV2` 固定字面量 `GET /internal/checkout/v2/refunds` 和 `X-Checkout-Token`。订单、会员分别使用不同的有效合成令牌。缺失、错误、重复头及无凭据带非法参数均应返回 403。
- 控制器接受任一有效匹配。测无效配置时可提交与短配置相同的值，确保另一配置不匹配，预期 403。启用时配置复用由 `RefundLedger.checkStartup` 拒绝，独立 MVC 测试不覆盖启动检查。
- 成功时核对 `page(null, 0L, 100)`，另测 32 字符订单号、`Long.MAX_VALUE` 和 500 原样透传。用非空字符串断言 `$.data.nextCursor` 的类型和值。建议补测空串分页参数也采用默认值。
- 有效凭据下，空白或 33 字符订单号、非数字游标、19 位溢出值 `9223372036854775808`、limit 为 0 或 501 均应返回 400。所有 400 和 403 均验证账本零交互。
