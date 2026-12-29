# 补偿退款 MQ 契约审查

计划 A 通过。基线 7e27bb5 与工作树起点 b9e9b34 内容一致。建议修正覆盖范围的描述，B、C 只补本地单测。

## 已有覆盖与风险

- OrderLifecycleImpl 的普通补偿调用 CompensationRefundRequest 双参构造，replay 默认为 false。管理员重试显式传 true。PaymentServiceImpl.compensate 在已有补偿结果消息时对普通请求提前返回，管理员重试跳过该检查。MQ 重投不应自行改变 replay。
- OrderBaselineMySqlTest.publisherWireMatchesGolden 已用真实发布器、RocketMQTemplate 和模拟 producer 校验普通补偿的发送报文，样本见 order-phase1/mq/order-refund-required.json。OrderHttpBehaviorMySqlTest 检查管理员重试入库的 true。OrderOutboxPublisherTest 仍缺补偿两种模式的直接分派断言。
- PaymentServiceImplTest 和 RefundLedgerMySqlTest 直接调用服务，未经过 CompensationRefundConsumer。服务可在事务完成后抛出业务异常，消费者吞掉异常会使监听容器收不到失败信号。

## 建议验收

两端独立固定 topic `order-refund-required` 和 JSON 字面量，如 `{"orderNo":"PAY-EXPIRE","reason":"订单在支付确认前已取消","replay":false}`。另用管理员重试原因和布尔值 true。避免从待测常量或 DTO 序列化生成预期。

- **订单端** 用真实 JsonMapper 和 publishPending，捕获唯一一次 syncSend 的目标和对象，断言 CompensationRefundRequest 类型及三个字段。漏掉分派会落入 OrderInventoryMessage。仅 SEND_OK 对领取的租约调用 markSent，其余复用 unconfirmedResults 的五种情况，校验同一租约的 markFailed 和失败原因，排除相反更新。
- **支付端** 核对监听注解的 topic、组名 `${spring.application.name}-compensation-refund` 和监听泛型。按监听类型解码后调用真实 onMessage，核对字段并验证 refundCompensation 收到同一对象且只调用一次。模拟服务抛 RuntimeException，断言原异常实例向外传播，消费者不自行重试。
- **验证边界** 模拟模板只能证明发送前的对象契约，手动解码只能验证 DTO 与监听入口。实际容器转换、broker 重投和到账不在本轮结论内。D 可分别移除补偿分派、吞掉服务异常，确认对应断言失败后还原复测。
