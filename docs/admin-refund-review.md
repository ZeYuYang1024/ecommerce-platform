# 管理端退款 HTTP 业务异常复审

## 双基线与冲突处理

本地原基线 `7fec00df` 的两份 `AdminPaymentController*Test` 只测 Outbox。本地工作树 `7f242bb8` 已新增 `AdminRefundHttpTest.java`，覆盖两路 POST 成功、缺省字段、三类非法输入和 GET 查询。用 `git show origin/master:<路径>` 对照发现，远端 `cefc7ac7` 独立新增了同名文件，覆盖范围更广。

合并时完整保留远端支付模块 `controller/AdminRefundHttpTest.java` 的 23 例（每路 3 个成功、8 个校验拒绝，另有 1 个双标识 GET），包括字段上下界与缺省值。不要拼接本地重复用例。检索远端测试中的 `AdminPaymentController`、管理端退款路径及 `refundAfterShipment`，两份旧控制器测试仍只测 Outbox，同名新测试未模拟退款服务抛出 `BusinessException`。缺口是合法请求通过校验后，业务拒绝能否原样返回。

## 两个可达的拒绝场景

两基线的 `AdminPaymentController` 均在服务返回后才调用 `Result.ok`。`PaymentServiceImpl` 的两个入口分别以 `false` 和 `true` 调用 `requestManualRefund`，共享下列检查。选用不同错误便于发现响应串用，两种错误在两路都可达。

在 `/api/v1/admin/payment/ORDER-42` 后追加表中路径，发送 JSON。两例均应返回 **HTTP 200**。

| POST 后缀与唯一服务方法 | 合法请求及真实触发条件 | PaymentErrorCode 与精确响应体 |
| --- | --- | --- |
| `/refund` → `refund` | `{"reason":"duplicate"}`。查到支付记录，状态为 0，不属于允许的 1、3 | `PAYMENT_NOT_PAID` → `{"code":50010003,"message":"订单未支付，无法退款"}` |
| `/refund-after-shipment` → `refundAfterShipment` | `{"reason":"damaged","amount":10.01,"clientRequestId":"key-42"}`。状态为 1，来源校验通过，支付金额为 10.00。请求金额符合 DTO 约束但超过支付金额 | `REFUND_AMOUNT_INVALID` → `{"code":50010005,"message":"退款金额不合法"}` |

## 合并后验收

复用远端 standalone MockMvc 和真实 `GlobalExceptionHandler`，仅模拟对应的 `PaymentService` 方法抛出 `new BusinessException(PaymentErrorCode.…)`。表中支付状态和金额用于说明可达性，无需构造数据库或订单服务。每例验证订单号和请求字段、正确方法恰好一次，并用 `verifyNoMoreInteractions(paymentService)` 排除重试和跨路调用。

`handleBusinessException` 返回 `Result.fail(e.getErrorCode())`，未改变 HTTP 状态。`Result` 按 `NON_NULL` 省略空数据。断言表中固定数字和公开消息，并用 `jsonPath("$.data").doesNotHaveJsonPath()` 排除显式 null 和成功数据。原有 HTTP 400 校验拒绝仍应零委派。合并树上离线运行支付回归，并确认临时吞异常返回成功会使新增用例失败，恢复后复测。本次复审仅核对源码与测试，不涉及生产操作。
