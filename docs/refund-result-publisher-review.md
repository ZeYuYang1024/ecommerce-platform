# 退款结果发布测试审查

基线 `7fec00d`。设计可行。缺口是从固定 Outbox JSON 经 `PaymentOutboxPublisher.publishPendingMessages()` 到 `syncSend` 的字段保真和租约回写。

`PaymentOutboxPublisherTest` 已测退款路由、抢占和未确认发送，但模拟了 `readValue`。`OrderRefundedMessageTest` 测 DTO 往返，`MessageJsonContractTest` 已测全字段及历史累计回退，`RocketMQOutboxWireContractTest` 已用缺少两个新增字段的部分成功样本测转换器时间与金额精度。`OrderAfterSalesTransactionTest` 直接构造 DTO。这些测试均未串起上述发布路径。

## 样本核对

按 `PaymentServiceImpl.publishRefundResult/Failure` 和仓库契约样本构造固定输入，无需线上数据。按 `JacksonConfig` 用字符串表示 Long，时间用 `yyyy-MM-dd HH:mm:ss`。

- 手工部分成功用 `PARTIAL/SUCCESS`，本次 12.30、累计 32.30，累计小于实付。手工键以订单号加冒号开头，区别于 `payment-refund:<订单号>:<退款号>`。保留尝试次数，售后 ID 和失败原因为空。
- 售后失败用 `FULL/FAILED`，保留售后 ID、非零尝试次数和原因（如“支付状态不支持此次退款”）。退款号、本次及累计金额、幂等键和手工键均为空。
- 历史成功 JSON 省略 `cumulativeRefundAmount` 和 `manualRefundKey`。两字段仍为空，仅 `cumulativeAmount()` 回退到本次金额。失败时该方法也应返回空。

## 风险与验收

用真实 JsonMapper，捕获 `order-refunded` 的发送对象，与独立预期逐项比对全部 13 个字段，避免同源序列化掩盖改名。业务失败也可收到 `SEND_OK`，此时只用原租约 `markSent`。未确认时只用原租约 `markFailed`，核对未确认原因并验证实际发送，避免解析异常误通过。模拟 Outbox 和 MQ 无法验证生产入库或真实投递。
