# 支付后推荐信号契约审查

## A 基线与覆盖

本地开发分支从 7fec00df 快进至 a4f1d89b，保留商家退款 GET、POST 回归（MerchantRefundResultHttpTest、MerchantRefundOwnershipHttpTest）。两版的 OrderLifecycleImpl、RecommendationSignal、OrderOutboxPublisher、RecommendationSignalConsumer 及 OrderOutboxPublisherTest 无差异。

OrderLifecycleImpl 在待支付转已支付成功后，过滤空 SPU 并去重，列表非空才入队。订单号同时用作聚合键和 eventId。时间取支付时间按系统时区转换的毫秒值，缺失时取当前时间。OrderSagaFlowContractTest 已检查入队类型、用户和单个 SPU。OrderOutboxPublisherTest 的推荐用例以同一 DTO 生成 JSON，主题也引用同一常量，仅验证成功，字段或主题同步改名可能漏检。推荐模块现有测试未直接引用 RecommendationSignal。

## B 订单发布

两端统一使用以下样例，主题独立写死为 `recommendation-signal`。

```json
{"eventId":"ORD-971","type":"PAID","userId":71,"spuIds":[903,802],"skuId":null,"occurredAtMillis":1735000000123}
```

从固定 JSON 调用真实 publishPending，核对按主题解码后的 syncSend 参数，包括 SPU 顺序与空 skuId。每次只发送一次，使用 markSending 返回的原租约。SEND_OK 仅 markSent。空回执、空状态、FLUSH_DISK_TIMEOUT、FLUSH_SLAVE_TIMEOUT、SLAVE_NOT_AVAILABLE 均仅 markFailed，原因应为 `RocketMQ send unconfirmed: <状态>`，前两者状态为 null。各分支排除相反更新。

## C 推荐消费

检查真实 RecommendationSignalConsumer 的 @Component、RocketMQListener<RecommendationSignal> 和 @RocketMQMessageListener，核对上述主题与消费组 `ecommerce-recommendation-signals`。调用 onMessage，验证有效样例原对象仅交给 recordSignal 一次，服务异常原样向外传播。逐项置空 type、eventId、userId、spuIds，另测 occurredAtMillis 为零和负数，均不得调用服务。当前校验允许空列表和 null skuId，未限定仅接收 PAID。

结论为 B、C 可独立补测。注解与直接调用只覆盖声明及委托行为，无法证明实际代理投递或重试。双模块离线执行和变异复测归 D。本轮仅审查，回滚可单独撤销文档提交。

## D 验证记录

订单模块提交 `bd4d236a` 的定向测试共 54 项，全部通过。
