# 退款凭据分页接口独立审查

**结论：通过，建议按 A1、A2 补 HTTP 回归。** 基线 `7fec00df`。建议把非空页放在默认请求上。真实 `RefundLedger.page` 只查 `a.id > cursor`，最大长整型游标应返回空页。这样既能验证数据传输，也能保持边界样例符合查询语义。

## 已有覆盖与缺口

支付模块的 `RefundLedgerMySqlTest.accessAndBounds` 直接调用控制器，手传三个参数，仅检查缺头、会员令牌成功、501 和重复头的状态码。该类还有账本分页及 JSON 往返测试。网关的 `GatewayRouteConfigTest` 涉及该路径，但这些测试均无法验证支付端 MVC 映射、参数默认值、完整响应封装或拒绝时账本零调用。

用 standalone MockMvc 加载真实 `CheckoutRefundController`，仅模拟 `RefundLedger`。请求直接写 `GET /internal/checkout/v2/refunds` 和 `X-Checkout-Token`，防止与 `CheckoutV2` 常量同步变化而漏报。该层不验证配置注入、全局过滤器或 SQL。

## 绑定与拒绝条件

根 POM 启用 `parameters`，三个未显式命名的 `@RequestParam` 依赖方法参数名。均按字符串绑定，缺省或空串的 cursor、limit 分别取 0、100。orderNo 缺省为 null，显式空串则拒绝。

| 请求 | 预期 |
| --- | --- |
| 订单令牌，无查询参数 | 200，恰好一次 `page(null, 0L, 100)` |
| 会员令牌，32 字符 orderNo、cursor=9223372036854775807、limit=500 | 200，恰好一次 `page(原订单号, Long.MAX_VALUE, 500)` |
| 缺头、错误值、两个相同合法头、两个不同合法头、两项配置均空时提交令牌 | 各 403 |
| 错误令牌同时带 limit=0 | 403，验证鉴权优先 |
| 合法令牌，分别传空白或 33 字符订单号、cursor=-1 或 9223372036854775808、limit=0、501 或 abc | 各 400 |

`CheckoutV2.authorized` 要求配置为 32 至 256 个可见 ASCII 字符（排除空格和逗号），逐字节匹配。两项配置使用不同虚拟值，分别单头请求。重复头要提交两个独立值。建议另测空配置与空头值相遇，防止空串相等放行。

cursor 允许 1 至 19 位 ASCII 数字，19 位溢出样例可触发解析异常分支。limit 要求 1 至 3 位、首位非零且不超过 500。每个拒绝用例单独验证空响应体及 `verifyNoInteractions(ledger)`，成功用例核对实参并排除额外调用。

## 响应断言

依据 `Result.ok` 和 `CheckoutV2.RefundPage`，核对 HTTP 200、JSON、顶层 `code=200` 和 `message="success"`。默认页检查 `data.items` 数量、首项退款号、订单号、退款金额、状态和关联请求键，并断言 `data.nextCursor` 为预设字符串。末页检查空数组及无非空游标，避免绑定 null 字段的序列化策略。

使用真实 `RefundEvidence`。可取实付、本次和累计均为 10.00，类型 FULL、状态 SUCCESS，提供正用户 ID、固定 Instant、非空支付号、退款号、订单号及原始消息。关联列表至少含一个 requestKey 和 origin 非空的 Association。

本次为本地静态审查。后续在隔离副本中分别改变默认值、放宽重复头检查、移除上限或丢弃响应数据，确认对应断言失败，再对原版离线复测。
