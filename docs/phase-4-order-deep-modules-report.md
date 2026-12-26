# 候选方案 07 · Phase 4 运维抽取与兼容层退役

## Git 与前置核查

起点为 master 的独立 Phase 3C 提交 fcd652b89c42566b3d169f7165a2d617a24d4146，父提交 6ce7f42，起始与 origin/master 一致。已跟踪文件和索引起始干净。原本地未跟踪项为 .openidea/、docs/architecture-review-2026-12-26.html 和 docs/phase-0-order-deep-modules-report.md。

核对完整 Phase 3C 提交及七份设计、验收资料。ShippingEvidence 不持有事务，RefundShippingInterlock 只读 AfterSaleMapper，Claims.claim 是原 REQUIRED，三种确认/直接释放无自建事务。锁序仍为订单锁、证据核实、退款 key 短路或 case 锁，人工拒绝保持 noRollbackFor。旧 ShippingClaimReaper 没有运行引用，Claims→AfterSaleService、Claims→ShippingClaimReaper、AfterSaleService→ShippingClaimReaper 三个旧依赖已消除。原锁等待断言、黄金资源和库存、支付、Checkout 业务未在 Phase 3C 修改。

隔离脚本复跑 Phase 3C 基线得到订单 reactor 509（订单 288）、网关 reactor 90、全仓 1200，全部 0 失败、0 错误、0 跳过。订单 reactor 与全仓均观察到 19 次真实锁等待，分步 package 成功。

## 原运维入口矩阵

服务使用订单数据源上的 common OutboxAutoConfiguration、OutboxMapper、OutboxMessage 及同一 OutboxService。订单模块没有独立的 Outbox Mapper 或 Entity 实现。订单 Publisher 仍持有轮询、租约和 SEND_OK 确认，运维与生产共用表。

平台网关按 admin 角色、用户类型及 orders 权限校验此组路径。订单服务直连接口沿用无额外角色头校验的原行为。前端运维可走订单路由，也可由 monitor 运维接口通过 OrderReliabilityClient 转发。参数与权限证据见 [订单 Controller](../ecommerce-order/src/main/java/com/ecommerce/order/controller/AdminOrderController.java)、[网关 AuthFilter](../ecommerce-gateway/src/main/java/com/ecommerce/gateway/filter/AuthFilter.java) 和 [Monitor Feign](../ecommerce-monitor/src/main/java/com/ecommerce/monitor/client/OrderReliabilityClient.java)。

| 原 HTTP 入口 | 参数与范围 | 行为、返回与目标能力 |
| --- | --- | --- |
| GET /api/v1/admin/orders/outbox | 可选 status、topic、aggregateId，page=1、size=10，最小 1。aggregateType 固定 order，HTTP 无 eventType 筛选。空字符串按实际字符串匹配。 | 按 created_at、id 倒序。Page 和原 OutboxMessageVO，Long 字符串、秒级时间、显式 null。目标 messages。 |
| GET /api/v1/admin/orders/outbox/summary | 同筛选，无分页。 | 原 common 忽略 status，按其余条件统计各状态及耗尽数、PENDING/FAILED 的最早创建时间。无结果为零计数及 null。目标 summary。 |
| POST /api/v1/admin/orders/outbox/retry | body.messageId 必填，按 ID，原无 aggregateType 限制。 | PENDING/FAILED 允许，包括耗尽及未来重试时间的行。SENT、SENDING（含过期）及缺失行返回 0。仅影响一行返回 1。目标 retryOne。 |
| POST /api/v1/admin/orders/outbox/retry-batch | limit 必填 1–100，且 status 或非空 topic/aggregateId。固定 order。 | 默认 PENDING/FAILED，可显式 PENDING、FAILED 或到期 SENDING。SENT 和其他状态返回 400，活动租约不更新，无匹配返回 0。单 SQL 带 LIMIT，返回实际影响行数，无新增排序。目标 retryBatch。 |

四个原入口均无自建事务。重试成功的同一 UPDATE 置 PENDING、retry_count=0、last_error=NULL、next_retry_at=原秒级当前时刻。缺字段和批量校验报原 HTTP 400。无法将列表的 status 转成整数时，原共用 advice 返回 HTTP 500/code500。数据库故障由 common 翻译为 OutboxPersistenceException，原 advice 返回 HTTP 500，隐藏底层原因。[方案 01 实现](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxServiceImpl.java)

