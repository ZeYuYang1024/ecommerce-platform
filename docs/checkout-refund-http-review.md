# 退款证据 HTTP 回归审查（A0）

**结论：A1 可实施。** 基线 `7fec00df` 中，支付模块已有 standalone MockMvc 用例（`PaymentControllerTest.java:36`），可直接构造控制器并模拟 RefundLedger，无需数据库。

## 现有缺口

- `RefundLedgerMySqlTest.java:45,214–221` 依赖 PAYMENT_TEST_PORT，直接调用方法检查状态码，显式传入默认值。未覆盖 MVC 路由、缺省参数绑定、双凭据分别放行和 JSON 序列化。
- `GatewayRouteConfigTest.java:83` 涉及网关路径，未调用支付控制器。支付模块测试中未发现该查询的 HTTP 回归。

## 风险与验收重点

- 依据 `CheckoutV2.java:18–24,308–309`，请求固定使用 `GET /internal/checkout/v2/refunds` 和 `X-Checkout-Token`，避免常量同步变更掩盖契约漂移。两枚假令牌须不同，均用 32–256 个不含逗号的可见 ASCII 字符。校验成功响应的 data.items 和字符串 data.nextCursor。
- 依据 `CheckoutRefundController.java:30–52`，订单令牌省略参数应调用 `page(null, 0L, 100)`，会员令牌传 32 位订单号、Long.MAX_VALUE 和 500，分别核对唯一调用。缺失、错误、重复请求头及双凭据未配置均应返回 403，混入非法参数仍应先拒绝鉴权。
- 已授权时空白或 33 位订单号、非法 cursor、19 位溢出值 `9223372036854775808`、limit 0 或 501 应返回 400。溢出值需通过长度检查才能覆盖解析异常。所有拒绝用例均验证账本零交互。standalone 范围不含真实网关、配置注入及数据库查询。
