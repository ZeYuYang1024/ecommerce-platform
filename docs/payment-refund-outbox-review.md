# 退款结果发布契约审查（7fec00df）

计划 B 可行。PaymentOutboxPublisherTest 的退款用例模拟了 readValue，MessageJsonContractTest 单测 DTO，RocketMQOutboxWireContractTest 显式传入目标类型。三者均未验证支付发布器按 topic 选型后实际发出的全部字段。

建议用独立 JSON 调用 publishPendingMessages，使用 Jackson 3 JsonMapper，仅模拟 OutboxService 和 RocketMQTemplate。按 JacksonConfig 将大 userId 和非空 afterSaleId 写成十进制字符串，occurredAt 用 yyyy-MM-dd HH:mm:ss。按 PaymentServiceImpl 的构造逻辑校准样例。

- 手工成功的 manualRefundKey 以订单号加冒号开头，与 payment-refund:<订单号>:<退款号> 形式的 idempotencyKey 区分。afterSaleId、failureReason 为空，保留 refundAttempt。单笔与累计取不同值，FULL 取决于累计是否达到支付总额。
- 售后失败用 FULL、FAILED，保留 afterSaleId、refundAttempt 和 failureReason。refundNo、idempotencyKey、manualRefundKey 和两种金额均为空，cumulativeAmount() 也为空。
- 旧成功 JSON 省略累计金额和手工键。两字段仍为空，仅 cumulativeAmount() 回退到单笔金额。

捕获唯一一次发往 order-refunded 的 DTO，逐项断言 13 个字段，金额按数值比较。SEND_OK 后仅 markSent(same(lease))，排除额外发送及 markFailed。该测试覆盖到 syncSend 入参，不验证实际 MQ 编码或数据库写入。