发布申请使用 ID、当前状态、retry_count、next_retry_at 和到期条件，并要求未耗尽。只有原 CAS 影响一行才能取得 120 秒租约。完成匹配 ID、SENDING、截止及 retry_count，过期回收或人工重置后旧持有者失去原 CAS。common 实库套件已覆盖双实例竞争、旧租约和秒级回拨限制。本轮通过真实 HTTP 验证运维不绕过活动租约保护，过期重置后旧完成失败，SENT 拒绝凭证不会进入候选。没有新增锁等待场景，保留原 19 条。

## 25 个旧声明的实施前退役清点

以 fcd652b 中的 service/OrderService.java 和 service/impl/OrderServiceImpl.java 为准。表内旧方法均无自建事务，原跨代理事务依旧由目标能力持有。生产 Java 运行调用只有 AdminOrderController 的四个运维入口。全仓搜索包括 Java、测试、配置、XML、SPI、Bean 名、反射及构建资源。实际找到的旧反射测试是商家订单号测试，测试类名称含 OrderService 的积分测试已直接调用 Checkout。历史文档引用用于追溯。

下表中的“直接”表示原参数及返回形状在替换入口中不变。原测试类名为基线名称，后续迁移与替代覆盖见下一节。

| 旧 Java 签名 | 原生产 / 测试调用 | 原职责及委托 | 能力入口与退役条件 |
| --- | --- | --- | --- |
| OrderVO createOrder(Long, CreateOrderRequest) | 无 / OrderServiceImplTest、OrderBaselineMySqlTest、OrderCheckoutTransactionTest、OrderSagaFlowContractTest | Checkout 委托 | Checkout.place 直接。首次、重放、补偿、Saga、事务回归。 |
| OrderVO getOrder(Long, Long) | 无 / OrderServiceImplTest | 买家详情委托 | BuyerOrderDetails.buyerDetail 直接。归属、缺单、视图及明细。 |
| OrderVO getOrderByOrderNo(Long, String) | 无 / 无 | 详情委托 | OrderQueries.buyerDetailByNumber 直接。原买家路由和快照契约。 |
| OrderVO getOrderByCheckoutRequest(Long, String) | 无 / 无 | Checkout 委托 | Checkout.recover 直接。恢复黄金样本。 |
| Result&lt;Void&gt; cleanPurchasedCartItems(Long, String, List&lt;CheckoutCartLine&gt;) | 无 / OrderServiceImplTest | Checkout 委托 | Checkout.cleanPurchasedCart 直接。清车异常与重试行为。 |
| Page&lt;OrderVO&gt; listByUser(Long, int, int) | 无 / OrderServiceImplTest | 调四参重载并补 null | Queries.buyerOrders 补 null。原分页单测。 |
| Page&lt;OrderVO&gt; listByUser(Long, int, int, Integer) | 无 / 三参重载间接 | 买家列表委托 | Queries.buyerOrders 直接。分页、状态和黄金样本。 |
| List&lt;OrderSummaryVO&gt; listSummariesByUser(Long, int) | 无 / OrderServiceImplTest | 买家摘要委托 | Queries.buyerSummaries 直接。摘要及空结果。 |
| void cancelOrder(Long, Long) | 无 / OrderBaselineMySqlTest、OrderLifecycleTransactionTest、OrderServiceImplTest | Lifecycle 委托 | Lifecycle.cancelByBuyer 直接。保留并发及错误码断言。 |
| LocalDateTime paymentExpiresAt(Order) | 无 / 无 | 提取 createdAt 委托策略 | OrderPaymentWindow.expiresAt(createdAt)。截止等号与现有支付/查询回归。 |
| List&lt;Long&gt; expiredPendingOrders(int) | 无 / OrderLifecycleTransactionTest | Expiry 委托 | Expiry.findDue 直接。原 cutoff、排序和批次。 |
| void expirePendingOrder(Long) | 无 / OrderBaselineMySqlTest、OrderLifecycleTransactionTest | Expiry 委托 | Expiry.expire 直接。原逐单事务和真实并发。 |
| Page&lt;OrderVO&gt; listAll(int, int, Integer) | 无 / OrderServiceImplTest | Management 委托 | Management.platformOrders 直接。分页和合同。 |
| Page&lt;OrderVO&gt; listByMerchant(Long, int, int, Integer) | 无 / OrderServiceImplMerchantTest | Management 委托 | Management.merchantOrders 直接。保留商家分页和历史归属断言。 |
| List&lt;String&gt; listOrderNosByMerchant(Long) | 无 / OrderServiceImplMerchantTest 反射 | 内部投影委托 | InternalApi.merchantOrderNumbers 直接调用。保留返回订单号断言。 |
| boolean merchantOwnsEntireOrder(Long, String) | 无 / 无 | 内部投影委托 | InternalApi.merchantOwnsEntireOrder 直接。原整单授权。 |
| List&lt;Order&gt; listForRecon(LocalDateTime, LocalDateTime) | 无 / OrderServiceImplTest | 直接转发 Mapper 的实体查询 | InternalApi.reconciliationByCreatedAt 使用同 Mapper，返回现有 common ReconOrderVO。迁移数量断言并验证映射。 |
| void updateStatus(Long, Integer, String, Long) | 无 / OrderLifecycleTransactionTest、OrderServiceImplTest | Lifecycle 委托 | Lifecycle.updateFromAdmin 直接。越权、合法状态、CAS 和并发。 |
| void applyInventoryCompensation(OrderPaidMessage) | 无 / OrderServiceImplTest、OrderSagaFlowContractTest | PaymentWrites 委托 | 消费者/Events.onPaymentStatus 用相同消息进入原事务。状态、Outbox、Saga 幂等断言保留。 |
| void retryCompensationRefund(Long) | 无 / OrderLifecycleTransactionTest | Lifecycle 委托 | Lifecycle.retryCompensationRefund 直接。实库回滚、业务标记和重复重试。 |
| boolean confirmPayment(Order, OrderPaidMessage) | 无 / OrderServiceImplTest、OrderLifecycleTransactionTest | PaymentWrites 委托 | Events.onPaymentStatus 仅接收消息，调用方不能提供预读对象。使用状态和消息结果断言替代旧 Java 返回值断言。 |
| Page&lt;OutboxMessageVO&gt; listOutbox(OutboxQuery, int, int) | AdminOrderController / 两个运维 HTTP 套件及 OrderServiceImplTest | common 查询并投影 | OutboxOperations.messages，Filter 替代旧 OutboxQuery，内部固定 order，分页与投影不变。 |
| OutboxSummary getOutboxSummary(OutboxQuery) | AdminOrderController / AdminOrderControllerTest、OrderServiceImplTest | common 汇总转发 | OutboxOperations.summary，Filter，原摘要直接返回。 |
| int retryOutboxMessage(Long) | AdminOrderController / 两个 Controller 测试、OrderServiceImplTest | boolean 转 0/1 | OutboxOperations.retryOne 直接保留 0/1 与 ID 范围。 |
| int retryOutboxBatch(OutboxQuery, int) | AdminOrderController / 两个 Controller 测试、OrderServiceImplTest | common 条件更新转发 | OutboxOperations.retryBatch，Filter 转原 common 查询，返回实际影响行数。 |

