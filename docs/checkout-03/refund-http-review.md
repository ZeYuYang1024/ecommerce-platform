# 退款查询 HTTP 契约复核 A

基线 `7fec00df`，建议按 B、C 补充 standalone MockMvc 测试。支付模块的 `RefundLedgerMySqlTest.accessAndBounds`（第 214–221 行）直接调用控制器，仅检查缺头、会员令牌成功、limit 501 和重复头的状态码。未覆盖 GET 路由、默认值绑定、响应 JSON 或拒绝时账本是否被调用。

- **成功路径**　请求 `GET /internal/checkout/v2/refunds`，分别使用不同的订单和会员令牌。核对 `RefundLedger.page(null, 0L, 100)` 与显式订单号、`Long.MAX_VALUE`、500 两组调用，断言 HTTP 200、`code=200`、`message=success`、非空样例的 `data.items` 内容和字符串 `data.nextCursor`。
- **鉴权优先**　`CheckoutRefundController` 要求恰好一个 `X-Checkout-Token` 值。`CheckoutV2.authorized` 要求配置值为 32–256 个可见 ASCII 字符（排除空格和逗号），且与请求值完全一致。任一配置匹配即可。缺头、错误、重复、两项均未配置及错误令牌叠加非法参数均应返回 403。
- **参数边界**　鉴权通过后，空白或超过 32 字符的订单号、非数字游标、19 位溢出值 `9223372036854775808`、limit 0 或 501 均应返回 400。空字符串 cursor 和 limit 会触发 Spring 默认值，不能用来测试格式错误。所有 403 和 400 用例均应断言 `verifyNoInteractions(ledger)`。
