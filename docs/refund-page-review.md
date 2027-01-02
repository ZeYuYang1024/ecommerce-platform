# 支付退款分页 HTTP 审查

基线 `7fec00df` 存在覆盖缺口，建议按 B、C 补测。支付模块未发现针对 `GET /internal/checkout/v2/refunds` 的 HTTP 用例。`RefundLedgerMySqlTest.accessAndBounds` 直接调用控制器，仅核对缺头、会员凭据成功、limit=501 和重复头的状态码。手传分页值绕过了 Spring 绑定，也未验证响应 JSON 或拒绝时的账本访问。

建议用 standalone MockMvc 和模拟的 RefundLedger 离线验证，无需数据库、真实凭据或生产改动。

- 分别用两个不同的合法合成凭据验证订单和会员调用成功。缺失、错误、重复的 X-Checkout-Token、两端均未配置及错误凭据叠加非法参数均应返回 403。重复头用同一合法值发送两次，以单独验证数量限制。
- 省略参数时核对 page(null, 0, 100)，再组合 32 字符订单号、Long.MAX_VALUE 和 limit=500 核对实参。两次均检查 200、成功标识、items 和字符串 nextCursor。
- 用合法凭据逐项验证空白或超长订单号、负游标、溢出游标、limit=0 或 501 返回 400。溢出值用 9223372036854775808，确保通过位数检查并触发解析异常。所有 400 和 403 均断言账本零交互。