## 分段执行与验证

| 阶段 | 实际结果 |
| --- | --- |
| 4A-1 旧生产实现 | 新运维 MySQL 12 项、原 common MySQL 20 项。网关定向 AuthFilter 32 项（含新增四条 Outbox 路径）。均通过。初次 testCompile 发现 fixture 的 status(long) 与 MockMvc 静态方法同名。第二次运行确认查询类型不匹配的既有结果是 500，按原实测补齐断言。两次均早于生产改动。 |
| 4A-2 运维抽取 | 订单 reactor 521（订单 300）、19 次锁等待，网关 reactor 94。新旧 Outbox、common MySQL 和契约全部通过。 |
| 4B 调用迁移与退役 | 订单 reactor 521（订单 300）、19 次锁等待。初次迁移跑出商家订单号测试夹具缺少原 Mapper 默认方法和新支付证据夹具明细主键碰撞。分别恢复原 mock 委托及调整 fixture ID，业务断言保持。修正后通过。 |
| 4C 最终架构 | 订单架构及实库专项 153 项、common MySQL 20 项、19 次锁等待。首次调度发现测试将 Spring 包装后的 Runnable 误认为原对象，改用 ScheduledTask 的公共标识对照三条注册，修正后通过。 |

通过的各次测试均为 0 失败、0 错误、0 跳过。脚本使用临时 MySQL 26.10.0，载入原 DDL 和迁移，按 sandbox 标记与凭据验证来源，并隔离 common Outbox 数据库。没有运行目标环境数据库写入。独立观察连接、SQL trace 和 performance_schema.data_lock_waits 均复用。

