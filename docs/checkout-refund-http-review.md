# 退款证据查询 HTTP 回归审查

**基线 7fec00df，放行新增本地测试。** 支付模块的 `RefundLedgerMySqlTest.accessAndBounds` 直接调用控制器，只断言缺头、会员令牌成功、limit=501 和重复头四种状态。它手传分页值，无法发现路由、请求头名称、默认绑定或响应序列化变化，也未验证拒绝时是否查账。

支付模块已有 starter-test，父 POM 保留参数名。可用 standalone MockMvc 加载真实 `CheckoutRefundController`，模拟 `RefundLedger`，固定请求 `GET /internal/checkout/v2/refunds` 和 `X-Checkout-Token`。

- 分别只配置订单或会员令牌，使用不同的 32 位字母串。断言 HTTP 200、code=200、message=success、data.items 和字符串 data.nextCursor。每例只调用一次 page，分别核对 (null, 0, 100) 和 (32 字符订单号, Long.MAX_VALUE, 500)。
- 缺头、错误、重复、两项配置均空，以及未授权同时参数非法均应返回 403。控制器先验令牌，再校验字符串参数。
- 授权后，空白或 33 字符订单号、负游标、19 位溢出值 9223372036854775808、limit 为 0 或 501 均应返回 400。所有拒绝用例须验证账本零交互。

本次仅审查测试设计。新增用例及变异复测待执行，范围不含网关、数据库联调或生产放行。
