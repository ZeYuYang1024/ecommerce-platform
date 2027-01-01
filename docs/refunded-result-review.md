# 退款结果发布的批次隔离审查

基于 `origin/master`（`042905ae`）静态复核。发布器已逐条处理解码失败，但现有测试无法发现首条失败导致同批后续退款延迟投递的回归。

## 现有覆盖

- `RefundResultPublisherTest` 使用真实 `JsonMapper`，覆盖手工退款和售后退款的成功与失败、旧消息金额回退、发送异常及回执判断。辅助方法 `publish` 每批只返回一条记录。
- `PaymentOutboxPublisherTest` 覆盖租约竞争、发送失败和完成回写异常等场景，批次也只有一条记录。
- `AfterSaleRefundedConsumerTest` 已验证订阅配置、原对象转交、异常传播和重新投递。消费端测试无法验证支付端的批次循环。

## 同批解码失败的边界

`PaymentOutboxPublisher.publishPendingMessages` 在取得租约后先解码再发送。若首条 `order-refunded` 的 JSON 解码抛出运行时异常，该条不会调用 MQ。发布器用该条租约调用 `markFailed`，返回 false 时记录租约丢失警告。无论返回 true 还是 false，都会继续处理下一条。回写本身抛异常不在此结论范围内。

缺少的验证场景是一次加载两条租约不同的退款记录，首条 JSON 损坏，第二条有效且收到 `SEND_OK`。在首条失败回写的两种返回值下，都应只对首条原租约回写一次失败，唯一一次发送的退款身份应与第二条一致，并且只对第二条原租约回写一次成功。若失败分支提前结束整个循环，单条用例无法发现第二条被推迟到后续轮询。
