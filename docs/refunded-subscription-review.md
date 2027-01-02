# 订单退款结果订阅审查

**结论：建议按设计补充单元测试。** 本次只读核对工作树基线 `2658a8b`（父提交 `322ea36`），与设计所列 master SHA 不同。支付端 `PaymentOutboxPublisher` 与订单端 `AfterSaleRefundedConsumer` 当前使用同一主题 `order-refunded`。

## 覆盖缺口

`RefundResultPublisherTest` 已覆盖发布端 JSON 解析和发送结果。`OrderAfterSalesTransactionTest.deliver` 从容器取出消费者直接调用 `onMessage`，绕过订阅路由。`OrderConsumerGroupTest` 只检查支付、发货和签收监听器，架构测试只约束退款消费者对 `Outcomes` 的依赖。退款订阅配置写错仍可能通过这些测试。

## 建议验收

- 反射读取真实类的 `@RocketMQMessageListener`，固定主题 `order-refunded`、组名原文 `${spring.application.name}-after-sale` 和接口 `RocketMQListener<OrderRefundedMessage>`。
- 复用发布测试的两组数据。手工部分成功保留本次 12.30、累计 32.30 和手工键；售后失败保留售后 ID 802、第 2 次尝试、失败原因及空退款号和金额。用 JUnit 和 Mockito 构造真实消费者，验证每条消息原实例仅交给 `Outcomes.finish` 一次，无其他交互。
- 让 `finish` 首次抛出指定异常，断言同一异常向外传播，再传入同一消息并验证成功、合计调用两次。分别改错路由和吞掉异常时对应测试应失败，恢复后应通过。

这些检查可离线完成，无需数据库或 Broker。手动重投只验证消费者可再次处理，实际订阅注册和 Broker 重试仍需联调验证。
