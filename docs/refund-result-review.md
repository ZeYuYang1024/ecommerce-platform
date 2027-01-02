# 退款结果消息回归审查

## 相对 origin/master（d55831cb）的增量

保留远端支付端 4 例（手工部分成功的两种确认、售后失败、历史缺字段兼容）和订单端 4 例（监听主题、组和泛型，手工部分成功与售后失败转交，异常后重投）。监听元数据只验证一次。新增两组互补样本。

- 售后 FULL/SUCCESS。按 PaymentServiceImpl 的累计退款口径，实付 100，已退 30，本次退完余额 70，累计 100。保留退款号、幂等键、售后 ID 和尝试次数 1。
- 手工 FULL/FAILED。保留手工键和失败原因，尝试次数为 0，退款号、金额、累计金额、幂等键和售后 ID 为空。

支付端新增 14 例。每组固定存储 JSON 经真实 JsonMapper 和 PaymentOutboxPublisher 发布，核对 order-refunded 唯一发送和消息全部 13 个字段。共用一个发布辅助方法。SEND_OK 对原租约仅调用一次 markSent，即使业务退款失败也如此。两种刷盘或同步超时、从库不可用、空结果、空状态及发送异常均仅调用一次 markFailed，并核对原因。

订单端新增 4 例。每组分别验证消费者将原对象交给 Outcomes.finish 一次，以及异常原样传播且本次调用内不重试。

## 离线验证

```sh
mvn -o -pl ecommerce-payment,ecommerce-order -am -Dtest=RefundResultPublisherTest,AfterSaleRefundedConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
```

合并后支付端 18 例、订单端 8 例通过。仅在测试中临时将预期累计额改为 99，支付端 7 例失败。将新增转交断言的预期对象改为 null，订单端 4 例失败。恢复后重新执行上述命令。

OutboxService、RocketMQTemplate 和 Outcomes 均为模拟对象。验证范围不含真实入库、Broker 投递、业务状态迁移或端到端恰好一次。
