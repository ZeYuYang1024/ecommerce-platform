# 退款分页入口离线审查

**结论：通过，需修正覆盖描述。** `RefundLedgerMySqlTest.accessAndBounds` 已在订单令牌为空时直接调用控制器，覆盖会员成功、缺头、重复头和 limit=501。缺口是订单成功、双令牌并存时分别授权、MVC 路由与默认值绑定、JSON 响应及拒绝时账本零交互。

`CheckoutRefundController.refunds` 以字符串接收分页参数，先检查唯一请求头，再校验参数。父 POM 已保留参数名，支付模块已有 standalone MockMvc 用例。直接构造控制器并模拟 `RefundLedger` 可离线验证，无需数据库。

- 固定 `GET /internal/checkout/v2/refunds` 和 `X-Checkout-Token`，配置两个不同的 32 位字母数字令牌。订单省略参数，会员携带单号和分页上界，分别核对 `page(null, 0L, 100)`、`page(orderNo, Long.MAX_VALUE, 500)` 及响应中的 items 和字符串 nextCursor。
- 缺头、错误、重复、匹配非法短配置及未授权叠加坏参数应返回 403。两路授权为或关系，另一合法令牌仍应可用。合法请求头搭配空白或 33 字符单号、负游标、游标 9223372036854775808、limit 为 0 或 501 应返回 400。所有拒绝用例均验证账本零交互。
- 溢出值选 19 位才能触发 long 解析异常，20 位会先被正则拒绝。模拟账本仅验证入口契约，无法证明数据库分页结果或部署配置正确。
