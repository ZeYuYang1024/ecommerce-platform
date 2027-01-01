# 管理端退款 HTTP 契约审查

**结论：设计可行，建议在迁移前补齐控制器测试。** 基线 `7fec00df` 的 `AdminPaymentController` 已分别委派普通退款和发货后退款。支付模块的 `AdminPaymentControllerTest` 与 `AdminPaymentControllerValidationTest` 均只覆盖 Outbox，无法发现发货后退款误调普通退款、查询参数互换或退款校验失效。

## 成功路径

用 standalone MockMvc、真实 Bean Validation、公共模块的 `GlobalExceptionHandler` 和模拟的 `PaymentService`。固定以下公开路径，每次请求只允许表中调用一次，并用 `verifyNoMoreInteractions` 排除额外调用。成功均断言 HTTP 200 和 `$.code == 200`。

| 请求 | PaymentService 调用 |
| --- | --- |
| POST `/api/v1/admin/payment/{orderNo}/refund` | `refund(orderNo, request)` |
| POST `/api/v1/admin/payment/{orderNo}/refund-after-shipment` | `refundAfterShipment(orderNo, request)` |
| GET `/api/v1/admin/payment/{orderNo}/refund-requests/{requestId}` | `manualRefundResult(orderNo, requestId)` |

两条 POST 各测完整 JSON 和仅传 `reason`。核对路径订单号及捕获的 `RefundRequest` 中的 `reason`、`amount`（按 BigDecimal 数值比较）、`clientRequestId`，缺省时后两项均为 null。两路返回不同的 `PaymentVO`，核对 `$.data` 中的 `paymentNo`、`orderNo` 和 `status`。GET 使用不同的订单号和请求号，按顺序验证入参，逐项断言 `ManualRefundResult` 的 `status`、`refundNo`、`failureReason`，用非空值防止漏字段。

## 拒绝路径与边界

两条 POST 各用合法 JSON 单独引入一项错误，共六例。每例确认 `@Valid` 触发 `MethodArgumentNotValidException`、HTTP 400、`$.code == 400` 和 `verifyNoInteractions(paymentService)`。检查 `$.message` 的字段前缀，避免依赖默认译文或误把 JSON 解析失败当作校验成功。

| 字段 | 实际约束 | 非法值与消息断言 |
| --- | --- | --- |
| reason | 非空白，最长 256 字符 | 纯空格，前缀 `reason:` |
| amount | 至少 0.01，整数最多 8 位、小数最多 2 位 | 数字 0，精确匹配 `amount: amount must be greater than 0` |
| clientRequestId | `[A-Za-z0-9_-]{1,64}` | `bad/id`，前缀 `clientRequestId:` |

仅限本地离线验证。后续应确认临时错路由及移除校验均使对应测试失败，恢复后重跑模块回归。本审查未执行变异或回归，控制器测试也无法证明网关鉴权、真实退款状态流转或持久化正确。
