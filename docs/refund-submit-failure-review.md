# 手工退款提交失败契约复核

基线 `7fec00df`。方案 04 的三个分支均可从公开入口 `PaymentServiceImpl.refund` 触发（实现第 156–185 行）。`PaymentServiceImplTest.RefundTests` 已覆盖提交成功、金额精度错误和超额，`PaymentServiceRefundValidationTest` 也覆盖超额。金额错误在提交前抛出，无法验证订单调用失败后的行为。保留成功用例作对照。

复用已付款样本（状态 1，金额 6999.00），固定请求 ID，传入带首尾空格的原因。分别模拟 `OrderClient.requestManualRefund` 的三种结果。

| 模拟结果 | 期望断言 |
| --- | --- |
| 返回 null | 抛出 BusinessException，错误码为 REFUND_REQUEST_UNAVAILABLE（50010007），消息为“订单服务暂不可用，请重试” |
| 返回 Result.fail(40912345, "order guard denied") | 抛出 BusinessException，getErrorCode().getCode() 和 getMessage() 分别等于给定码和原文 |
| 抛出预建的 IllegalStateException | 用 isSameAs 验证传播的是同一实例 |

每例验证订单号和完整的 `ManualRefundCommand("partial-1", "partial refund", new BigDecimal("1000.00"), false)`。验证一次支付查询和一次精确提交后，使用 `verifyNoMoreInteractions(paymentMapper, orderClient)` 排除额外写入及不同参数的重复提交，再用 `verifyNoInteractions(refundMapper, outboxService)` 排除退款和 Outbox 操作。

结论仅限服务层模拟调用。现有夹具未注入 ledger，不能验证真实账本校验、Feign 重试、事务或持久化结果。
