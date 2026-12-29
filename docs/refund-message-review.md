# 08 退款消息独立审查

**设计 A 可实施。** 仅补订单发布器和支付监听器的离线测试，无需改生产代码。AfterSaleService 第 143、186 行分别以订单号和手工请求键入队，共用 `after-sale-refund-requested`。OrderOutboxPublisher 按 topic 还原 AfterSaleRefundRequest，AfterSaleRefundRequestConsumer 将其交给 PaymentService.refundAfterSale。

## 现有缺口

HTTP 和服务测试覆盖入队或直接调用支付服务。RocketMQOutboxWireContractTest 显式传入 DTO 类型，绕过发布器的类型选择。冻结样本仅含手工退款 `CLAIM-MANUAL:m-01`，存储的字符串订单 ID `9007199254740993` 在发送时转为整数。已有补偿退款测试走另一分支，无法发现共享 topic 误入默认库存分支或监听器漏调。

## 双端验收

订单端用固定 topic 和两份独立 JSON，逐项核对以下八个字段及派生结果。仅当 manualRefundKey != null 时，manual() 返回 true。

| afterSaleId | orderId | orderNo | userId | reason | refundAttempt | amount | manualRefundKey | manual() | outcomeKey() |
|---|---|---|---|---|---|---|---|---|---|
| 91 | 101 | O-1 | 55 | 退货 | 2 | 12.35 | null | false | 91:2 |
| null | 102 | O-2 | 56 | 手工退款 | 0 | 8.67 | O-2:m-02 | true | O-2:m-02 |

- 真实 JsonMapper 和 publishPending() 配合模拟 MQ、Outbox。每例仅发送一次，SEND_OK 仅对领取的租约调用 markSent，未确认仅调用 markFailed。
- 支付端固定同一 topic、组 `${spring.application.name}-after-sale` 和泛型 `RocketMQListener<AfterSaleRefundRequest>`。两例各透传原对象一次，无额外调用，服务抛出的异常原实例向外传播。
- 离线验证可分别让发布器错选类型、监听器吞异常，确认测试失败后恢复复测。此范围不验证真实 Broker 投递、数据库或跨服务联调。