~~~bash
scripts/test-order-phase1-mysql.sh -- mvn -B -ntp -pl ecommerce-order -am \
  -Dtest=OrderOutboxOperationsMySqlTest,OutboxServiceMySqlIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test

scripts/test-order-phase1-mysql.sh -- mvn -B -ntp -pl ecommerce-order -am \
  -Dtest=OrderModuleBoundariesTest,OrderFinalAssemblyMySqlTest,OrderBaselineMySqlTest,OrderCheckoutTransactionTest,OrderLifecycleTransactionTest,OrderFulfillmentTransactionTest,OrderAfterSalesTransactionTest,ShippingEvidenceTransactionTest,ShippingRefundInterlockTest,OrderOutboxOperationsMySqlTest,OutboxServiceMySqlIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
~~~

### OrderOutboxOperations

放在订单模块内的 outboxoperations 包。接口接受 Filter(topic, status, aggregateId)，提供 messages(Filter,int,int)、summary(Filter)、retryOne(Long) 和 retryBatch(Filter,int)。包内实现固定查询、汇总、批量重试的 order 范围，负责原 Page 和 VO 投影。Controller 保留原请求绑定、必填及空筛选检查。单条仍将 common 的 boolean 映射成 0/1，保留任意 aggregateType 的原按 ID 语义。实现无自建事务，无 Mapper、Feign 或 Publisher 依赖。

实库观测批量条件为 aggregate_type、aggregate_id、topic 和状态的原组合，显式 SENDING 增加 next_retry_at <= ?。单条 SQL 仍只有 ID 与状态筛选，实际影响行数 1、1、0、0、0、0。批量实测影响行数 1、2、2、1、0。其他 aggregateType、topic、aggregateId 及未到期行未被更新。持久化失败通过原 mapper 故障注入，保持 HTTP 500 及原有行状态。真实 common 初始领取及活动租约条件、HTTP 过期重置、旧完成拒绝及下一租约可成功完成状态迁移均经过测试。这里最后的状态更新使用 common markSent，实际发送确认和本地 wire 转换仍由原 Publisher 套件覆盖。

### 旧测试迁移与退役

| 原资产 | 迁移及覆盖 |
| --- | --- |
| OrderServiceImplTest（51 项） | CheckoutBehavior 25、QueriesBehavior 8、LifecycleBehavior 12、InternalApiBehavior 的对账 1、OutboxOperationsTest 5。原业务断言继续保留。 |
| OrderServiceImplMerchantTest（11 项） | QueriesMerchant 10，InternalApiBehavior 商家订单号 1。移除对旧方法名的反射，原订单号断言继续执行。 |
| OrderServicePointsReservationTest（6 项） | 原已直调 Checkout，仅按模块移动为 OrderCheckoutPointsReservationTest，原用例保留。 |
| OrderPaidConsumerTest（5 项） | 移至 lifecycle 的 OrderPaidConsumerRoutingTest，继续以实际消费者和包内写能力验证路由。 |
| 两个 Saga 用例 | 保留跨模块测试及既有付款、库存替身，普通下单改用 Checkout，补偿改用真实 OrderPaidConsumer→Events。原重复处理、载荷、推荐和状态迁移断言继续执行。 |
| OrderBaselineMySqlTest、OrderLifecycleTransactionTest、OrderCheckoutTransactionTest | 旧下单、取消、过期、管理和退款重试改走原事务代理。原并发栅栏、故障注入、独立连接和冻结载荷保持。 |
| AdminOrderControllerTest、AdminOrderControllerValidationTest | Mock 改为窄能力。框架校验仍走原 Controller。业务过滤白名单测试通过真实运维实现与 common 校验。 |

