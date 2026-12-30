# 退款结果回归审查（7fec00df）

**结论：两端均有独立缺口，可离线验证。建议修正售后成功样本。** PaymentServiceImpl 第 227–242、347–365 行要求普通售后退完余额，并按累计金额判定类型。售后带 ID 的 PARTIAL/SUCCESS 只能作为合成透传样本。若要真实 PARTIAL，改用手工成功，保留手工键、售后 ID 置空、尝试次数为 0。

## 样本建议

两例均固定 order-refunded，独立手写存储 JSON，逐项核对 OrderRefundedMessage 的 13 个字段。共同包含 orderNo、userId 和格式为 yyyy-MM-dd HH:mm:ss 的 occurredAt。

- 售后成功：实付 100，已退 30，本次 refundAmount=70，cumulativeRefundAmount=100，refundType=FULL，refundStatus=SUCCESS。refundNo 非空，idempotencyKey 为 `payment-refund:<orderNo>:<refundNo>`，afterSaleId 为正，refundAttempt 可取 1，failureReason 和 manualRefundKey 为 null。
- 手工失败：FULL/FAILED，manualRefundKey 为 `<orderNo>:<requestId>`，refundAttempt=0，failureReason 可取“支付状态不支持此次退款”。refundNo、refundAmount、idempotencyKey、afterSaleId、cumulativeRefundAmount 均为 null。

## 覆盖与边界

- PaymentOutboxPublisherTest 的退款用例模拟了 JsonMapper，未确认矩阵走 order-paid。MessageJsonContractTest 和 RocketMQOutboxWireContractTest 未串起实际支付发布器与租约。建议用真实 JsonMapper 捕获唯一一次发送，交叉验证业务结果与发送确认。SEND_OK 仅对原租约 markSent 一次，未确认仅 markFailed 一次。业务失败也可发送成功。
- OrderAfterSalesTransactionTest 已调用消费者，OrderModuleBoundariesTest 检查依赖。补测 AfterSaleRefundedConsumer 的主题、组 `${spring.application.name}-after-sale`、RocketMQListener<OrderRefundedMessage> 泛型及两例原对象仅交给 Outcomes.finish 一次，异常原样抛出。
- 模拟 OutboxService、RocketMQTemplate 和 Outcomes 即可。此范围不证明实际入库、Broker 投递、业务状态迁移或端到端恰好一次。
