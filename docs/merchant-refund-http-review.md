# 商家手工退款 HTTP 设计复核

**通过**（基线 `7fec00d`）。建议仅扩展 `MerchantPaymentControllerTest`。现有 POST 用同一 DTO 序列化请求，只填原因，且用 `any(RefundRequest.class)` 验参，字段改名或丢失仍可能通过。独立校验测试只覆盖零金额，支付模块未见退款结果 GET 路由测试。`PaymentServiceImplTest.MerchantRefundTests` 已验证归属检查先于退款和查询，但直接调用服务绕过了 MVC 绑定。

## 建议验收

沿用 standalone MockMvc、`GlobalExceptionHandler` 和模拟服务。以 `/api/v1/admin/merchant/payment/{orderNo}` 为前缀，商家头、订单号和请求号分别取不同值。成功时均断言 HTTP 200 和 `code=200`。

- POST `/refund` 用独立 JSON 字面量，核对 `refundByMerchant` 的商家、订单和捕获的 `clientRequestId`、`amount`、`reason`。断言返回的 PaymentVO 订单和支付状态。提交成功不能推断退款已完成。
- GET `/refund-requests/{requestId}` 按顺序核对 `manualRefundResultByMerchant` 三个参数。可用已有服务用例中的 FAILED 结果，同时验证 `data.status`、`refundNo` 和 `failureReason`，避免漏字段被空值掩盖。

## 异常映射与风险

两条路由分别缺少 `X-Merchant-Id` 时，Spring 抛出 `MissingRequestHeaderException`，全局处理器通过 `ErrorResponse` 保留 400。POST 其余字段合法、键为 `bad!` 时，`@Valid` 触发 `MethodArgumentNotValidException`，映射为 400。三例均断言 HTTP 400、`code=400` 和服务零交互。非法键可核对消息包含字段名，避免依赖框架完整文案。

`RefundRequest.clientRequestId` 仅有 `@Pattern`，允许 null。GET 的路径参数也无同等校验，不能要求非法 GET 请求号在 MVC 层被拒绝。模拟服务只验证参数传递，无法证明网关头可信或实际判重生效。

## 非数字商家头与额外调用

离线 MockMvc 实测，POST（有效请求体）和 GET 传入非数字 `X-Merchant-Id` 时，绑定到 `Long` 失败，触发 `MethodArgumentTypeMismatchException`。全局处理器当前返回 HTTP 500 和 `code=500`，两个入口均未调用支付服务。为允许后续修正为 400，测试要求 HTTP 状态和业务码均在 400–599 范围内，并核对异常类型、头名、目标类型及服务零交互。

三个退款成功响应用例在核对商家专用方法及参数后，均用 `verifyNoMoreInteractions(paymentService)` 排除额外服务调用。
