# 管理员手工退款 HTTP 回归审查（A）

**可实施。** 支付模块的 AdminPaymentControllerTest 和 AdminPaymentControllerValidationTest 仅覆盖 Outbox。服务层退款校验和消息测试无法发现管理员路由串用、参数丢失或响应字段遗漏。

AdminPaymentController 第 71–85 行的共同前缀为 `/api/v1/admin/payment/{orderNo}`。

| 方法与后缀 | PaymentService 调用 | 响应 data |
| --- | --- | --- |
| POST `/refund` | refund(orderNo, request) | PaymentVO |
| POST `/refund-after-shipment` | refundAfterShipment(orderNo, request) | PaymentVO |
| GET `/refund-requests/{requestId}` | manualRefundResult(orderNo, requestId) | status、refundNo、failureReason |

建议沿用独立 MockMvc 和真实 GlobalExceptionHandler，仅模拟 PaymentService。两条 POST 分别捕获并核对订单号、reason、amount、clientRequestId，验证目标方法仅调用一次且无其他调用。仅传 reason 时后两项应为 null。GET 用不同的订单号和请求键检查顺序。成功用例同时断言 HTTP 状态、业务码和返回数据。

两条 POST 均使用 @Valid RefundRequest。每次只改变一项，覆盖空白或超过 256 字符的 reason、低于 0.01 或超过 8 位整数或 2 位小数的 amount、含非法字符或超过 64 字符的 clientRequestId。断言 HTTP 400、业务码 400、错误包含字段名且服务零调用，避免误把 JSON 解析失败当成校验通过。

此范围仅验证 HTTP 契约，无法证明网关鉴权、实际幂等或资金处理正确。建议离线回归时临时互换 POST 委派，确认测试失败后恢复并复测。
