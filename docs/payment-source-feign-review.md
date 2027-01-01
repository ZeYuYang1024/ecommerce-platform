# 支付退款来源 Feign 契约审查

**结论：通过设计 A，建议补消费者契约测试。** 本地 `7fec00df` 与 `origin/master@a8747a64` 的 `CheckoutSourceClient`、`CheckoutApi`、`LegacyScope`、`CheckoutV2`、`Result` 和 `RefundLedger` 一致。两端均缺少真实来源客户端的请求与解码验证。本地支付测试未引用该客户端，远端 `RefundLedgerSourceTest` 和 `RefundLedgerFullRefundTest` 使用 mock，`ManualRefundConsumerTest` 覆盖另一接口。订单侧 `CheckoutV2MySqlTest` 的无凭据拒绝用例也未经过支付客户端。

## 提供方与验收边界

订单服务 `CheckoutApi.source` 校验唯一令牌值，允许 member、coupon 或 payment 的来源凭据。支付侧对应 `checkout.v2.tokens.payment-order-source`。鉴权失败返回空体 403，按订单号查无记录返回空体 404，成功返回 `Result.ok(LegacyScope.source(...))`。

用 `SpringMvcContract` 解析真实客户端，本地 Feign Client 捕获请求，独立写死预期值，例如 `GET /internal/checkout/v2/sources/C1001`，无查询串和请求体。`X-Checkout-Token` 仅一个值，使用 32–256 位不含逗号的可见 ASCII 合成令牌。两种空体错误均应抛出保留原状态的 `FeignException`。

## 固定 JSON 样本

用 `SpringDecoder` 核对 `code=200`、`message=success` 和类型为 `CheckoutV2.Source` 的 data。订单号非空，用户 ID 为正，逐项断言以下两组字段，覆盖 `RefundLedger.verify` 接受的两类来源。

- V2 取 ACCEPTED、COMMIT，intentId 非空，decisionVersion 非负，generation 取 null。积分和券 ID 取正值，assetHashes 中 POINTS、COUPON 分别使用不同的 64 位小写十六进制串。
- LEGACY 取 CREATED，generation 非空，intentId、decision、decisionVersion 和 userCouponId 取 null，points 取 0，assetHashes 取空对象。
