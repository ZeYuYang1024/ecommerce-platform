# 退款证据查询 HTTP 审查

基线 `7fec00df`。建议按计划补支付侧 standalone MockMvc 测试。订单侧 `CheckoutPeers` 和会员侧 `CheckoutPayments` 共用 `GET /internal/checkout/v2/refunds`。支付模块已有 Spring Boot 测试依赖，父 POM 保留参数名，可用真实 `CheckoutRefundController` 和模拟的 `RefundLedger` 验证 MVC 绑定，无需启动数据库。

## 覆盖缺口

`RefundLedgerMySqlTest.accessAndBounds` 直调控制器，显式传入分页值，只检查缺头、会员凭证成功、limit 为 501 和重复头的状态码。`GatewayRouteConfigTest` 检查网关路由，`scripts/checkout-v2/run.py` 检查退款事件等流程，`build.sh` 跳过测试。上述检查均未锁定支付端的 HTTP 默认值、响应字段和拒绝时的账本调用。

## 验收建议

- 固定路径及 `X-Checkout-Token` 字面量，配置两个不同的有效凭证。分别验证无参调用 `page(null, 0, 100)` 和 32 字符订单号、`Long.MAX_VALUE`、500 的精确传参，断言 200、非空 `data.items` 中的退款号及字符串 `data.nextCursor`。
- 缺头、错误、重复、与无效配置相同的短凭证，以及未授权同时带非法参数均应返回 403。另一个凭证仍可独立授权，避免将单项配置无效误判为全局拒绝。
- 有效授权下，空白或 33 字符订单号、负游标或 `9223372036854775808`、limit 为 0、501 或非数字均应返回 400。19 位溢出值可触发解析异常分支。每个拒绝用例都应验证账本零交互。

本次为静态审查。新增测试需单独离线运行并核对 Surefire 报告，结论仅限 MVC 边界。
