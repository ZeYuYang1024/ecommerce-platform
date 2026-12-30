# 退款流水 HTTP 回归审查（A）

基线 `7fec00df`。支付端缺少经 MVC 分发的查询回归，建议按计划补测。

- `RefundLedgerMySqlTest:213` 的 `accessAndBounds` 受 `PAYMENT_TEST_PORT` 限制，直接调用控制器，仅检查缺头、会员成功、501 和重复头的状态码。手传 0、100 无法验证默认绑定。`GatewayRouteConfigTest:83` 只覆盖网关路由。
- `CheckoutV2:13–25` 与 `CheckoutRefundController.refunds` 约定 GET `/internal/checkout/v2/refunds`、单个 `X-Checkout-Token`。测试写死路径和头名，避免常量同步变更掩盖契约漂移。订单、会员用不同有效值分别请求。配置须为 32–256 位可见 ASCII 且不含逗号。验证无效配置时提交同值短串，另一凭据不得匹配。
- 参考 `PaymentControllerTest:36`，standalone MockMvc 可直接构造真实控制器并模拟 `RefundLedger`，无需数据库。验证 `page(null, 0L, 100)` 和 32 字符订单号、`Long.MAX_VALUE`、500 的精确传参，检查响应 `data.items` 和 `data.nextCursor`。
- 缺头、错值、重复有效头、无效配置应返回 403，叠加非法参数验证鉴权优先。有效凭据下分别用空白或 33 字符订单号、负游标或 19 位溢出值 `9223372036854775808`、限制 0 或 501 验证 400。每个拒绝用例均断言账本零交互。此范围不验证生产过滤器、数据库分页或灰度联调。
