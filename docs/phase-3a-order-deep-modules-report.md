# 候选方案 07 · Phase 3A OrderLifecycle 实施与验收报告

买家与管理取消、支付和库存事件、逐单过期、人工补偿退款重试已经接入 OrderLifecycle。原事务外预读和按消息订单号加锁仍经过两个入口。交付等待人工 Code Review。

## 1. Git 基线与 Phase 2 前置核查

本轮基线为 `master` 的 `2584a170a9772e1282c099d249a01ed4145c2d68`，与本地 `origin/master` 引用一致。父提交 `3b9fdc9` 是独立 Phase 1，`2584a17` 是独立 Phase 2。启动时已跟踪文件和暂存区干净，保留本地未跟踪的 .openidea、架构审查 HTML、Phase 0 报告。方案 01 的 common Outbox 租约、条件更新与现有 Publisher 已落地，统一 Relay 尚未落地。

核对 Phase 2 实际源码和完整提交 diff。Checkout place 及秒杀 accept 各持有原 REQUIRED，旧方法通过代理委托，两个算法分别保留。查询与 Checkout 的依赖方向、旧测试和冻结样本与评审报告吻合。实施前复跑原隔离四步命令，订单 reactor 407 项（订单模块 186）、网关 reactor 90 项、全仓 1098 项，零失败、零错误、零跳过，实际观察到 10 次锁等待，分步打包成功。 [Phase 2 报告](phase-2-order-deep-modules-report.md)

## 2. 历史缺陷登记

| 编号 | 已确认行为 | 后续归属 |
|---|---|---|
| BUG-07-001 | REPEATABLE READ 下并发同指纹结算失败方以 FOR UPDATE 读赢家订单，随后普通明细查询可能仍使用旧快照，本次返回空明细。已在 Phase 2 迁移前复现，新的事务重放可取得完整明细。保留现有测试、隔离级别和查询。 | 独立评估当前读、事务外恢复及锁风险。 |
| BUG-07-002 | Checkout 正常返回后外层事务回滚，可执行券补偿回调，积分的同步释放路径已退出。会员预留默认创建后一小时到期，OrphanPointsReservationJob 默认每 60000ms 扫描到期 RESERVED，且仅在会员订单接口返回业务码 404 时尝试调用会员 cancel 释放。取消消息也走同一会员服务。实际回收依赖任务运行、网络响应和会员状态，本轮限于源码核实。 | 纳入候选方案 03，结合即时补偿与现有回收机制评估。 |

