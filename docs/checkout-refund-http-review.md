# 退款查询 HTTP 测试审查

**结论（7fec00df）** 设计 B 可行。支付模块已有 `PaymentControllerTest` 使用 standalone MockMvc。直接构造控制器并注入模拟的 `RefundLedger` 即可验证 HTTP 契约，无需数据库或运行时代码改动。

## 现有证据

- `CheckoutV2.java:13–25,308–309` 与 `CheckoutRefundController.java:30–52` 定义了 `GET /internal/checkout/v2/refunds`。控制器先检查唯一的 `X-Checkout-Token`，订单或会员凭据匹配即可，再校验参数并调用 `ledger.page`。配置令牌须为 32–256 个非空格可打印 ASCII 字符，排除逗号。
- `RefundLedgerMySqlTest.java:45,213–223` 的 `accessAndBounds` 依赖 `PAYMENT_TEST_PORT`，用模拟请求直接调用方法，仅检查缺头、会员成功、限制 501 和重复头的状态码。手传 0 和 100 无法验证 MVC 默认绑定。`GatewayRouteConfigTest.java:80–89` 只验证网关不路由该路径。未发现支付端该接口的 MockMvc 回归。

## 建议补测

- 用不同的合规假令牌分别验证订单、会员请求返回 200。精确核对默认参数 `(null, 0, 100)` 和边界参数 `(32 字符订单号, Long.MAX_VALUE, 500)`。按 `Result.ok` 断言 JSON 的 `code=200`、`message=success`、`data.items` 和字符串 `data.nextCursor`。
- 缺头、错误或重复令牌、两项配置均为空应返回 403，鉴权失败同时带非法参数仍应返回 403。
- 鉴权有效时，空白或 33 字符订单号、负游标或 `9223372036854775808`、限制为 0、非数字或 501 均应返回 400。所有拒绝场景均用 `verifyNoInteractions(ledger)` 验证。
