# 发货库存核销消息审查

**结论：方案可行。** OrderFulfillmentService 从订单行提取 skuId 和 quantity，以双参构造器入队，transactionId 和 idempotencyKey 均为 null。OrderOutboxPublisher 默认按 OrderInventoryMessage 解析，InventoryConsumptionListener 直接调用 handleConsumption。

OrderBaselineMySqlTest 检查主题计数与存储，MessageJsonContractTest 覆盖缺元数据的单行小 SKU，InventoryMessageServiceImplTest 覆盖已确认库存核销与重放。仍缺核销主题的发送类型、嵌套字段和监听路由联动检查。

## 建议验收

双端用真实 JsonMapper 读取固定输入，独立构造期望值，断言订单号、两行 SKU 与数量配对及两个空元数据字段。以下为合成样本，沿用已有缺元数据格式。

```json
{"orderNo":"ORD-91","items":[{"skuId":4294967311,"quantity":2},{"skuId":22,"quantity":3}]}
```

- 订单端复用 publishAndCapture 和 unconfirmedResults，断言仅向字面主题 `order-stock-consumed` 发送一次且类型精确。SEND_OK 仅对原租约 markSent，未确认仅对原租约 markFailed 并核对原因。
- 库存端按同一字面主题检查订阅注解，验证仅委派一次且参数为原实例，服务抛错时原异常透传。
- 双端分别只将输入 skuId 改为 skuKey，确认对应测试失败，恢复后复跑两类。发送和存储均用 mock。该范围不验证实际入队序列化、Broker 投递或数据库效果。
