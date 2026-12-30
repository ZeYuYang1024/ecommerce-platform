# 商家退款结果 GET 审查（A）

基线 `7fec00d` 的 `MerchantPaymentController` 正确将必填的 `X-Merchant-Id`（Long）和两个路径值传给 `manualRefundResultByMerchant(merchantId, orderNo, requestId)`。商家控制器测试仅覆盖列表、退款 POST 和金额校验。`76668f4` 的 `AdminRefundHttpTest` 只验证管理员入口，无法发现商家 GET 误调两参数 `manualRefundResult` 的回归。

`PaymentServiceImplTest` 已验证先检查整单归属，拒绝时不查 Outbox，通过后才查结果。归属响应为空、业务码非 200 或数据非 true 时，服务抛出 `BusinessException(PAYMENT_NOT_FOUND)`。`GlobalExceptionHandler` 返回 HTTP 200、业务码 50010001、消息“支付记录不存在”，响应省略 `data`。退款状态 `FAILED` 仍是查询成功，业务码为 200。

建议为 `GET /api/v1/admin/merchant/payment/{orderNo}/refund-requests/{requestId}` 补独立 MockMvc 测试，变换商家头和路径值，逐项验证三参数调用且未调用管理员方法，检查成功与失败的 `status`、`refundNo`、`failureReason` 及空值，并验证越权响应无退款数据。

缺头和非数字头均在参数绑定阶段被拒绝。缺头异常按 `ErrorResponse` 返回 400，类型转换异常可能落入通用 500 分支。两者应验证请求被拒绝且服务零调用，避免将 500 固化为接口约定。
