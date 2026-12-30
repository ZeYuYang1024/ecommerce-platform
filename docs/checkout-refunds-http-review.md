# 退款凭证查询 HTTP 测试设计审查

**结论：通过。** 基线 `7fec00df` 上存在支付服务 HTTP 入口的覆盖缺口。建议按设计新增支付模块的独立 MockMvc 测试，保留既有数据库测试。改动范围限于本审查文档和支付测试。本次仅完成设计复核，未执行新增用例或变异验证。

## 源码与既有覆盖

- [CheckoutRefundController.refunds](../ecommerce-payment/src/main/java/com/ecommerce/payment/controller/CheckoutRefundController.java#L30) 先枚举请求头并鉴权，再校验三个字符串参数，最后调用 `RefundLedger.page`。[CheckoutV2](../ecommerce-common/src/main/java/com/ecommerce/common/checkout/CheckoutV2.java#L13) 定义路径、头名和凭据规则。请求应独立写明 `GET /internal/checkout/v2/refunds` 和 `X-Checkout-Token`，避免测试与实现共用常量而同步漂移。
- [RefundLedgerMySqlTest.accessAndBounds](../ecommerce-payment/src/test/java/com/ecommerce/payment/service/impl/RefundLedgerMySqlTest.java#L213) 受 `PAYMENT_TEST_PORT` 条件限制。它直接传入参数，检查缺头、会员成功、limit 为 501、重复同值头的状态码。即使路径改错、默认值丢失或拒绝前读取了账本，这些断言也可能通过。
- 基线已包含 `de8e8e25` 的商家手工退款及结果查询测试。网关的 `GatewayRouteConfigTest` 检查外部路由隔离。两者均未通过支付 MVC 分发该内部查询。
- 支付模块已有 `AdminPaymentControllerValidationTest` 使用 standalone MockMvc。根 POM 启用 Java 21 和参数名保留，支持当前未显式命名的 `@RequestParam`。直接构造控制器并注入 mock 可避开 [RefundLedger](../ecommerce-payment/src/main/java/com/ecommerce/payment/service/RefundLedger.java) 构造时的数据库检查。

## 建议验收矩阵

每例使用独立 mock。成功时核对 HTTP 200、业务 `code=200`、精确参数、一次调用及无额外交互。每个拒绝请求单独断言状态和 `verifyNoInteractions(ledger)`。

| 请求条件 | 预期 |
| --- | --- |
| 订单凭据，省略全部查询参数 | `page(null, 0L, 100)`，返回非空凭证页，检查 `data.items[0].refundNo`、订单号、关联请求键及字符串 `data.nextCursor` |
| 会员凭据，32 字符 orderNo、cursor 为 9223372036854775807、limit 为 500 | `page(orderNo, Long.MAX_VALUE, 500)`，可返回空末页并校验空数组 |
| 缺头、错误凭据、同一有效头值两次、订单和会员有效值各一次、两项配置均为空且传空值 | 分例返回 403，重复头以两个值送入同名头 |
| 错误凭据同时携带非数字 cursor 或 limit | 403，防止提前数值绑定或参数校验抢先返回 400 |
| 合法凭据，orderNo 仅空白或长 33 字符 | 分例返回 400 |
| 合法凭据，cursor 为 -1、非数字或 9223372036854775808 | 分例返回 400，19 位溢出值可实际进入 parseLong 异常分支 |
| 合法凭据，limit 为 0、非数字或 501 | 分例返回 400 |

## 风险和验证边界

- 两个合成凭据须互异，分别使用 32 至 256 个可打印、非空格且不含逗号的 ASCII 字符。错误值也用同长度不同内容。禁用场景让配置与传值同为空，可辨别误用简单相等比较。控制器没有直接读取启用开关，配置注入及启动保护仍需另测。
- 数字参数带 `defaultValue`，空串会应用默认值，不能当作非数字反例。建议补充 20 位全零 cursor 和 `01` limit，分别区分长度和前导零规则。每次只改变一个非法字段，避免其他校验掩盖缺陷。
- [RefundEvidence](../ecommerce-common/src/main/java/com/ecommerce/common/checkout/CheckoutV2.java#L267) 要求成功状态、非空关联和一致的金额关系。可用全额退款、三项金额相等的合成记录。避免锁定 standalone 下的时间格式或空字段输出策略。
- 后续离线定向运行时核对支付模块 Surefire 报告中目标类实际执行且零跳过。隔离修改默认页大小、放宽重复头检查、在拒绝前调用账本，逐项确认对应测试因断言失败，再还原复测。仅凭构建成功无法排除测试未被选中。
- 本方案覆盖支付 MVC 映射、绑定、响应及账本调用边界。真实代理的头合并、网关、SQL 分页、V12 迁移和跨服务联调均在范围外，无需连接生产环境。
