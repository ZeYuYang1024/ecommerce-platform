# 支付前订单快照 Feign 消费端审查

分别检索两份本地 Git 对象中的支付测试，均缺少真实 `OrderClient.getOrderByOrderNo` 的请求绑定和响应解码验证。

- 本地 `7fec00df` 的支付端 SpringMvcContract 用例仅覆盖商家归属。
- 远端基线 `d0bbec28` 另有手工退款和结账来源用例。两版的 `PaymentServiceImplTest`、`RefundLedgerMySqlTest` 都直接模拟快照调用返回值，绕过 Feign。

两版的 `OrderInternalController.internalGetByOrderNo` 均调用 `internalApi.paymentSnapshot`。按订单端 `OrderSagaFlowContractTest` 复用 `ecommerce-order/src/test/resources/order-phase1/http/` 下的原始响应，两版样本一致。

## 回归断言

用 SpringMvcContract 驱动支付端真实接口，内存 Client 捕获 `GET /api/v1/internal/orders/no/CE0491A927DFA8F556DEBED0371FD684`，无请求体，查询串仅含一次 `userId`。两例均返回 HTTP 200，使用公共 JacksonConfig 和 Feign 传入的泛型解码为 `Result<OrderInternalVO>`。

- `userId=55` → `payment-projection.json`。断言业务码 200、消息 `success`、单号与路径一致。字符串 ID 精确转为 `2136528906239479808L` 和 `55L`，`totalAmount` 数值为 20.00，`status` 为 0，`paymentExpiresAt` 解析为本地时间 `2026-12-25 18:56:00`。
- `userId=42` → `payment-other-buyer.json`。断言业务失败，码 404，消息 `order not found`，缺失的 `data` 解码为 null。
