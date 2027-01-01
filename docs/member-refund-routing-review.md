# 会员退款监听分流审查（计划 A）

对比商品混批提交 `516b9081` 和任务起点 `7fec00df`，会员模块的 `OrderRefundedConsumer`、同名测试、`CheckoutDriver`、`RefundCompensationRequest`、`RefundCompensationService` 及 common 的 `OrderRefundedMessage` 均无差异。两版测试源码中只有 `OrderRefundedConsumerTest` 直接引用该监听器。唯一旧例未注入 driver，八参消息的累计金额为 null，只校验成功补偿的前六项。新基线的 `MemberRefundScanTest` 不能证明监听分流正确。

## B 建议按调用顺序验收

保留旧例，仅在新用例中用 `ReflectionTestUtils.setField(consumer, "checkout", driver)` 注入 mock。反射读取类上的 `RocketMQMessageListener`，逐字断言 topic 为 `order-refunded`、consumerGroup 为 `${spring.application.name}-refund-consumer`。

| 输入 | 必须观察到的调用和结果 |
| --- | --- |
| SUCCESS，route 返回 true | 路由一次，监听器不直接补偿 |
| SUCCESS，route 返回 false | 用 InOrder 验证先路由再补偿，各一次，捕获请求 |
| FAILED，route 返回 false | 仍须路由一次，零补偿，防止状态判断被提前 |
| SUCCESS，route 抛异常 | 同一异常实例向外传播，零补偿 |
| SUCCESS，route 返回 false，补偿抛异常 | 先路由再补偿，各一次，原异常实例向外传播 |

每次路由均验证 `route(eq("ORD-1"), same(message))`。显式桩设 false，避免靠 mock 默认值通过。异常用 `isSameAs`，最后对两个 mock 做全局 `verifyNoMoreInteractions`，防止遗漏顺序验证之前的额外调用。

成功拒接例逐项断言 refundNo、orderNo、userId、refundAmount、refundType、idempotencyKey、cumulativeRefundAmount，建议分别使用 REF-1、ORD-1、10001、20.00、PARTIAL、payment-refund:ORD-1:REF-1、88.00。另建议给旧例补 `getCumulativeRefundAmount().isNull()`，消息和请求的 `cumulativeAmount()` 都会回退到本次金额，仅测非空累计无法发现监听器提前填值。

## C 验证与边界

离线执行 `mvn -o -pl ecommerce-member -am -Dtest=OrderRefundedConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test`，核对会员模块实际执行数。分别临时移除接管后的 return、将第七参替换为本次金额，预期接管例和七字段例分别失败。每次恢复后再跑，最终确认仅测试和本文有差异。

会员 `CheckoutDriver.route`（201–210 行）先写入 checkout_wakeup，再尝试 replay，捕获回放的 RuntimeException 后仍返回 true。false 是模拟的监听器回退契约。回放本身也可能补偿，零调用断言仅约束监听器直接调用。异常用例只验证逃出依赖的异常可传给上层。单测无法证明真实 MQ 重投、持久化恢复或跨次幂等。本次仅静态审查，未连接数据库、MQ 或生产环境。