[Phase 2 并发及外层回滚](phase-2-order-deep-modules-report.md) · [会员预留到期](../ecommerce-member/src/main/java/com/ecommerce/member/service/impl/PointsReservationServiceImpl.java#L77) · [孤立预留扫描](../ecommerce-member/src/main/java/com/ecommerce/member/consumer/OrphanPointsReservationJob.java#L23) · [会员释放](../ecommerce-member/src/main/java/com/ecommerce/member/service/MemberOrderPaymentService.java#L44)

专项基线还复现两条旧支付行为。兼容入口允许传入的预读对象与消息订单号不同，锁与状态目标由消息定位，推荐归属由传入对象决定。只投影 spu_id 时，全 NULL 行可能由当前 MyBatis 映射返回 null 对象，旧推荐遍历抛出 NullPointerException，支付 CAS 回滚、异常向 MQ 容器传播。两条均保留并回归。

## 3. 新增测试在旧实现上的结果

先用 OrderMySqlFixture 的原 Spring 及专用 Docker MySQL 装配，运行旧消费者、旧调度、旧 OrderService。首次补测发现推荐字段归属和 NULL SPU 行映射的实际行为与测试预期不同，按旧实现真实输出建立断言后重跑。

```bash
scripts/test-order-phase1-mysql.sh -- mvn -B -ntp -pl ecommerce-order -am \
  -Dtest=OrderLifecycleTest,OrderLifecycleTransactionTest,OrderBaselineMySqlTest,OrderCheckoutTransactionTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

最终 **73 项通过**，含 2 项 Lifecycle 单元测试、36 项 Lifecycle MySQL 专项、23 项原合同与事务测试和 12 项原 Checkout 事务测试。0 失败、0 错误、0 跳过，14 次可观察锁等待。通过后才迁移生产代码。

## 4. 实际文件变更清单

O 和 T 分别指 ecommerce-order 的生产、测试 Java 包根。

| 类型 | 文件 |
|---|---|
| 生产新增 | O/lifecycle/{OrderLifecycle,OrderLifecycleImpl,OrderPaymentEvents}.java |
| 生产移动 | O/service/OrderExpiryJob.java → O/lifecycle/OrderExpiryJob.java |
| 生产修改 | O/consumer/{OrderPaidConsumer,StockReservedConsumer}.java、O/controller/{OrderController,AdminOrderController,AfterSaleController}.java、O/service/impl/OrderServiceImpl.java |
| 测试新增 | T/lifecycle/{OrderLifecycleFixture,OrderLifecycleTest,OrderLifecycleTransactionTest}.java |
| 测试修改 | T/architecture/OrderModuleBoundariesTest.java、T/baseline/OrderMySqlFixture.java、T/checkout/OrderCheckoutTransactionTest.java、T/consumer/OrderPaidConsumerTest.java、T/controller/{OrderControllerTest,AdminOrderControllerTest,AdminOrderControllerValidationTest}.java、T/service/impl/OrderServiceFixture.java、T/transaction/OrderSagaFlowContractTest.java |
| 文档 | docs/design-07-order-deep-modules.md、本报告 |

共享夹具在原 SQL/连接 trace 上增加影响行数记录。Checkout 的业务用例保留，代理断言检查实际 Checkout 写 Bean。旧订单测试和消息合同继续执行。

## 5. OrderLifecycle 接口与职责

- OrderLifecycle 提供 cancelByBuyer、updateFromAdmin、retryCompensationRefund。
- Events 提供 onPaymentStatus、stockReserved。包级 OrderPaymentEvents 持有事务外预读与原消息分支。
- Expiry 提供 findDue(int)、expire(Long)。列表读取无自建事务，单条关闭进入 REQUIRED。
- PaymentWrites 提供 confirmPayment(Order, OrderPaidMessage)、applyInventoryCompensation(OrderPaidMessage)，供 Events 和旧 Java 签名共同调用。包级 OrderLifecycleImpl 是核心操作、过期和支付写操作的唯一事务实现。 [生产接口](../ecommerce-order/src/main/java/com/ecommerce/order/lifecycle/OrderLifecycle.java)

## 6. 状态迁移所有权

| 持有者 | 条件与迁移 | 关键约束 |
|---|---|---|
| Lifecycle 支付 | PENDING 且付款在截止前 → PAID | 按消息号锁单，CAS 后按原明细规则生产推荐 |
| Lifecycle 到期支付 | PENDING 且付款时间等于或晚于截止 → CANCELLED | 状态、取消事件、退款标记及补偿原子提交 |
| Lifecycle 买家、管理、超时 | PENDING → CANCELLED | 原买家及商家整单权限，管理相同状态无操作 |
| Lifecycle 库存失败 | PENDING 或 PAID → CANCELLED | CANCELLED 消息，原为 PAID 且无标记时追加补偿 |
| Lifecycle 迟到支付与人工重试 | CANCELLED 保持 | 迟到支付以标记防重；人工重试允许重复 replay |
| Lifecycle 库存确认 | PENDING 或 PAID，仅置库存标志 | 既有单条条件更新 |
| Fulfillment | 交运、签收及原履约迁移 | 原实现持有，原发货与退款互斥规则 |
| AfterSales | 原售后、审批、退款迁移及占用证据 | 原实现持有，相关资格核实与清理行为保留 |

## 7. 原方法与辅助函数迁移

| 原方法 | 新位置 |
|---|---|
| cancelOrder、updateStatus、retryCompensationRefund | OrderLifecycleImpl.cancelByBuyer、updateFromAdmin、retryCompensationRefund |
| expiredPendingOrders、expirePendingOrder | OrderLifecycleImpl.findDue、expire |
| confirmPayment、applyInventoryCompensation | OrderLifecycleImpl 中 PaymentWrites 的同名入口 |
| paymentHasExpired、publishCancellation、lockOrderByNumber、requestCompensationRefund、enqueueCompensationRefund、ensureMerchantOwnsOrder、validateStatusTransition | 随调用者迁入 OrderLifecycleImpl |
| OrderPaidConsumer 原预读与分派、StockReservedConsumer 原 Mapper 调用 | OrderPaymentEvents.onPaymentStatus、stockReserved |
| paymentExpiresAt(Order) | 保留旧签名，仍复用 OrderPaymentWindow 计算 |

25 个旧声明保留，已迁移的方法只委托。原 Outbox、查询和 Checkout 的生产实现与事务所有者保持原样。

## 8. 消费者和调度接线

两个消费者以原 DTO 调 Events。支付 topic `order-paid`、group `${spring.application.name}-order-paid`，库存 topic `order-stock-reserved`、group `${spring.application.name}-stock-reserved`。OrderExpiryJob 移入 lifecycle，调用 Expiry，保留 200 条批次及 `${order.expiry-scan-ms:30000}`。买家取消、管理状态、售后控制器的补偿退款重试改为直接调用 Lifecycle。其余售后方法与角色定界保留。

## 9. 支付事务外预读与事务内锁

实际 MyBatis trace 的主要子句如下（省略投影，A/B 表示两个不同 JDBC 连接）。

```text
tx=false conn=A SELECT ... FROM order WHERE deleted=0 AND (order_no = ?)
tx=true  conn=B SELECT ... FROM order WHERE deleted=0 AND (order_no = ?) FOR UPDATE
tx=true  conn=B UPDATE order SET status=? WHERE deleted=0 AND (id = ? AND status = ?)
tx=true  conn=B SELECT spu_id FROM order_item WHERE deleted=0 AND (order_id = ?)
tx=true  conn=B INSERT INTO message_outbox ...
```

真实用例断言连接 A/B 不同，CAS、推荐写入与锁定读取在 B 同事务。独立观察者在 Outbox INSERT 成功但未提交时仍看到 PENDING 和 0 条事件。消费者进入非事务 Events，经该 Bean 调用 PaymentWrites 的 Spring REQUIRED 代理。重复与缺单保留预测路由，未把预读合并到加锁事务。

## 10. 原预读快照及锁定对象用途

预读状态决定支付消息是否下发写事务，缺单立即返回。入事务后按消息 orderNo 加锁，锁定对象的状态和创建时间决定 CAS、截止与退款。推荐仍用原预读对象的 ID 查 SPU，订单号作为 Outbox aggregate_id 及 eventId，用户也来自预读对象。兼容入口测试特意提供不同的预读对象，验证消息订单转为 PAID、预读订单保持 SHIPPED，推荐关联预读对象。正常 MQ 的预读仍按同一消息号。

## 11. CAS、补偿标记与 Outbox 原子性

原状态 CAS 条件为 ID、旧状态、deleted=0，成功按 1 行判断。退款标记存在时阻止自动再次追加退款请求。故障注入位于真实补偿 Outbox INSERT 后，更新的 CANCELLED、退款标记和两个事件一起回滚，异常由消息入口传出。重投可写一条取消和一条补偿。普通推荐测试通过独立连接观察提交前后的变化。

## 12. 真实 MySQL 并发结果

原 10 条锁等待路径全部通过。新增四组在赢家更新后用 latch 暂停，由独立连接从 performance_schema.data_lock_waits 观察实际阻塞后放行。每组确认两条业务连接。

| 新增竞争 | 最终状态及持久化效果 |
|---|---|
| 重复支付 | PAID，CAS 影响 1 行，推荐 1，退款 0 |
| 重复库存补偿 | CANCELLED，CAS 影响 1 行，退款标记为真，取消 1，补偿 1（replay=false） |
| 管理取消先于支付 | CANCELLED，管理 CAS 影响 1 行，取消 1，迟到退款 1，推荐 0 |
| 买家取消先于超时 | CANCELLED，真实 CAS 行数为 1、0，取消 1，退款标记保持 false |

## 13. 库存确认单条条件更新

实际 SQL 为原 Mapper 的 UPDATE order SET inventory_reserved=TRUE WHERE order_no=? AND status IN (0,1) AND deleted=0。待支付、重复同号、已支付、取消、已发货、已逻辑删除、缺失订单依次返回 1、1、1、0、0、0、0 行。报告匹配行数的驱动行为原样保留。终态只有合法订单置标志，无 Outbox；每次调用只有一条 tx=false SQL。

## 14. 过期扫描和逐条事务

原窗口边界到等号视为到期。NULL createdAt 原行为为不超时。扫描事务外按 deleted=0、status=0、created_at<=cutoff 过滤，再按 created_at、id 排序与 LIMIT。测试排除近期、NULL、已支付和逻辑删除行。调度单测核对默认批次 200、间隔 30000ms。隔离 MySQL 用例使首单在插 Outbox 后失败并回滚，次单不同连接独立关闭。后续扫描恢复首单，再重复扫描事件数保持不变。

## 15. 人工补偿退款重试

缺单 40010001，状态或标记不合格 40010019。原事务内按 ID FOR UPDATE，CANCELLED 且标记为真才发请求。原理由文本、replay=true 和重复人工重试均保留。Outbox 注入故障后没有重试行提交，订单状态和原标记保留，成功重复请求各写一条。售后申请退款重试继续走原入口。

## 16. HTTP、MQ、Feign 契约

真实 Spring MVC 装配对照 39 条路由，36 份 HTTP 黄金样本继续比较。9 个 topic 的存储与本地 RocketMQ wire 转换继续使用冻结样本。SENT 拒绝记账仍单独断言。取消维持原库存释放消息，带券或秒杀信息时追加对应旧释放事件，积分的取消处理仍由会员原消费者使用 order-cancelled。Feign 声明、DTO、MQ 消息和 HTTP 参数均保持原契约。

## 17. 架构与 Spring 装配

实际 Bean 核对核心、Expiry、PaymentWrites 使用同一写事务实现，Events 独立并无覆盖预读的事务，旧兼容服务没有重复代理入口。共享 Spring Fixture 禁用循环引用。静态检查覆盖 lifecycle 的旧服务/Controller 反向依赖，Checkout、Query、InternalApi 对 lifecycle 的逆向依赖（允许纯策略），两消费者的 Mapper 直接依赖及原 Controller 的 Mapper/Feign 依赖。Spring 路由表实际核对映射唯一。

```mermaid
flowchart LR
    MQ[支付及库存 Consumer] --> Events[OrderPaymentEvents]
    Events --> Read[Mapper 预读或库存确认]
    Events --> Contract[PaymentWrites 事务接口]
    HTTP[取消及补偿 HTTP] --> Core[Lifecycle 核心接口]
    Job[OrderExpiryJob] --> Expiry[Expiry 批次接口]
    Legacy[旧 OrderService] --> Contract
    Contract --> Impl[OrderLifecycleImpl 唯一写实现]
    Core --> Impl
    Expiry --> Impl
    Impl --> MQBox[事务内 Mapper 与 Outbox]
```

## 18. 完整测试及构建结果

隔离真实 MySQL 26.10.0。正式命令在同一个隔离容器中顺序执行。

```bash
scripts/test-order-phase1-mysql.sh -- bash -e -c '
  mvn -B -ntp -pl ecommerce-order -am test
  mvn -B -ntp -pl ecommerce-gateway -am test
  mvn -B -ntp -fae clean test
  mvn -B -ntp -Dmaven.test.skip=true package
'
```

| 命令 | 实际结果 |
|---|---|
| 订单 reactor | **447 项通过**，其中订单模块 **226**，35 项原订单 MySQL 套件加 37 项 Lifecycle MySQL，common Outbox MySQL 20 项，14 次实际锁等待。 |
| 网关 reactor | **90 项通过**，其中网关 **32**。 |
| 全仓 clean test | **1138 项通过**，订单模块 226，14 次实际锁等待。 |
| 分步 package | **BUILD SUCCESS**，按命令约定跳过测试执行。 |

三次正式测试均为 **0 失败、0 错误、0 跳过**。相比 186 项订单基线，新增 36 项 Lifecycle MySQL 行为、1 项 Spring 装配及代理、2 项单测、1 项字节码约束，共 40，订单模块与全仓均净增 40。迁移后定向回归 **180 通过**。本机验收日志目录为 `/tmp/ecommerce-order-3a.DLzTZM`。

## 19. 未执行项与技术债

真实网关网络、Feign 对端、Broker 重试及 JDBC 提交失败窗口留待专用环境。本地已验证原异常传播与调试替身后的数据提交/回滚。历史缺陷见 §2。保留单次 clean verify 的 Saga 类路径问题，按已有分步验收，Saga 测试仍实际运行。隔离 MySQL 仍通过原脚本手动启用。

## 20. Phase 3A 独立回滚

按 §4 回退本阶段新增实现、依赖接线、任务位置与测试适配到 Phase 2 的 2584a17。新增接口行为测试可切回旧入口运行，已有 73 项定向测试通过记录。回滚按原四步命令复验，无需迁移数据库或 MQ 合约。

## 21. Git diff --stat

比较基线为 2584a17，使用临时索引纳入本阶段新文件。实际暂存区保持为空。

```text
 docs/design-07-order-deep-modules.md                                     |  22 +-
 docs/phase-3a-order-deep-modules-report.md                               | 217 ++++++++++++
 .../src/main/java/com/ecommerce/order/consumer/OrderPaidConsumer.java    |  34 +-
 .../main/java/com/ecommerce/order/consumer/StockReservedConsumer.java    |   6 +-
 .../main/java/com/ecommerce/order/controller/AdminOrderController.java   |   7 +-
 .../main/java/com/ecommerce/order/controller/AfterSaleController.java    |   6 +-
 .../src/main/java/com/ecommerce/order/controller/OrderController.java    |  10 +-
 .../java/com/ecommerce/order/{service => lifecycle}/OrderExpiryJob.java  |   9 +-
 .../src/main/java/com/ecommerce/order/lifecycle/OrderLifecycle.java      |  37 +++
 .../src/main/java/com/ecommerce/order/lifecycle/OrderLifecycleImpl.java  | 264 +++++++++++++++
 .../src/main/java/com/ecommerce/order/lifecycle/OrderPaymentEvents.java  |  47 +++
 .../src/main/java/com/ecommerce/order/service/impl/OrderServiceImpl.java | 190 +----------
 .../java/com/ecommerce/order/architecture/OrderModuleBoundariesTest.java |  23 ++
 .../src/test/java/com/ecommerce/order/baseline/OrderMySqlFixture.java    |  34 +-
 .../java/com/ecommerce/order/checkout/OrderCheckoutTransactionTest.java  |   2 +-
 .../test/java/com/ecommerce/order/consumer/OrderPaidConsumerTest.java    |  25 +-
 .../java/com/ecommerce/order/controller/AdminOrderControllerTest.java    |   4 +
 .../ecommerce/order/controller/AdminOrderControllerValidationTest.java   |  20 +-
 .../test/java/com/ecommerce/order/controller/OrderControllerTest.java    |   6 +-
 .../test/java/com/ecommerce/order/lifecycle/OrderLifecycleFixture.java   |  31 ++
 .../src/test/java/com/ecommerce/order/lifecycle/OrderLifecycleTest.java  |  52 +++
 .../com/ecommerce/order/lifecycle/OrderLifecycleTransactionTest.java     | 626 +++++++++++++++++++++++++++++++++++
 .../test/java/com/ecommerce/order/service/impl/OrderServiceFixture.java  |   6 +-
 .../java/com/ecommerce/order/transaction/OrderSagaFlowContractTest.java  |  12 +-
 24 files changed, 1420 insertions(+), 270 deletions(-)
```

## 22. Phase 3B 前置条件

等待人工 Code Review 及下一阶段独立授权。后续售后和履约接口接线需继续遵循状态所有权矩阵，以已验证的 HTTP/MQ 契约和 14 条实际锁等待为基线，保持发货、占用与退款互斥语义。
