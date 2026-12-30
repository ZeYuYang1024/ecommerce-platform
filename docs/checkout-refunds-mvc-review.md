# 退款查询 MVC 测试设计审查

## 结论

本地基线 `7fec00df` 与 master 一致。方案可行，建议仅新增 `CheckoutRefundControllerTest`。现有 `RefundLedgerMySqlTest.accessAndBounds` 四次直调控制器，覆盖缺失凭据、成功、limit 为 501 和重复凭据，无法验证 HTTP 路由、参数默认值和响应序列化。

支付模块已有 `spring-boot-starter-test` 和 standalone MockMvc 用例，父 POM 启用了参数名保留。可直接构造真实控制器并模拟 `RefundLedger`，无需数据库或外部服务。该方式不覆盖网关和实际配置注入。

## 核心验收

- 在请求中固定 `GET /internal/checkout/v2/refunds` 和 `X-Checkout-Token`，避免测试与生产常量同步变化而漏报契约变更。
- 订单和会员使用不同的合成凭据。分别验证默认参数 `page(null, 0, 100)` 和 32 字符订单号、`Long.MAX_VALUE`、500 的边界组合。每次成功只允许一次精确匹配的账本调用，响应为 200。
- 缺失、错误、重复合法凭据及匹配无效配置的凭据均应返回 403。未授权同时参数非法也应返回 403，验证鉴权优先。
- 合法凭据配空白或超长订单号、负数或溢出游标、0 或 501 或非数字 limit，均应返回 400。所有拒绝场景均验证账本零交互。

## 建议补充

- `CheckoutV2.authorized` 要求配置为 32 至 256 个可见 ASCII 字符，排除逗号。用相同的过短配置和请求值验证拒绝，再验证另一方合法凭据仍可访问。另测单个请求头中以逗号合并两份合法凭据时返回 403。
- 显式传空字符串 cursor 和 limit 应分别回落到 0 和 100。验证 `limit=1` 成功、`limit=01` 被拒绝。使用 `cursor=9223372036854775808` 触发 19 位数字通过格式检查后的解析溢出。
- 返回含明细的模拟页，核对 `data.items` 内容及 `data.nextCursor` 的字符串类型和值，防止字段丢失或游标被序列化为数字。

本次仅静态审查。离线定向 Maven 测试及修改预期后恢复的负对照留待测试实现阶段执行。
