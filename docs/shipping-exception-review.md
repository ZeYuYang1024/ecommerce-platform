# shipping-exception 端点契约审查

**结论：A 审查通过，B、C 均可用现有接口离线实施，无需改生产代码。** 基于本地提交 `3f4755d` 静态核对。B 应固定字符串 ID 和空格分隔的时间，C 应独立断言通知参数中的 ISO 本地时间。以下是实施建议，未运行待新增的测试，也未读取生产数据。

## 两个入口共用一条消息

物流模块的两个入口都调用 `enqueue("shipping", shippingNo, "shipping-exception", message)`。两者都取物流单主键为 shippingId、关联订单主键为 orderId，用物流单号构造 `shipping-exception:<shippingNo>` 幂等键。物流单号与运单号 trackingNo 需区分。

| 入口 | exceptionDesc | transactionId |
| --- | --- | --- |
| ShippingServiceImpl 的 EXCEPTION 回调分支 → publishShippingException（773、828 行） | traceDesc | `shipping-exception-<shippingNo>` |
| StuckShipmentChecker.checkStuckShipments（已发货至少七天） | 物流超时未签收，已超过7天 | `stuck-check-<shippingNo>` |

两者都设置当前 LocalDateTime。发布器应原样保留事务键。采用超时样例可发现误用回调前缀重建事务键的问题。两端测试无法验证入口是否实际入队或重复事件如何处理。

## Outbox 存储样例与覆盖缺口

common 的 `OutboxServiceImpl.enqueue` 把 `serializer.toJson(payload)` 直接赋给 payloadJson。默认 `OutboxAutoConfiguration.outboxPayloadSerializer` 使用注入的 JsonMapper.writeValueAsString。common 的 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 引入 JacksonConfig，其 PlatformJson 模块为 Long 和 long 注册 ToStringSerializer。`ShippingExceptionMessage.occurredAt` 的 JsonFormat 与默认时间配置均为 `yyyy-MM-dd HH:mm:ss`。据此构造物流单 SH9001 的默认存储样例，字段顺序无关。

```json
{
  "shippingId": "1001",
  "orderId": "2002",
  "orderNo": "ORD3003",
  "trackingNo": "TRK4004",
  "exceptionDesc": "物流超时未签收，已超过7天",
  "transactionId": "stuck-check-SH9001",
  "idempotencyKey": "shipping-exception:SH9001",
  "occurredAt": "2026-01-02 03:04:05"
}
```

`MessageJsonContractTest` 使用裸 JsonMapper 和数字 ID 做 DTO 往返，未经过平台写入配置、发布器或监听器。现有 `LogisticsOutboxPublisherTest` 只用 order-delivered 验证租约和发送结果，通知模块未见 ShippingExceptionConsumer 专项测试。固定样例可防止读写同步漂移掩盖兼容性问题，但无法发现未来写入配置单独改变。

## B 发布器验收

复用真实 `JsonMapper.builder().build()` 和 `publishPending()`。模拟 loadPendingBatch(50) 返回上述固定 payloadJson 的消息，markSending 返回已知租约。捕获一次 `syncSend`，严格匹配 topic `shipping-exception` 和 ShippingExceptionMessage 类型，逐项核对八字段，包括两个不同的 Long 值、中文、两个键及精确到秒的 LocalDateTime。

- SEND_OK 时验证 markSent 使用原租约，且从未 markFailed。
- 复用 unconfirmedResults 覆盖空结果、空状态和三种非成功状态。仍要验证发送确已发生，原租约调用 markFailed，原因匹配 `RocketMQ send unconfirmed: <状态>`，从未 markSent。仅检查失败标记会让解析失败误通过。

## C 监听器验收

读取 ShippingExceptionConsumer 上的 RocketMQMessageListener.topic，独立比对字面量 `shipping-exception`。用模拟 NotificationService 构造真实监听器，直接调用 onMessage，捕获一次 `send("SHIPPING_EXCEPTION", null, request)`，第二参是 userId。按上例对 request.params 做完整 Map 相等断言，恰含以下五项。

| 参数 | 字符串值 |
| --- | --- |
| shippingId | 1001 |
| orderNo | ORD3003 |
| trackingNo | TRK4004 |
| exceptionDesc | 物流超时未签收，已超过7天 |
| occurredAt | 2026-01-02T03:04:05 |

时间来自 LocalDateTime.toString()，选非零秒避免省略秒。后三项为 null 时分别保留键并回退为空串。orderNo 必须给值，Map.of 拒绝 null。另用有效消息令 send 抛出指定运行时异常，断言同一异常向上传播。

## 验证边界

B、C 落地后可在仓库根目录离线定向执行并独立复测，按模块核对 Surefire 实际执行数，避免空跑。

```sh
mvn -o -pl ecommerce-logistics,ecommerce-notification -am -Dtest=LogisticsOutboxPublisherTest,ShippingExceptionConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
```

测试止于 MQ 模板调用和通知服务调用。数据库更新、Broker 投递、线上消息转换、监听注册、重试与真实通知送达均未验证。
