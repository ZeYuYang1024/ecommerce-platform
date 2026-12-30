# 商家退款 HTTP 入口审查（7fec00df）

可复用现有 standalone MockMvc、真实 GlobalExceptionHandler 和模拟的 PaymentService 离线验证。PaymentServiceImplTest.MerchantRefundTests 已覆盖归属校验及调用顺序，但无法发现控制器误用普通退款方法。以下路径均相对 `/api/v1/admin/merchant/payment/{orderNo}`。

- GET `/refund-requests/{requestId}` 在支付测试中缺少覆盖。商家头、订单号、请求号取不同值，精确验证 `manualRefundResultByMerchant(merchantId, orderNo, requestId)`，断言 HTTP 和业务码均为 200 以及 data 下的 status、refundNo、failureReason。
- POST `/refund` 已有 MerchantPaymentControllerTest.shouldRefundMerchantPayment，直接加强该用例，核对 `refundByMerchant(merchantId, orderNo, request)` 的请求内容。两个成功用例均验证仅调用一次且无其他服务交互。
- 两条路由各测缺失和非数字 `X-Merchant-Id`，均要求 `verifyNoInteractions(paymentService)`。POST 使用有效体，如 `{"reason":"merchant refund","amount":1.00}`，避免重复已有的金额校验。零和负数可绑定为 Long，不能用于模拟转换失败。

按当前异常处理静态判断，缺头触发 MissingRequestHeaderException，经 ErrorResponse 返回 HTTP 400、code 400。非数字触发 MethodArgumentTypeMismatchException，落入通用异常兜底，预计 HTTP 500、code 500。测试应核实实际响应，避免统一断言 400。500 是现有错误映射风险，本轮只验证入口拒绝和服务零调用，不调整生产行为。
