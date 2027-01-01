# 退款分页 MVC 覆盖审查

基线 `7fec00df`，未发现设计阻塞。支付模块已有 standalone MockMvc 用例，可直接构造 `CheckoutRefundController` 并模拟 `RefundLedger`，无需数据库或生产改动。

`RefundLedgerMySqlTest.accessAndBounds` 直调方法，只验证缺令牌、会员令牌成功、limit 501 和重复令牌的状态码。手传 "0" 和 "100" 无法验证 GET `/internal/checkout/v2/refunds` 的路由、默认绑定和响应序列化。

建议补齐以下断言。

- 分别用两个不同的有效令牌访问。两项配置独立授权，某项无效时用该无效值请求应得 403，另一项有效令牌仍可用。缺失、错误、重复及混合多值头均应得 403，叠加非法参数验证鉴权优先。
- 省略参数验证 `page(null, 0L, 100)`，再验证 32 字符订单号、`Long.MAX_VALUE` 和 500 原样传入。断言 `$.data.nextCursor` 为模拟返回的字符串。
- 有效令牌下分别验证空白或 33 字符订单号、负游标、19 位溢出值 `9223372036854775808`、limit 为 0、501 或非数字时返回 400。所有 400 和 403 用例均验证账本零交互。
