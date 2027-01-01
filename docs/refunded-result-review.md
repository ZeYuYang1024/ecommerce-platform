# 退款结果 MQ 回归审查

B、C 均可用离线单测完成。直接构造发布器和消费者，模拟 Outbox、RocketMQTemplate 和 Outcomes，无需数据库、真实 MQ 或业务改动。

## 支付发布

MessageJsonContractTest 已覆盖 DTO 和旧消息回退，但样例中本次与累计金额相同。PaymentOutboxPublisherTest 的退款成功用例模拟了解析，未确认用例走的是 order-paid。

建议用真实 JsonMapper 解析固定 JSON，捕获 PaymentOutboxPublisher 发往 `order-refunded` 的 OrderRefundedMessage，按独立常量核对全部 13 个字段。让两种金额不同，直接断言 cumulativeRefundAmount，避免 cumulativeAmount() 回退掩盖丢值。区分 idempotencyKey 与 manualRefundKey，并核对 occurredAt 和 refundAttempt。

仅 SEND_OK 调用 markSent。未确认时仅调用 markFailed，核对失败原因。两者都应使用本次 markSending 返回的租约且只回写一次。

## 订单消费

OrderAfterSalesTransactionTest 经消费者投递，OrderModuleBoundariesTest 检查依赖。建议另用反射锁定 AfterSaleRefundedConsumer 的 topic `order-refunded` 和组 `${spring.application.name}-after-sale`，验证 Outcomes.finish 仅收到一次原对象，抛出的异常实例原样传出，保留重试信号。

可临时将固定 JSON 的累计金额改为本次金额，确认独立断言失败后恢复复测。
