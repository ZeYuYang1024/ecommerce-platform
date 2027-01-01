# 会员订单取消监听审查

**结论：建议按计划 B 补齐监听器单测。** 静态核对 ecommerce-member，未发现直接调用 OrderCancelledConsumer 的测试。OrderPaidConsumerTest 验证支付路由，OrderRefundedConsumerTest 验证退款补偿映射，MemberLedgerTest 直接调用驱动，均无法发现取消监听器丢失接管后的提前返回。

OrderCancelledConsumer.java 第 12–22 行订阅 `order-cancelled`，消费组为 `${spring.application.name}-order-cancelled`。应锁定两项注解值，并用真实 OrderInventoryMessage 验证每次回调的行为。

- 驱动缺席时直接按订单号调用一次 payments.cancel。驱动存在时用准确订单号和原消息实例调用一次 route，返回 false 才随后取消，返回 true 必须立即结束。
- route 抛错时禁止回退，避免两条路径重复处理。路由和取消向外抛出的异常均应原样传出，避免监听器吞错。

CheckoutDriver.route 先写入 checkout_wakeup，再尝试 replay。它捕获重放阶段的运行时异常后仍返回 true，表示已接管，不能据此断言取消已完成。当前实现正常返回均为 true，false 用例保护监听器保留的回退分支。此审查不验证 MQ 重投或跨消息幂等。
