# 会员退款分页 Feign 契约审查

**结论：通过。** 在 `f325b41b`，支付端 `CheckoutRefundControllerTest` 已覆盖 MVC，订单端 `CheckoutRefundConsumerTest` 验证的是订单客户端。会员端 `MemberLedgerTest` 和 `MemberOutcomeHttpTest` 模拟了 `CheckoutPayments`，无法发现该接口的请求注解或响应泛型回归。

`CheckoutDriver.page` 调用 `refunds(order, cursor, 100, token)`，令牌位于末位，与订单接口顺序不同。建议仅新增会员 `CheckoutPaymentsContractTest`，用 SpringMvcContract 和内存 Client 驱动真实会员代理，核对以下契约。

- 请求为 `GET /internal/checkout/v2/refunds`，仅一个 `X-Checkout-Token` 值且与传入值一致。逐项比对完整查询参数及重复次数。全局扫描省略 orderNo，按单补偿携带单号，null 游标省略，显式 0 和续页游标保留，均带 limit=100。
- Jackson 按代理传入的实际返回类型解码，核对成功的 `Result<RefundPage>`、支付号、退款号、订单号、用户、三项金额、退款枚举、状态、时间、关联、原消息及 nextCursor。末页应为项目空列表且 nextCursor 为 null。

方案可离线执行。代理测试中令牌和页大小由测试传入，无法验证驱动选取配置或生产解码器装配。