退役的旧结构断言为 Checkout 测试中旧 createOrder 方法无事务属性、Lifecycle 测试中旧门面没有代理，以及商家订单号测试对旧方法名的反射。前两项仍在对应原用例中验证真实 Checkout 与 Lifecycle 代理、事务外 recovery/预读及实际写入，商家结果断言改为直调。旧 latePayment 测试的 boolean false 无公开返回入口，改在消费者路径断言无状态 CAS、仍写原补偿事件。旧对账实体转发测试改为实际内部对账投影，并保持结果条数、增加订单号、金额、状态和更新时间断言。

原 compatibilityPaymentUsesMessageNumberForLockAndSuppliedSnapshotForRecommendation 已随兼容签名退役，用 paidConsumerUsesThePreReadBuyerForRecommendationAndLocksByMessageNumber 替换。新用例在原事务外读后，由独立连接修改同一订单的买家字段，验证事务内仍按消息订单号锁读，推荐使用原预读买家，推荐的 aggregate_id 和 SPU 仍属于消息订单，另一订单状态不变。原第二条 NULL SPU 回滚复现继续从 MQ 触发。

### BUG-07-003 可达性复核

旧 Java 两参数 confirmPayment 和直接补偿入口随 OrderService 删除。OrderLifecycle 的公开 API 已无接收预读实体的方法。内部 OrderPaymentWrites 接口是包内类型，唯一实现位于包内 OrderLifecycleImpl。仅 OrderPaymentEvents 生产调用。它用同一消息号先查，再把结果与该消息传给写代理。外部提交“不一致实体和消息号”这条旧路径已退役。内部原算法继续按消息号锁读并使用预读实体构建推荐。未增加业务约束，未改变补偿或推荐来源。

## 最终能力和事务验证

~~~mermaid
flowchart LR
    MVC --> Queries[OrderQueries]
    MVC --> Internal[OrderInternalApi]
    MVC --> Checkout[OrderCheckout]
    MVC --> Lifecycle[OrderLifecycle]
    MVC --> Sales[OrderAfterSales]
    MVC --> Fulfillment[OrderFulfillment]
    MVC --> Ops[OrderOutboxOperations]
    MQ --> Checkout
    MQ --> Lifecycle
    MQ --> Sales
    MQ --> Fulfillment
    Jobs --> Lifecycle
    Jobs --> Fulfillment
    Jobs --> Publisher[原 OrderOutboxPublisher]
    Checkout --> Buyer[BuyerOrderDetails / OrderViews]
    Queries --> Scoped[OrderMerchantScope]
    Internal --> Scoped
    Lifecycle --> Scoped
    Checkout --> Window[OrderPaymentWindow]
    Queries --> Window
    Internal --> Window
    Lifecycle --> Window
    Sales --> Evidence[ShippingEvidence]
    Fulfillment --> Evidence
    Sales --> Interlock[RefundShippingInterlock]
    Fulfillment --> Interlock
    Ops --> Common[原 common OutboxService]
    Publisher --> Common
~~~

| 能力 | 原事务所有权与验证 |
| --- | --- |
| Queries、InternalApi、OutboxOperations | 读与运维动作无自建事务。共享规则保持原读取方式。OutboxOperations 的四个公共方法无事务属性。 |
| Checkout | place 和独立 SeckillIntake.accept 分别进入原 REQUIRED，recover 和清车无自建事务。外层加入、三表原子性、同步 Feign 与券 REQUIRES_NEW 回归。 |
| Lifecycle | 取消、管理更新、过期逐单、人工补偿重试和包内支付写保持原 REQUIRED。支付预读、库存确认和到期扫描无自建事务。 |
| AfterSales | apply、review、retryRefund、finish 使用原事务代理。资格及查询无自建事务，人工拒绝 noRollbackFor 保持，另连接见唯一 SENT。 |
| Fulfillment | advance 和 claim 分别承担原 REQUIRED。确认、直接释放、人工过期核实及定时清理无自建事务。ShippingEvidence 继承调用方已有事务，RefundShippingInterlock 延用原调用方订单锁。 |

Spring 测试禁用循环引用并验证七个能力的唯一实现。管理和买家视图共用查询 Bean，售后三个接口共用原代理。用 Spring ScheduledAnnotationBeanPostProcessor 从实际装配的 Bean 读取注册项，确认只有到期关闭、占用回收、Outbox 发布三条，未启动定时执行。字节码检查验证旧类型不存在、六个消费者和两个业务任务的窄接口、Controller 无 Mapper/Feign、查询不反向访问写模块，以及 Evidence/Interlock 与发布运维边界。

