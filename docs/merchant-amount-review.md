# 商家手工退款金额审查（03085d47）

建议仅扩展 `MerchantPaymentControllerValidationTest`。商家入口 `POST /api/v1/admin/merchant/payment/{orderNo}/refund` 独立绑定 `@Valid RefundRequest`。金额可省略，最小值为 0.01，整数最多 8 位、小数最多 2 位。`PaymentServiceImpl.requestManualRefund` 会把省略的金额以 null 传给订单服务，显式零必须拒绝。

## 覆盖与去重

- `AdminRefundHttpTest` 覆盖共享 DTO 的金额边界，但只走管理员入口，无法发现商家入口漏掉校验。
- `MerchantPaymentControllerTest` 已断言 12.34 精确透传。省略金额的用例只检查原因和请求 ID，缺少金额为 null 的断言。`MerchantRefundOwnershipHttpTest` 使用 12.34 检查归属。
- 商家校验测试已有零金额拒绝断言，可并入参数化用例，保留原断言，避免重复。

## 建议验收

复用 standalone MockMvc 和 GlobalExceptionHandler，使用原始 JSON，其他字段保持合法。省略 amount、传入 0.01 或 99999999.99 时，断言成功并按商家 ID 和订单号捕获服务入参，分别核对 null 或精确 BigDecimal。传入 0、1.251 或 100000000 时，断言 HTTP 状态和业务码均为 400、消息包含 amount、支付服务零交互。后两项分别检验小数位和整数位限制。

成功仅说明请求通过绑定与校验。实际退款还需检查订单归属、实付金额及订单服务响应。
