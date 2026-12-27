# 事件元数据与重放基线

`MessageJsonContractTest` 固定 common.dto 下全部 17 种 Message（含嵌套的 OrderItemMessage）的 JSON 字段、值和往返结果。使用 Jackson 3 默认 JsonMapper，比较 JSON 树，忽略属性顺序和空白。时间格式为 `yyyy-MM-dd HH:mm:ss`。夹具覆盖字段组合，不代表业务上可同时出现的状态。旧库存、支付消息可缺少追踪字段，旧退款缺累计额时取本次金额，旧商家审批缺 approvalEventId 时回写仍省略该字段。

## 字段来源

`orderNo` 是业务订单号。下单和支付在各自的本地事务中直接构造消息并写入 Outbox。transactionId 和 idempotencyKey 均为可空字符串，不能假设跨服务共享同一个事务 ID。

| 生产路径 | transactionId | idempotencyKey 与业务字段 |
| --- | --- | --- |
| OrderCheckoutImpl、SeckillOrderCreationService → order-created | 各自生成新雪花 ID 字符串 | `order-created:{orderNo}`，items 为 skuId、quantity |
| 库存预留成功 → order-stock-reserved | 转发原消息 | 沿用原键 |
| 库存拒绝 → order-paid | 沿用原值 | 原键追加 `:compensate`，空白或缺失时用 `inventory-compensation:{orderNo}`。status=4，paidAt 为空，errorMessage 为异常消息 |
| PaymentServiceImpl → order-paid | 新雪花 ID 字符串 | `payment-paid:{orderNo}`，status=1，paidAt 来自支付记录，errorMessage 为空 |
| 订单取消、售后释放、履约消耗 | 空 | 两参数 OrderInventoryMessage 只提供 orderNo 和 items |
| 支付退款 → order-refunded | DTO 无此字段 | 成功用 `payment-refund:{orderNo}:{refundNo}`，补偿退款用 `compensation-refund:{orderNo}`，失败可为空。refundAttempt、manualRefundKey 来自退款请求，occurredAt 为构造时间 |

仓库构造 WarehouseStockChangedMessage、OutboundShippedMessage 时只填业务信息和 occurredAt，未赋这两个追踪字段。物流按运单号生成 shipping-dispatched、shipping-exception 键，按订单号生成 order-delivered 键，交易标识也可来自上游或物流自行拼接。

## 重放时实际生效的条件

- 库存 InventoryMessageServiceImpl 按订单加锁，以事件日志 (topic, orderNo) 插入冲突跳过重复操作。消耗要求已预留且未释放。同一订单同一主题的不同载荷也可能被跳过。
- 订单 OrderLifecycleImpl 锁定订单后按原状态条件更新。支付从待支付转已支付成功后才发布推荐。库存补偿只接受待支付或已支付转取消，更新成功才发取消，已支付还需请求退款。已取消后收到支付也会检查 paymentRefundRequired 防止重复请求。
- 支付 PaymentServiceImpl 锁定支付记录。普通补偿请求（replay=false）若按订单查到已有补偿退款结果则直接返回。显式重放可再次发布结果，已全退且有成功退款记录时复用原记录。
- 会员 OrderRefundedConsumer 只转发 SUCCESS。RefundCompensationServiceImpl 按订单加锁，全退看已全退标记，部分退款只处理累计金额增加的差额。传入的 idempotencyKey 不决定去重。旧消息只给本次金额时无法据此还原多次部分退款的累计值。

## 隔离回归

```sh
mvn -B -ntp -o -pl ecommerce-common,ecommerce-inventory,ecommerce-order,ecommerce-payment,ecommerce-member -am -Dtest=MessageJsonContractTest,InventoryMessageServiceImplTest,OrderSagaFlowContractTest,RefundCompensationServiceImplTest,OrderRefundedConsumerTest,OrderCheckoutBehaviorTest,SeckillOrderCreationServiceTest,PaymentServiceImplTest,OrderLifecycleBehaviorTest,OrderPaidMessageConversionTest,OrderPaidConsumerRoutingTest -Dsurefire.failIfNoSpecifiedTests=false test
scripts/test-order-phase1-mysql.sh -- mvn -B -ntp -o test
```

- 普通下单、秒杀和支付测试对照订单号断言完整键。OrderSagaFlowContractTest 还验证库存失败时沿用交易标识，补偿键追加 `:compensate`，待支付订单重复补偿只入队一次取消。
- InventoryMessageServiceImplTest 验证重放消耗后每个 SKU 只消耗一次。RefundCompensationServiceImplTest 验证已全退时不再冲回消费积分。
- 脚本默认运行订单及其依赖，传入上面的 `--` 命令后在一次性 MySQL 中启用订单和公共 Outbox 数据库测试。OrderLifecycleTransactionTest 对已支付订单顺序及并发投递两次库存补偿，验证只成功取消一次，Outbox 中各有一条 `order-cancelled` 和 `order-refund-required`。待支付订单顺序重放没有退款请求。
- PaymentServiceImplTest 模拟首次补偿结果已可查询，再次投递同一普通请求，验证只插入一条退款记录、更新一次支付状态、入队一次全额退款结果。支付侧使用模拟依赖，未验证支付库并发、真实 MQ 投递或外部资金划转。