定向和最终验收覆盖原 19 条锁路径。支付/取消、支付/过期、占用/售后、占用/人工退款分别双向，结算同/不同指纹两条，再加重复支付、重复补偿、管理取消/支付、买家取消/超时、重复售后、重复审核、重复退款结果、重复占用、确认/释放九条。仍以真实 InnoDB 等待作为断言，事件数、CAS 行数、提交和回滚均由原测试检查。Outbox 新增的是同一租约下的两种入口交错，未新增 InnoDB 等待计数。

本地保留并验证 39 条 HTTP 路由、36 份冻结 HTTP 样本、9 个 MQ topic 的存储及 wire 样本。Feign、网关生产路由、MQ 消费者主题与组的生产文件无差异。网关授权覆盖订单运维四条路由的两个平台角色、有无 orders 权限、商家、运营、买家和匿名分支。实际网关、远程 Feign、真实 Broker 均未联调。

## 文件与回滚

- 生产新增 order/outboxoperations/{OrderOutboxOperations,OrderOutboxOperationsImpl}.java 和 order/lifecycle/OrderPaymentWrites.java。修改 AdminOrderController、OrderLifecycle、OrderLifecycleImpl 和 OrderPaymentEvents。
- 生产删除 service/OrderService.java 与 service/impl/OrderServiceImpl.java。保留作为事务所有者的 AfterSaleService、OrderFulfillmentService、CouponReleaseOutboxService、Checkout 和秒杀算法，以及两条仍在使用的 Mapper 默认查询。Publisher、common、其他服务生产、DDL 与配置均维持原状。
- 测试文件与数据见后附 Git 统计及迁移表。冻结资源完全没有更新。旧测试装配 OrderServiceFixture 随兼容层退役。新增两个独立的 real MySQL 装配/运维测试类以及网关授权覆盖。Phase 4 改动未提交。
- Phase 4 可整体回退到 fcd652b 对应的 Java 与测试，恢复 AdminOrderController 对旧 Outbox 入口与旧兼容接口，保留 Phase 3C 的占用实现。回滚按工作区增量或未来独立提交执行，使用同一 MySQL 脚本复跑订单 288／全仓 1200 基线。没有 DDL 或数据回补，没有消息迁移。

## 历史缺陷与未执行项

BUG-07-001/002/004 的原用例及业务行为仍在。BUG-07-003 的旧入口风险按上述可达性结论关闭。BUG-07-005 确认重复 Outbox，库存侧有订单级串行化、topic/orderNo 唯一键及已取消保护，替身验证重复调用不会再次 consume。建议按 P2 重复事件治理登记，实际跨服务重复投递及库存数量仍待验证。完整复现、治理归属及风险关闭条件见 [候选方案总结](order-deep-modules-final-report.md)。

仍待验证 JDBC 提交失败、远程成功后应答丢失、订单本地回滚后真实仓储撤销以及实际网关、跨服务 Feign 和 Broker。隔离 MySQL 尚非 CI 强制门槛，已知单次 clean verify 的 Saga 类路径问题沿用分步命令，本轮 Saga 用例实际运行。

## 正式验收与对账

~~~bash
scripts/test-order-phase1-mysql.sh -- bash -e -c '
  mvn -B -ntp -pl ecommerce-order -am test
  mvn -B -ntp -pl ecommerce-gateway -am test
  mvn -B -ntp -fae clean test
  mvn -B -ntp -Dmaven.test.skip=true package
'
~~~

| 正式命令 | Phase 3C | Phase 4 |
| --- | ---: | ---: |
| 订单 reactor（订单模块） | 509（288） | 526（305） |
| 网关 reactor（网关模块） | 90（32） | 94（36） |
| 全仓 clean test | 1200 | 1221 |
| 分步 package | BUILD SUCCESS | BUILD SUCCESS |

