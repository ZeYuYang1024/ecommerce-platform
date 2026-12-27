# 事件元数据与重放基线

`MessageJsonContractTest` 固定 common.dto 下 18 个 Message（含嵌套的 OrderItemMessage）的 JSON 字段、值和往返结果。使用 Jackson 3 默认 JsonMapper，比较 JSON 树，忽略属性顺序和空白。时间格式为 `yyyy-MM-dd HH:mm:ss`。夹具覆盖字段组合，不代表业务上可同时出现的状态。旧库存、支付消息可缺少追踪字段，旧退款缺累计额时取本次金额，旧商家审批缺 approvalEventId 时回写仍省略该字段。

## 字段来源

`orderNo` 是业务订单号。上下文的 businessNo 映射到 orderNo，内部状态、步骤和时间戳不进消息。transactionId 和 idempotencyKey 均为可空字符串，不能假设跨服务共享同一个事务 ID。

| 生产路径 | transactionId | idempotencyKey 与业务字段 |
| --- | --- | --- |
| OrderCheckoutImpl、SeckillOrderCreationService → order-created | 各自调用 Coordinator 生成雪花 ID 字符串 | `order-created:{orderNo}`，items 为 skuId、quantity |
| 库存预留成功 → order-stock-reserved | 转发原消息 | 沿用原键 |
| 库存拒绝 → order-paid | 沿用原值 | 原键追加 `:compensate`，空白或缺失时用 `inventory-compensation:{orderNo}`。status=4，paidAt 为空，errorMessage 为异常消息 |
| PaymentServiceImpl → order-paid | 新雪花 ID 字符串 | `payment-paid:{orderNo}`，status=1，paidAt 来自支付记录，errorMessage 为空 |
| 订单取消、售后释放、履约消耗 | 空 | 两参数 OrderInventoryMessage 只提供 orderNo 和 items |
| 支付退款 → order-refunded | DTO 无此字段 | 成功用 `payment-refund:{orderNo}:{refundNo}`，补偿退款用 `compensation-refund:{orderNo}`，失败可为空。refundAttempt、manualRefundKey 来自退款请求，occurredAt 为构造时间 |

仓库构造 WarehouseStockChangedMessage、OutboundShippedMessage 时只填业务信息和 occurredAt，未赋这两个追踪字段。物流按运单号生成 shipping-dispatched、shipping-exception 键，按订单号生成 order-delivered 键，交易标识也可来自上游或物流自行拼接。

## 重放时实际生效的条件

- 库存 InventoryMessageServiceImpl 按订单加锁，以事件日志 (topic, orderNo) 插入冲突跳过重复操作。消耗要求已预留且未释放。同一订单同一主题的不同载荷也可能被跳过。
- 订单 OrderLifecycleImpl 锁定订单后按原状态条件更新。支付从待支付转已支付成功后才发布推荐。库存补偿只接受待支付或已支付转取消，更新成功才发取消，已支付还需请求退款。已取消后收到支付也会检查 paymentRefundRequired 防止重复请求。
- 会员 OrderRefundedConsumer 只转发 SUCCESS。RefundCompensationServiceImpl 按订单加锁，全退看已全退标记，部分退款只处理累计金额增加的差额。传入的 idempotencyKey 不决定去重。旧消息只给本次金额时无法据此还原多次部分退款的累计值。

## 隔离回归

```sh
mvn -o -pl ecommerce-common,ecommerce-inventory,ecommerce-order,ecommerce-member -am -Dtest=MessageJsonContractTest,InventoryMessageServiceImplTest,OrderSagaFlowContractTest,RefundCompensationServiceImplTest,OrderRefundedConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
```

InventoryMessageServiceImplTest 重放消耗后每个 SKU 只消耗一次。OrderSagaFlowContractTest 模拟两次补偿更新仅首次成功，断言只入队一次取消。RefundCompensationServiceImplTest 模拟已全退，断言不再冲回消费积分。上述单元测试使用模拟依赖，不覆盖真实数据库并发、MQ 投递或所有生产序列化配置。

## 第二批删除前检查

同时检索 DistributedTransactionContext、DistributedTransactionEvent、DistributedTransactionStatus 和 OrderTransactionCoordinator 的生产与测试引用。迁移普通和秒杀下单、支付构造及生命周期补偿判断，保留空值校验、键格式、雪花 ID、路由和事务内入队时点。单独审查 DistributedTransactionContextTest，保留跨域行为断言。删除后全仓 test-compile 并重跑针对测试，另在隔离数据库验证并发重放。
