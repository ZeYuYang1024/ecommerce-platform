# 退款证据查询 MVC 设计审查

基线 `7fec00df16f062d561748505f2eccf89cd4b8b4e`。静态核对计划 A、B 后，未发现阻塞项。建议按 B 增加支付模块独立测试，保留原 MySQL 用例。本次未运行测试，离线构建及执行结果待 C 验证。

## A 现有覆盖与缺口

- `ecommerce-common` 的 `CheckoutV2.ROOT/REFUNDS/TOKEN` 与支付端 `CheckoutRefundController.refunds` 确定接口为 `GET /internal/checkout/v2/refunds`，请求头为 `X-Checkout-Token`。订单端 `CheckoutPeers` 和会员端 `CheckoutPayments` 都引用 `REFUNDS` 并接收 `Result<RefundPage>`。测试应写死路径、头名与查询参数名，避免共享常量改动时断言同步漂移。
- 支付端 `RefundLedgerMySqlTest.accessAndBounds` 受类级 `PAYMENT_TEST_PORT` 条件限制。它只配置会员令牌，使用同一 MockHttpServletRequest 直调四次，检查缺头 403、有效头 200、limit=501 返回 400、重复头 403。默认值由测试直接传入，未验证 MVC 绑定、订单令牌、响应序列化或拒绝时的账本调用。
- `GatewayRouteConfigTest` 涉及该路径，覆盖网关路由。基线 Java 测试中未找到同一支付控制器的 MockMvc 用例。standalone 测试覆盖控制器边界，网关过滤、生产配置注入、Feign 联调和 SQL 分页仍需各自验证。

## B 建议验收矩阵

用 `standaloneSetup` 装配真实控制器，每例新建模拟 `RefundLedger`。构造器依次接收订单、会员令牌。按 `CheckoutV2.authorized` 的规则，使用两个不同的 32 位 ASCII 字母串，错误令牌也应满足格式。正常场景同时配置两者，每次只发一个值。

| 请求 | 预期 |
| --- | --- |
| 订单令牌，省略全部查询参数 | 200，仅调用一次 `page(null, 0L, 100)` |
| 会员令牌，32 位 ASCII 订单号、cursor=9223372036854775807、limit=500 | 200，仅调用一次 `page(原订单号, Long.MAX_VALUE, 500)` |
| 缺头、错误令牌、同值重复头、两项配置均为空但提供格式有效的令牌 | 分例返回 403 |
| 错误令牌且 cursor=abc | 403，锁定鉴权优先级 |
| 有效令牌，orderNo 为纯空格或 33 位 | 分例返回 400 |
| 有效令牌，cursor 为 abc 或 9223372036854775808 | 分例返回 400，分别覆盖正则拒绝与 19 位数字解析溢出 |
| 有效令牌，limit 为 0、501 或 01 | 分例返回 400 |

成功时精确验证参数并检查无额外交互。所有拒绝用例都应执行 `verifyNoInteractions(ledger)`。重复头应传入两个独立值，建议再测两个不同的有效令牌同发。控制器按头值数量拒绝，逗号拼接不能证明这一分支。

### 响应与易错点

- 按 `Result.ok` 验证 JSON 的 `$.code=200`、`$.message="success"`。默认查询模拟有后续页，断言 `$.data.nextCursor` 为预设字符串及 `$.data.items[0]` 的 paymentNo、refundNo、orderNo、refundStatus。按 `RefundLedger.page` 的 `id > cursor` 语义，最大游标用空列表和 null 游标，断言空 items，避免构造不可能的下一页。
- 使用真实 `RefundEvidence` 样本。构造器要求正用户 ID、SUCCESS、非空关联列表、时间和原始消息等。全额样本可让支付、退款和累计金额相等且为正，类型用 FULL。
- 控制器的三个 `@RequestParam` 均依赖编译参数名，根 POM 已配置 `parameters=true`。cursor、limit 为空串时 MVC 会应用默认值。cursor 允许前导零，limit 禁止。不要将这些输入混作同一类错误。