三组测试均为 **0 失败、0 错误、0 跳过**。真正启用了订单和 common 的隔离 MySQL 套件。订单 reactor 和全仓各记录 19 次实际锁等待。订单净增 17 项，包括运维实库 12、最终字节码 3、Spring 装配与调度 2。网关新增 4 项参数化路径用例。旧有效用例迁移保持数量，结构断言按上表替换，没有缩减现有业务测试。全仓净增 21 项。分步 package 按原 CI 命令跳过测试，测试结果来自前一独立步骤。

本地日志 /tmp/ecommerce-order-phase4.1gxKyU 下包含 baseline-、outbox-old-、4a-、4b-、4c- 以及 final- 各组。正式验收符合七个能力、旧门面退役、无循环、锁等待、39 路由、36 HTTP 样本、9 MQ topic 以及分步打包的要求。

## 实际路径清单

~~~text
M	docs/design-07-order-deep-modules.md
A	docs/order-deep-modules-final-report.md
A	docs/phase-4-order-deep-modules-report.md
M	ecommerce-gateway/src/test/java/com/ecommerce/gateway/AuthFilterAuthorizationTest.java
M	ecommerce-order/src/main/java/com/ecommerce/order/controller/AdminOrderController.java
M	ecommerce-order/src/main/java/com/ecommerce/order/lifecycle/OrderLifecycle.java
M	ecommerce-order/src/main/java/com/ecommerce/order/lifecycle/OrderLifecycleImpl.java
M	ecommerce-order/src/main/java/com/ecommerce/order/lifecycle/OrderPaymentEvents.java
A	ecommerce-order/src/main/java/com/ecommerce/order/lifecycle/OrderPaymentWrites.java
A	ecommerce-order/src/main/java/com/ecommerce/order/outboxoperations/OrderOutboxOperations.java
A	ecommerce-order/src/main/java/com/ecommerce/order/outboxoperations/OrderOutboxOperationsImpl.java
D	ecommerce-order/src/main/java/com/ecommerce/order/service/OrderService.java
D	ecommerce-order/src/main/java/com/ecommerce/order/service/impl/OrderServiceImpl.java
A	ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderFinalAssemblyMySqlTest.java
M	ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderModuleBoundariesTest.java
M	ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderBaselineMySqlTest.java
M	ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderMySqlFixture.java
A	ecommerce-order/src/test/java/com/ecommerce/order/checkout/OrderCheckoutBehaviorTest.java
R064	ecommerce-order/src/test/java/com/ecommerce/order/service/impl/OrderServicePointsReservationTest.java	ecommerce-order/src/test/java/com/ecommerce/order/checkout/OrderCheckoutPointsReservationTest.java
M	ecommerce-order/src/test/java/com/ecommerce/order/checkout/OrderCheckoutTransactionTest.java
M	ecommerce-order/src/test/java/com/ecommerce/order/controller/AdminOrderControllerTest.java
M	ecommerce-order/src/test/java/com/ecommerce/order/controller/AdminOrderControllerValidationTest.java
A	ecommerce-order/src/test/java/com/ecommerce/order/internalapi/OrderInternalApiBehaviorTest.java
A	ecommerce-order/src/test/java/com/ecommerce/order/lifecycle/OrderLifecycleBehaviorTest.java
M	ecommerce-order/src/test/java/com/ecommerce/order/lifecycle/OrderLifecycleFixture.java
M	ecommerce-order/src/test/java/com/ecommerce/order/lifecycle/OrderLifecycleTransactionTest.java
R088	ecommerce-order/src/test/java/com/ecommerce/order/consumer/OrderPaidConsumerTest.java	ecommerce-order/src/test/java/com/ecommerce/order/lifecycle/OrderPaidConsumerRoutingTest.java
A	ecommerce-order/src/test/java/com/ecommerce/order/outboxoperations/OrderOutboxOperationsFixture.java
A	ecommerce-order/src/test/java/com/ecommerce/order/outboxoperations/OrderOutboxOperationsMySqlTest.java
A	ecommerce-order/src/test/java/com/ecommerce/order/outboxoperations/OrderOutboxOperationsTest.java
A	ecommerce-order/src/test/java/com/ecommerce/order/query/OrderQueriesBehaviorTest.java
R059	ecommerce-order/src/test/java/com/ecommerce/order/service/impl/OrderServiceImplMerchantTest.java	ecommerce-order/src/test/java/com/ecommerce/order/query/OrderQueriesMerchantTest.java
D	ecommerce-order/src/test/java/com/ecommerce/order/service/impl/OrderServiceFixture.java
D	ecommerce-order/src/test/java/com/ecommerce/order/service/impl/OrderServiceImplTest.java
M	ecommerce-order/src/test/java/com/ecommerce/order/transaction/OrderSagaFlowContractTest.java
~~~

