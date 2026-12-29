# 订单通知监听独立审查

通知模块已有物流异常监听单测和商家审批集成测试。会员模块的支付监听测试只覆盖会员逻辑，通知模块的两个订单监听均缺直接测试。

| 事件来源与消息 | 通知监听 | 当前 send 参数（模板、userId、完整参数表） |
| --- | --- | --- |
| PaymentServiceImpl 通过 outbox 发布 `order-paid`（OrderPaidMessage） | OrderPaidConsumer | `ORDER_PAID`、`null`、仅 `orderNo` 和 `paidAt` |
| OrderLifecycleImpl 通过 outbox 发布 `order-cancelled`（OrderInventoryMessage） | OrderCancelledConsumer | `ORDER_CANCELLED`、`null`、仅 `orderNo` |

**误发风险**：InventoryMessageServiceImpl.publishInventoryCompensation 也向 `order-paid` 发布状态为 `CANCELLED`、时间为空的补偿消息。支付监听未判断状态，仍会调用支付模板。建议单独评审状态过滤和接收人解析，避免把补偿消息当作支付成功样例。两处 userId 均为空，无法据此确认实际收件人。

**建议测试**：模拟 NotificationService，直接调用两个 onMessage，分别核对注解 topic、调用次数（一次）、模板、空 userId 和完整 Map，防止模板串用或参数增漏。支付成功样例固定时间字面值 `2026-01-02T03:04:05`（LocalDateTime.toString()），区别于消息 JSON 的空格分隔格式。另测 paidAt 缺省时保留该键且值为 `""`。分别让 send 抛错，断言原异常实例向外传播，防止吞错。

单测无需真实 MQ、数据库或通知渠道，无法验证消息投递、重试或实际送达。