## Git diff --stat

当前 HEAD 仍是 fcd652b，原实际索引未改动，三个已有未跟踪项不在统计范围。以下使用临时索引纳入本阶段新增、自原类移动及删除的文件。

~~~text
 docs/design-07-order-deep-modules.md                                      |  49 +-
 docs/order-deep-modules-final-report.md                                   | 135 ++++++
 docs/phase-4-order-deep-modules-report.md                                 | 273 +++++++++++
 .../src/test/java/com/ecommerce/gateway/AuthFilterAuthorizationTest.java  |  37 ++
 .../main/java/com/ecommerce/order/controller/AdminOrderController.java    |  22 +-
 .../src/main/java/com/ecommerce/order/lifecycle/OrderLifecycle.java       |  11 -
 .../src/main/java/com/ecommerce/order/lifecycle/OrderLifecycleImpl.java   |   2 +-
 .../src/main/java/com/ecommerce/order/lifecycle/OrderPaymentEvents.java   |   2 +-
 .../src/main/java/com/ecommerce/order/lifecycle/OrderPaymentWrites.java   |  11 +
 .../java/com/ecommerce/order/outboxoperations/OrderOutboxOperations.java  |  17 +
 .../com/ecommerce/order/outboxoperations/OrderOutboxOperationsImpl.java   |  59 +++
 .../src/main/java/com/ecommerce/order/service/OrderService.java           |  45 --
 .../src/main/java/com/ecommerce/order/service/impl/OrderServiceImpl.java  | 184 -------
 .../com/ecommerce/order/architecture/OrderFinalAssemblyMySqlTest.java     | 115 +++++
 .../java/com/ecommerce/order/architecture/OrderModuleBoundariesTest.java  |  93 +++-
 .../test/java/com/ecommerce/order/baseline/OrderBaselineMySqlTest.java    |  16 +-
 .../src/test/java/com/ecommerce/order/baseline/OrderMySqlFixture.java     |  21 +-
 .../test/java/com/ecommerce/order/checkout/OrderCheckoutBehaviorTest.java | 630 ++++++++++++++++++++++++
 .../OrderCheckoutPointsReservationTest.java}                              | 124 +++--
 .../java/com/ecommerce/order/checkout/OrderCheckoutTransactionTest.java   |  14 +-
 .../java/com/ecommerce/order/controller/AdminOrderControllerTest.java     |  18 +-
 .../ecommerce/order/controller/AdminOrderControllerValidationTest.java    |  47 +-
 .../com/ecommerce/order/internalapi/OrderInternalApiBehaviorTest.java     | 105 ++++
 .../java/com/ecommerce/order/lifecycle/OrderLifecycleBehaviorTest.java    | 241 +++++++++
 .../test/java/com/ecommerce/order/lifecycle/OrderLifecycleFixture.java    |  31 +-
 .../java/com/ecommerce/order/lifecycle/OrderLifecycleTransactionTest.java | 106 ++--
 .../OrderPaidConsumerRoutingTest.java}                                    |  26 +-
 .../ecommerce/order/outboxoperations/OrderOutboxOperationsFixture.java    |  11 +
 .../ecommerce/order/outboxoperations/OrderOutboxOperationsMySqlTest.java  | 365 ++++++++++++++
 .../com/ecommerce/order/outboxoperations/OrderOutboxOperationsTest.java   | 126 +++++
 .../src/test/java/com/ecommerce/order/query/OrderQueriesBehaviorTest.java | 201 ++++++++
 .../OrderQueriesMerchantTest.java}                                        | 138 +++---
 .../test/java/com/ecommerce/order/service/impl/OrderServiceFixture.java   |  50 --
 .../test/java/com/ecommerce/order/service/impl/OrderServiceImplTest.java  | 885 ----------------------------------
 .../java/com/ecommerce/order/transaction/OrderSagaFlowContractTest.java   |  35 +-
 35 files changed, 2723 insertions(+), 1522 deletions(-)
~~~
