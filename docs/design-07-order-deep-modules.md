# 候选方案 07 · 订单模块深层化详细设计

状态 **Phase 4 已在 fa4f41f 提交，Phase 4.1 为待人工 Review 的验收收敛工作区增量**。七个目标模块获批，保留单个订单服务、数据库和现有跨服务契约。阶段证据见 [Phase 0 报告](phase-0-order-deep-modules-report.md) · [Phase 1 报告](phase-1-order-deep-modules-report.md) · [Phase 2 报告](phase-2-order-deep-modules-report.md) · [Phase 3A 报告](phase-3a-order-deep-modules-report.md) · [Phase 3B 报告](phase-3b-order-deep-modules-report.md) · [Phase 3C 报告](phase-3c-order-deep-modules-report.md) · [Phase 4 报告](phase-4-order-deep-modules-report.md) · [候选 07 总结](order-deep-modules-final-report.md) · [独立 Code Review](order-deep-modules-final-code-review.md) · [Phase 4.1 收敛报告](phase-4.1-order-deep-modules-closure-report.md)。

## 1. 执行摘要

在单个 `ecommerce-order` 内保留现有服务间协议，以四个初始业务接口为设计起点，最终形成七个能力。 `OrderCheckout` 持有下单与结算恢复语义，`OrderLifecycle` 持有订单支付、取消和超时规则，`OrderQueries` 持有买家、平台、商家的视图和物流读取，`OrderInternalApi` 提供消费者特定的内部投影。独立的 `OrderAfterSales` 和 `OrderFulfillment` 封装原事务和占用协调，`OrderOutboxOperations` 使用方案 01 已落地的 common 实现。

关键风险集中在四处。支付消费者的事务外预读与事务内行锁是两个步骤。结算回滚时，优惠券通过独立事务写 Outbox，积分则通过同步 Feign 尝试释放。售后拒绝要提交 SENT 记账后再向调用方报错。商家列表的部分可见、订单级操作的整单授权、历史发货快照以及售后归属各有独立语义。迁移通过保留这些行为来缩小变更范围。

| 标记 | 表示 |
|---|---|
| **源码确认** | 可从本地固定版本的代码、配置或 SQL 复核 |
| **建议** | 目标接口、包结构、迁移顺序和实施验收 |
| **已验证** | 隔离环境的可执行证据见对应阶段报告 |
| **待运行** | 对应部署行为或样本仍需实测，已执行范围见各阶段报告 |
| **待人工** | 可能跨业务语义或候选方案边界，需单独确认 |

### 设计时基线与方案 01

- **源码确认** 本地 `master` HEAD 为 `c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f`，本地 `origin/master` 跟踪引用一致。工作开始无已跟踪改动；已有未跟踪 `.openidea/` 和架构审查 HTML。本地 HTML 的 Git blob 为 `f8526428b38ec75637330cb7f30ca573498c171a`。原报告对应 `33f5c6b`。两版本之间，订单模块仅由方案 01 修改 Publisher 及其测试、管理端参数测试；`OrderService` 仍是 **25 个声明、24 个方法名**，三参和四参 `listByUser` 分别计数；实现仍为 **1051 行**。纵向切分的依据是接口职责和变更局部性。 [候选 07 原文](architecture-review-2026-12-26.html) · [最终退役矩阵](phase-4-order-deep-modules-report.md#25-个旧声明的实施前退役清点)
- **源码确认** 方案 01 已完成 Phase 1。 `OutboxService` 领取返回 `Optional<OutboxLease>`，完成 CAS 返回 boolean；旧 `OrderOutboxPublisher` 仍轮询，仅 `SEND_OK` 置 SENT。公共服务已修复批量重试状态白名单与清空计数和错误。尚无统一 Relay、TopicRegistry 或适配器模块。订单仍用本地 `message_outbox`。候选 07 只移动生产调用及管理投影的代码归属，`OrderOutboxPublisher` 和公共 Outbox 实现保留原位。 [设计 01](design-01-outbox-relay.md) · [Phase 0 报告](phase-0-outbox-relay-report.md) · [Phase 1 报告](phase-1-outbox-relay-report.md) · [订单 Publisher](../ecommerce-order/src/main/java/com/ecommerce/order/outbox/OrderOutboxPublisher.java#L42)
- **历史测试** 原 Phase 0 全仓 953、订单 126；方案 01 Phase 1 同一 HEAD 运行全仓 1054、订单 143，含 common 隔离 MySQL 20 个，见报告和本地 Maven 日志。该 MySQL 组验证 Outbox 服务，不能当作订单锁、事务和业务数据的验收。单次 `clean verify` 的 Saga 测试类路径问题已有记录，后续沿用分开的 clean test 与打包。方案 07 的 Phase 0 隔离探针及 Phase 1 JUnit 已验证真实订单 MySQL、Spring 代理、并发、MVC 及本地 MQ 转换。网关验收覆盖本地路由/权限合同，部署网络另行验证。 [Phase 0 基线](phase-0-outbox-relay-report.md#4-测试和构建基线) · [Phase 1 基线](phase-1-outbox-relay-report.md#7-测试全仓构建与基线对照)

### AS-IS

```mermaid
flowchart LR
  Buyer[买家和后台] --> C[四个订单 Controller]
  Remote[支付、会员、物流、评价等内部调用方] --> C
  C --> O[OrderService 25 个声明]
  C --> Q[OrderMapper / OrderItemMapper / ProductSpuClient]
  C --> L[LogisticsClient]
  C --> A[AfterSaleService / ShippingClaimReaper]
  Jobs[Consumer / 定时任务] --> O
  Jobs --> Q
  Jobs --> F[OrderFulfillmentService / SeckillOrderCreationService]
  O --> DB[(订单 DB + Outbox)]
  O --> Feign[商品、优惠券、会员、购物车、物流]
  A --> DB
  F --> DB
```

### TO-BE

```mermaid
flowchart LR
  H[HTTP 适配层] --> C[OrderCheckout]
  H --> Q[OrderQueries]
  H --> I[OrderInternalApi]
  H --> L[OrderLifecycle]
  H --> A[OrderAfterSales]
  H --> F[OrderFulfillment]
  H --> O[OrderOutboxOperations]
  M[MQ 消费者] --> C
  M --> L
  M --> A
  M --> F
  J[过期任务] --> L
  K[占用清理任务] --> E[fulfillment.evidence.ClaimCleanup]
  C --> Q
  A --> E2[fulfillment.evidence.ShippingEvidence]
  F --> E2
  F --> R[aftersale.interop.RefundShippingInterlock]
  O --> B[common OutboxService]
```

## 2. 源码地图

本节与以下 AS-IS 表引用重构前的 `c4cdfbb`。Phase 1 的新入口、实现与文件见 [Phase 1 报告](phase-1-order-deep-modules-report.md)。

以下 `O/` 表示 `ecommerce-order/src/main/java/com/ecommerce/order/`，`T/` 表示订单模块同包测试根。使用精确文件名和所列源码行复核。订单模块有 55 个生产 Java 文件、16 个测试 Java 文件及一个 MockMaker 夹具。没有订单 Mapper XML 或独立本地 configuration 包。

| 路径与行 | 已确认职责 |
|---|---|
| `O/OrderApplication.java:9–15`、`ecommerce-order/src/main/resources/application.yml:3–7,32–54`、`ecommerce-order/pom.xml:7–24` | 启用 Mapper 扫描、Feign、调度；独立 MySQL 数据源，逻辑删除 `deleted=0`；启用 Outbox，5000ms、50 条；积分默认开启、100 积分/元。订单等待时长和扫描频率默认值来自 Java 注入表达式。inventory/payment 仅 test scope。 |
| `O/controller/{OrderController,AdminOrderController,BuyerLogisticsController,AfterSaleController}.java` | 四个 Controller、39 个映射。直接查库只在 OrderController，直接 Feign 在 OrderController 和 BuyerLogisticsController。 |
| `O/service/OrderService.java:18–44`、`O/service/impl/OrderServiceImpl.java:83–1051` | 业务编排、视图、状态、运维；构造器有 9 个协作者，实际是 2 个 Mapper、5 个 Feign、2 个 Outbox 相关依赖。 |
| `O/service/{AfterSaleService,OrderFulfillmentService,SeckillOrderCreationService}.java` | 售后含手工退款及占用入口；履约转换订单状态、生产库存消耗；秒杀消费已定价订单消息。 |
| `O/service/OrderExpiryJob.java:14–22`、`O/service/ShippingClaimReaper.java:27–97` | 订单过期按行处理。占用清理不是纯读取，能确认、删除占用或调用仓储撤销待出库单。 |
| `O/mapper/{OrderMapper,OrderItemMapper,AfterSaleMapper,ShippingClaimMapper}.java` | 前者注解与 wrapper 控制状态、库存标记、退款累计和过期查询；两份 BaseMapper 持久化明细、售后；末者注解 SQL 管理物流占用及到期。实体继承/注解与共同逻辑删除生效范围须在集成测试核对。 |
| `O/entity/{Order,OrderItem,AfterSale}.java` | 订单有结算幂等、退款、积分和库存标志；明细有商家快照三态（已记录具体商家、已记录平台 null、历史未记录）；售后有单订单唯一记录、状态与退款 attempt，`failureReason` 使用显式可清空更新策略。 |
| `O/dto/request/{CreateOrderRequest,CartCleanupRequest,OutboxRetryRequest,UpdateOrderStatusRequest}.java` | 现有传输与校验边界。客户端传入的名称、价格、SPU 不作为可信结算数据。 |
| `O/dto/response/{OrderVO,OrderSummaryVO,OutboxMessageVO,ReconOrderVO}.java` | 买家/商家/管理页视图、摘要与运维投影；本地 ReconOrderVO 不是当前两个对账端点返回类型，控制器使用 common DTO，清理该类另行核查。 |
| `O/client/{ProductSpuClient,CartClient,CartClientFallback,CouponClient,MemberClient,LogisticsClient,WarehouseShipmentClient,InventoryClient,InventoryClientFallback,StockOperateRequest}.java` | 商品批次与商家 SPU、带行标识的购物车清理、优惠券校验与使用、会员预留与释放、物流摘要/按订单查运单/轨迹、仓储取消。库存扣减/释放 Feign 与 fallback、请求类当前没有订单生产业务调用，保留待 02/03 评审。优惠券释放主要走 Outbox。 |
| `O/client/dto/{CouponUseRequest,CouponVerifyRequest,MemberPointsReserveRequest,MemberPointsReserveResponse,MemberPointsReservationReleaseRequest,FulfillmentSummaryVO,ShippingOrderLookupVO,TrackingVO}.java` | 现有下游契约，DTO 仅在必要处透过查询结果保持字段兼容，`FulfillmentSummaryVO` 与物流服务契约同形。 |
| `O/consumer/{OrderPaidConsumer,StockReservedConsumer,ShippingDispatchedConsumer,OrderDeliveredConsumer,AfterSaleRefundedConsumer,SeckillOrderConsumer}.java` | 分别处理支付/缺货、库存确认、物流发出、签收、退款结局和秒杀请求。按现有 topic 与 group 订阅，异常传播到现有 MQ 容器。 |
| `O/transaction/OrderTransactionCoordinator.java`、`O/outbox/{CouponReleaseOutboxService,OrderOutboxPublisher}.java` | Saga 上下文和结果辅助规则；结算回滚优惠券补偿是跨 Bean REQUIRES_NEW；既有 Producer 调度入口负责领取和 SEND_OK。 |
| 持久化脚本 | `docs/sql/migrations/2026-11-28-checkout-operations.sql:1–16,55–58` 建立结算唯一和历史归属快照；`2026-11-28-buyer-after-sale.sql:3–19,30–54` 售后唯一键与发货占用；`2026-11-28-fulfillment-refund-integrity.sql` 补偿和履约字段演进；`2026-05-28-transactional-outbox.sql` 现有 Outbox DDL。 |

## 3. 原 OrderService 完整方法迁移矩阵

源码索引 [接口 S](https://github.com/ZeYuYang1024/ecommerce-platform/blob/c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f/ecommerce-order/src/main/java/com/ecommerce/order/service/OrderService.java#L18) · [实现 I](https://github.com/ZeYuYang1024/ecommerce-platform/blob/c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f/ecommerce-order/src/main/java/com/ecommerce/order/service/impl/OrderServiceImpl.java) · [HTTP O](../ecommerce-order/src/main/java/com/ecommerce/order/controller/OrderController.java) · [HTTP A](../ecommerce-order/src/main/java/com/ecommerce/order/controller/AdminOrderController.java) · [物流 B](../ecommerce-order/src/main/java/com/ecommerce/order/controller/BuyerLogisticsController.java) · [售后 AS](../ecommerce-order/src/main/java/com/ecommerce/order/controller/AfterSaleController.java) · [支付 P](../ecommerce-order/src/main/java/com/ecommerce/order/consumer/OrderPaidConsumer.java) · [过期 E](https://github.com/ZeYuYang1024/ecommerce-platform/blob/c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f/ecommerce-order/src/main/java/com/ecommerce/order/service/OrderExpiryJob.java)。

事务列的 `R` 表示方法标注 `@Transactional`，默认 REQUIRED，Phase 0 和 Phase 1 已在独立 MySQL 中复核关键代理路径；`—` 表示该入口没有自建事务，不能用于推定调用者没有外层事务。D=本地数据库，F=Feign，OBox=Outbox；未列出的远程/写入/发消息均无。测试缩写 `I-T` 对应 `T/service/impl/OrderServiceImplTest.java`，`M-T` 对应同目录 `OrderServiceImplMerchantTest.java`，`C-T` 对应 `T/controller/OrderControllerTest.java`。公开接口 Java 签名以下省略形参名。

| S / I | 签名与实际调用方 | 行为 · I/O · 事务 | 幂等或权限 | 现有测试 · 建议去向 · 迁移风险 |
|---|---|---|---|---|
| 19 / 127–243 | `OrderVO createOrder(Long, CreateOrderRequest)` · O44 | D 订单、明细、预留号，F 商品/券/会员，OBox 创建与回滚补偿，R | 买家+请求号、指纹/券重放与唯一冲突重读 | I-T123–428、积分测试70–167、C-T128。Checkout.place。冻结远程顺序、重放/首次视图差异、同步与回调异常 |
| 20 / 367–377 | `OrderVO getOrder(Long, Long)` · O152、I294/363 | D 按 ID 后读取明细，F 批量物流摘要，— | 不存在 40010001，错买家 40010007 | I-T460–495、C-T253。Queries.buyerDetail。不可把禁止与找不到合并 |
| 21 / 355–364 | `OrderVO getOrderByOrderNo(Long, String)` · O135、B29、I301 | D 按号+买家，再走详情，F 物流摘要，— | 错买家通常为查无订单 | BuyerLogisticsControllerTest:27–55 覆盖外层。Queries.buyerDetailByNumber。保留两次读取与下游调用顺序 |
| 22 / 289–297 | `OrderVO getOrderByCheckoutRequest(Long, String)` · O141 | D 按买家+请求号，再走详情，F 摘要，— | 查无 40010001，恢复已存券，读取不变更记录 | C-T116–125 验证入口。Checkout.recover，复用买家详情。勿以 create 重放替代 |
| 23 / 300–324 | `Result<Void> cleanPurchasedCartItems(Long, String, List<CheckoutCartLine>)` · O147 | D/F 先加载买家详情，F Cart.removePurchased；— | 买家校验，取消/退款不扣，按 SKU 上限只取首条，保留行 ID/快照；购物车持久幂等由下游 | I-T434–455。Checkout.cleanPurchasedCart。保留 5xx/Retryable 降级与 Result 透传 |
| 24 / 380–382 | `Page<OrderVO> listByUser(Long, int, int)` · 无生产入口，测试 I-T506 等 | 转发四参、status=null，— | 同四参 | I-T499–511。以四参替代测试后删除该重载 |
| 25 / 385–398 | `Page<OrderVO> listByUser(Long, int, int, Integer)` · O52、I381 | D 买家+可选状态、createdAt DESC，批量明细；F 物流，— | 按买家隔离 | C-T101–113、I-T499–511。Queries.buyerOrders。保留分页/排序与摘要降级 |
| 26 / 401–414 | `List<OrderSummaryVO> listSummariesByUser(Long, int)` · O58 | D 最近订单及明细预览，默认5/上限20，— | 买家隔离；无明细可空 | C-T75–98、I-T514–548。Queries.buyerSummaries。保留首条明细选择和总件数 |
| 27 / 417–432 | `void cancelOrder(Long, Long)` · O157 | D CAS 待支付→取消，OBox 取消和条件释放，R | 查订单、买家所有权；重复/竞态报 40010002 | I-T554–607。Lifecycle.cancelByBuyer。只有 CAS 胜者产生事件 |
| 28 / 435–437 | `LocalDateTime paymentExpiresAt(Order)` · O172、I456/729 | 内存计算 createdAt + window 或 null，— | 无 I/O，当前接口泄露实体 | 付款与视图间接覆盖，缺时点专测。内部 OrderPaymentWindow，调用传 createdAt。全路径同一截止口径 |
| 29 / 440–442 | `List<Long> expiredPendingOrders(int)` · E16 | D 逾期批次按 createdAt,id ASC，— | 扫描无锁，无用户权限输入 | 无专门调度/真实 SQL 测试。Lifecycle.Expiry.findDue。保持每轮200、30秒默认 |
| 30 / 445–453 | `void expirePendingOrder(Long)` · E18 | D 重读到期并 CAS，OBox 取消，R | 空、非待支付、未到期、CAS 输均无操作 | 无专门代理+数据库覆盖。Lifecycle.Expiry.expire。循环外扫，每个 ID 单独事务 |
| 31 / 477–489 | `Page<OrderVO> listAll(int, int, Integer)` · A37 | D 全量状态过滤分页、明细，F 摘要，— | 管理入口依赖网关策略 | I-T650–658。Queries.platformOrders。权限不靠查询视图补救 |
| 32 / 492–525 | `Page<OrderVO> listByMerchant(Long, int, int, Integer)` · A82 | F 商家 SPU；D 候选、分页和明细；F 摘要，— | 允许部分可见并按原规则脱敏 | M-T48–179。Queries.merchantOrders。候选与切片规则不同；保留降级与遗留数据行为 |
| 33 / 528–543 | `List<String> listOrderNosByMerchant(Long)` · O101 | F SPU + D 订单与明细，— | 非空明细全部归属，订单号去重 | M-T184、C-T61。InternalApi.merchantOrderNumbers。不可复用部分可见列表 |
| 35 / 546–556 | `boolean merchantOwnsEntireOrder(Long, String)` · O106 | D 按号和行，F SPU，— | 缺订单、缺归属 false，其余异常原样 | 已有通用商家保护测试，端点真/假组需补。InternalApi.merchantOwnsEntireOrder |
| 36 / 559–564 | `List<Order> listForRecon(LocalDateTime, LocalDateTime)` · A109 | D 两个界限都有值才 BETWEEN，ASC，— | 网关管理授权；返回实体由 A 投影 | I-T661。InternalApi.reconciliationByCreatedAt 直接返回现行 common 投影。保留单端为空时无范围 |
| 37 / 567–583 | `void updateStatus(Long, Integer, String, Long)` · A90 | D 读取 + CAS；merchant 路径 F SPU；OBox 取消，R | merchant 整单、相同状态无操作，否则仅待支付→取消 | I-T712–771 和 A 校验测试。Lifecycle.updateFromAdmin。网关和服务双口径仍需保留 |
| 38 / 618–634 | `void applyInventoryCompensation(OrderPaidMessage)` · P40 | D 行锁/CAS/补偿旗标，OBox 取消及已支付退款，R | 仅库存取消消息作用于待支付/已支付，重复无操作 | I-T611–632、OrderPaidConsumerTest:87、Saga:146。Lifecycle.Events.onPaymentStatus 内部。保留状态路由和迟到结算 |
| 39 / 653–663 | `void retryCompensationRefund(Long)` · AS84 | D 按 ID 加锁，OBox 带 replay=true，R | 平台角色，取消+旗标；每次允许补发 | 无独立 HTTP+事务用例。Lifecycle.retryCompensationRefund。与买家售后重试区分 |
| 40 / 586–615 | `boolean confirmPayment(Order, OrderPaidMessage)` · P44 | D 由消息订单号加锁、条件更新、读明细，OBox 推荐或取消/退款，R | 已取消补退款，超时取消，CAS 和旗标防重 | P 测试33–85、I-T635、Saga:73。Lifecycle.Events 内部。保留事务外快照和事务内锁定读取各自用途 |
| 41 / 666–671 | `Page<OutboxMessageVO> listOutbox(OutboxQuery, int, int)` · A46 | D common 查询+投影，— | 管理网关，固定 aggregateType=order | I-T775、A 测试35。OutboxOperations.messages。保留元数据、排序、字段 |
| 42 / 674–676 | `OutboxSummary getOutboxSummary(OutboxQuery)` · A53 | D common 汇总，— | 同上，底层忽略 status 做状态分布 | I-T833、A 测试81。OutboxOperations.summary |
| 43 / 679–681 | `int retryOutboxMessage(Long)` · A61 | D common 单行 reset，返回 0/1，— | 当前只按 ID 和 PENDING/FAILED，不带 aggregateType | I-T799/809、A 测试54。OutboxOperations.retryOne。保留现行范围，修正另评审 |
| 44 / 684–686 | `int retryOutboxBatch(OutboxQuery, int)` · A72 | D common 按限定过滤一条 UPDATE，— | 固定 order、合法状态、限 1–100、活动租约禁止 | I-T819、A 测试66、AdminOrderControllerValidationTest:195–275。OutboxOperations.retryBatch。以方案 01 为新基线 |

生产中直接依赖旧 Java 接口的六个类就是 O/A/B/AS/P/E，其他仓库模块通过 HTTP/MQ 或测试夹具接入。库存确认消费者另行直接写 Mapper，见生命周期迁移。 `OrderService` 公开方法数与原报告一致，差异在于三参重载无生产调用，且原报告把实现类的部分依赖归类为远程；按九个构造器参数复核，远程 Client 实际为五个。

## 4. HTTP 迁移矩阵

**源码确认** 标识 U=`X-User-Id`，T=`X-User-Type`，M=`X-Merchant-Id`。除另列情况外，返回 `Result<T>`，HTTP 200、`code=200`、`message=success`，null 数据按现有序列化省略。业务异常由 common advice 写到 HTTP 200 的业务信封，直接 `Result.fail(400/404,...)` 同样是 HTTP 200。Bean 校验、JSON 不可读、IllegalArgumentException 转实际 HTTP 400；Spring `ErrorResponse` 透传状态，普通系统异常 HTTP 500，消息通用。Long（含雪花 ID）按现有 Jackson 配置序列化为字符串，默认时间是 `yyyy-MM-dd HH:mm:ss`，对账请求参数由 `LocalDateTime.parse` 解析 ISO 字符串。 [全局异常处理](../ecommerce-common/src/main/java/com/ecommerce/common/exception/GlobalExceptionHandler.java#L21) · [Result](../ecommerce-common/src/main/java/com/ecommerce/common/result/Result.java#L5) · [Jackson](../ecommerce-common/src/main/java/com/ecommerce/common/config/JacksonConfig.java#L25)

**源码确认** 网关订单路由只包含公开订单和两组管理前缀，无法通过它路由下表内部订单地址。网关验证令牌后删除并重注入 U/T/M，无法认证 HTTP 401，管理员角色、路径或 orders 权限不足 HTTP 403。平台角色可进入两组路径但仍受订单控制器参数及角色守卫；merchant 订单域只允许 `/admin/merchant/orders/**`；ops 在该域只允许管理订单列表非写操作以及 recon 前缀。内部调用直接走服务发现；本轮不对部署层内部网段与认证做运行结论。 [路由](../ecommerce-gateway/src/main/resources/application.yml#L43) · [AuthFilter](../ecommerce-gateway/src/main/java/com/ecommerce/gateway/filter/AuthFilter.java#L45)

表中所有路径加 `/api/v1`。 `p=1,s=10` 分别为 page/size，`status?` 为可选。下表按 HTTP 方法和路径分别列出 39 项，业务码使用 `E01`→40010001 的形式，其他编号同样补齐到 400100xx，明确标 `code=400/404/503` 的为普通业务码而非 E 编号。

### OrderController 15 项与 BuyerLogisticsController 1 项

| 路径 | 入参和权限 | 成功数据、特殊错误和保持项 | 现有入口 → 目标 |
|---|---|---|---|
| POST `/orders` | U，@Valid CreateOrderRequest | OrderVO；E04/E07/E16/E17/E20 或远程业务码。首次 items=[]，重放含持久明细。 | O41 create → Checkout.place |
| GET `/orders` | U，p=1,s=10,status? | Page<OrderVO>，按买家、状态和 createdAt DESC，摘要降级。 | O47 listByUser → Queries.buyerOrders |
| GET `/orders/summaries` | U，limit=5 | List<OrderSummaryVO>，≤0取5、上限20，无物流读取。 | O55 listSummariesByUser → Queries.buyerSummaries |
| GET `/internal/orders/no/{orderNo}` | 内部，userId 查询参数 | OrderInternalVO 支付快照，含截止时间，无明细及商家投影；错用户/不存在 code404。 | O61 internalGetByOrderNo → InternalApi.paymentSnapshot |
| GET `/internal/orders/{id}/shipping-snapshot` | 内部，数字 id | OrderInternalVO 加行 ID、SKU、merchantId、数量及整单单一归属；缺单 code404。 | O71 internalGetShippingSnapshot → InternalApi.shippingSnapshot |
| GET `/internal/orders/no/{orderNo}/member` | 内部，订单号 | OrderMemberVO，金额、积分、用户及状态；无截止时间和明细；缺单 code404。 | O80 internalGetByOrderNoForMember → InternalApi.memberSnapshot |
| GET `/internal/orders/merchant/order-nos` | 内部，merchantId | List<String>，所有行归属同一相应商家，去重。 | O99 internalListOrderNosByMerchant → InternalApi.merchantOrderNumbers |
| GET `/internal/orders/merchant/owns-entire-order` | 内部，merchantId、orderNo | Boolean，缺单、混单等 false；保持整单校验。 | O104 merchantOwnsEntireOrder → InternalApi.merchantOwnsEntireOrder |
| POST `/internal/orders/reconciliation` | 内部，JSON List<String> 1–100 | List<common.ReconOrderVO>，IN 查询，不按请求排列、缺号不补空行；长度错误 HTTP200/code400。 | O109 reconciliationOrders → InternalApi.reconciliationByOrderNumbers |
| GET `/internal/orders/{id}/review-eligible` | 内部，userId、spuId | Boolean，仅本人、已完成且订单含该 SPU，缺单或不合格 false。 | O123 reviewEligible → InternalApi.reviewEligible |
| GET `/orders/no/{orderNo}` | U | OrderVO，错用户或缺单 E01。 | O133 detailByOrderNo → Queries.buyerDetailByNumber |
| GET `/orders/checkout/{requestId}` | U | OrderVO，读已存券，缺单 E01。 | O138 detailByCheckoutRequest → Checkout.recover |
| POST `/orders/no/{orderNo}/cart-cleanup` | U，@Valid 非空 lines | Void，可能透传 Cart Result；不可用 code503；取消/退款/无合格行成功。 | O144 cleanPurchasedCartItems → Checkout.cleanPurchasedCart |
| GET `/orders/{id}` | U | OrderVO，缺单 E01、错用户 E07。 | O150 detail → Queries.buyerDetail |
| PUT `/orders/{id}/cancel` | U | Void，E01/E07/E02。 | O155 cancel → Lifecycle.cancelByBuyer |
| GET `/orders/no/{orderNo}/logistics` | U | TrackingVO Result 原样透传；先订单校验，物流查单非成功/无数据 code404「物流信息不存在」，传输异常未捕获。 | B26 getTracking → Queries.buyerTracking |

`CreateOrderRequest:14–41` 约束收货字段非空、结算号可选且为 1–64 位小写字母数字或下划线、连字符；items 非空、项非空、SKU 与数量正数。可兼容传 SPU/名称/图片/价格，可信值仍来自商品快照。 `CartCleanupRequest` 与 common `CheckoutCartLine:8–12` 约束数量、SKU、lineId 和 addedCount，继续按现有 Bean Validation 执行。买家一般接口在订单 Controller 只取 U，网关验证身份；售后买家端额外要求 T=user。 [下单请求](../ecommerce-order/src/main/java/com/ecommerce/order/dto/request/CreateOrderRequest.java) · [物流入口](../ecommerce-order/src/main/java/com/ecommerce/order/controller/BuyerLogisticsController.java#L26)

### AdminOrderController 8 项

| 路径 | 入参与权限 | 成功数据、特殊错误和保持项 | 入口 → 目标 |
|---|---|---|---|
| GET `/admin/orders` | 管理，p=1,s=10,status? | Page<OrderVO>，createdAt DESC，含物流摘要降级。 | A33 listAll → Queries.platformOrders |
| GET `/admin/orders/outbox` | 平台管理，status?/topic?/aggregateId?、p=1/s=10 | Page<OutboxMessageVO>，限定 aggregateType=order，createdAt/id DESC，分页最小1。 | A40 listOutbox → OutboxOperations.messages |
| GET `/admin/orders/outbox/summary` | 平台管理，同上查询条件，无分页 | OutboxSummary；状态参数底层不限制汇总分布，保留其他筛选。 | A49 getOutboxSummary → OutboxOperations.summary |
| POST `/admin/orders/outbox/retry` | 平台管理，body.messageId 必填 | Integer 0/1；参数错误实际 HTTP400。单条允许 PENDING/FAILED，无 aggregateType 条件。 | A56 retryOutbox → OutboxOperations.retryOne |
| POST `/admin/orders/outbox/retry-batch` | 平台管理，limit 1–100；status 或非空 topic / aggregateId | Integer 影响行数；SENT 等不合规、缺筛选、limit 越界实际 HTTP400；默认 PENDING/FAILED，显式 SENDING 仅过期。 | A64 retryOutboxBatch → OutboxOperations.retryBatch |
| GET `/admin/merchant/orders` | 商家前缀，M 必填，p=1,s=10,status? | Page<OrderVO>；可含混单，仅返回本商家行并按现有规则裁剪其余字段。 | A77 listByMerchant → Queries.merchantOrders |
| PUT `/admin/orders/{id}/status` | 管理，T 默认 super_admin、M 可选；@Valid status=0/1/4 | Void；非法传输状态 HTTP400，业务 E01/E02/E07；实际允许同值或待支付→取消。直接调用 T=merchant 时必须 M 且整单归属；网关商家不开放此地址。 | A85 updateStatus → Lifecycle.updateFromAdmin |
| GET `/admin/orders/recon` | 管理，start/end 必须提供键，允许空值；按 ISO 解析 | List<common.ReconOrderVO>；解析失败 HTTP200/code400「日期格式错误」，两端都有值才按 createdAt BETWEEN 且 ASC，投影 updatedAt。 | A99 getOrdersForRecon → InternalApi.reconciliationByCreatedAt |

### AfterSaleController 15 项

| 路径 | 入参与权限 | 成功数据、特殊错误和保持项 | 入口 → 目标 |
|---|---|---|---|
| GET `/orders/no/{orderNo}/after-sale` | U + T=user | BuyerStatus{canApply,application,refundableAmount}；E01/E07。 | AS31 get → AfterSales.buyerStatus |
| POST `/orders/no/{orderNo}/after-sale` | U + T=user，reason 非空≤256 | AfterSale，已有返回原单；E01/E07/E10/E14。 | AS39 apply → AfterSales.apply |
| GET `/admin/orders/after-sales` | 管理，枚举 status?、p=1,s=10 | Page<AfterSale>，size 1–100，按 ID DESC。 | AS47 platformList → AfterSales.platformCases |
| GET `/admin/merchant/orders/after-sales` | M，其他同上 | Page<AfterSale>，仅持久化 merchantId 等于当前商家。 | AS54 merchantList → AfterSales.merchantCases |
| PUT `/admin/orders/after-sales/{id}/review` | 管理，approved 必填、note≤256 | AfterSale，E09/E11/E12。 | AS63 platformReview → AfterSales.platformReview |
| PUT `/admin/merchant/orders/after-sales/{id}/review` | M，body 同上 | AfterSale，外租户视为不存在 E09。 | AS68 merchantReview → AfterSales.merchantReview |
| POST `/admin/orders/after-sales/{id}/retry` | T=super_admin 或 platform_admin | AfterSale，E07/E09/E10/E15 或订单缺失 E01。 | AS75 retryRefund → AfterSales.retryRefund |
| POST `/admin/orders/{id}/compensation-refund/retry` | 同上平台角色 | Void，E01/E07/E19。 | AS81 retryCompensationRefund → Lifecycle.retryCompensationRefund |
| POST `/admin/orders/{id}/shipping-claims/release-expired` | 同上平台角色 | Integer；E07/E25，证据不可用时异常传播。含已确认托管占用的核实与释放。 | AS88 releaseExpiredClaims → Fulfillment.Claims.releaseExpired |
| POST `/internal/orders/{orderNo}/manual-refunds` | 内部，ManualRefundCommand | Void，E01/E23/E24；E23 的拒绝记录仍提交。 | AS94 manualRefund → AfterSales.Manual.request |
| GET `/internal/orders/{orderNo}/manual-refunds/{requestId}` | 内部 | String `REJECTED/PENDING/UNKNOWN`；其独立查询不代表最终退款已完成。 | AS100 manualRefundState → AfterSales.Manual.state |
| PUT `/internal/orders/{id}/shipping-claim` | 内部，shippingNo，shippingId?，managed=false | Void；E05/E06/E13/E18；订单行锁+租约，缺订单也 E05。 | AS105 claimShipping → Fulfillment.Claims.claim |
| PUT `/internal/orders/{id}/shipping-claim/confirm` | 内部，shippingNo | Void；按 id/no 确认，无影响数也成功。 | AS113 confirmShipping → Fulfillment.Claims.confirm |
| DELETE `/internal/orders/{id}/shipping-claim/cancelled` | 内部，shippingNo | Void；仅删除托管占用，无影响数也成功。 | AS119 releaseCancelledShipping → Fulfillment.Claims.releaseCancelled |
| DELETE `/internal/orders/{id}/shipping-claim` | 内部，shippingNo | Void；仅释放未确认占用，无影响数也成功。 | AS125 releaseShipping → Fulfillment.Claims.releaseUnconfirmed |

### 实际调用方和网关回归入口

| 调用方 | 实际源码 |
|---|---|
| 支付 | `ecommerce-payment/.../client/OrderClient.java:19–46`；`PaymentServiceImpl:74,157,327,338,418` 支付快照、人工退款、整单授权；`ReconciliationServiceImpl:67,97,302` 日期窗口、批查、商家范围；`SettlementServiceImpl:223` 商家范围。OrderClient.updateStatus 只有声明/fallback，实际支付状态通过 MQ。 |
| 会员 | `ecommerce-member/.../client/OrderClient.java:15`；`consumer/OrderPaidConsumer:28`、`consumer/OrphanPointsReservationJob:34`、`RefundCompensationServiceImpl:63` 查询 member 投影。 |
| 物流、商品评价 | `ecommerce-logistics/.../client/OrderClient.java:15–29`，`ShippingServiceImpl:137,198–237,647` 与 `ManagedOutboundService:85` 取快照、占用、确认及释放；`ecommerce-product/.../client/ReviewOrderClient.java:11–12`、`ReviewController:62` 评价资格。物流反向接收订单的摘要与轨迹请求，见其 `InternalLogisticsController:25–37`。 |
| 知识、监控 | `ecommerce-knowledge/.../client/OrderClient.java:15–29` 与 `tool/OrderQueryTool.java:30,47,64` 直连买家编号/列表/摘要，依赖 U 语义；`ecommerce-monitor/.../client/OrderReliabilityClient.java:17–33` 与 `ReliabilityServiceImpl:91,102,116,135` 直连 Outbox 管理入口。 |
| Web | `ecommerce-web/pages/checkout.vue:888,908,996`，`pages/user/orders/index.vue:166`、`pages/user/orders/[id].vue:104,137`（页面 id 变量实际传 orderNo），`components/OrderAfterSale.vue:68`、`components/OrderTracking.vue:43`、`composables/useApi.ts:25–57,122,145`。支付/秒杀页也轮询订单号。 |
| 小程序 | `ecommerce-miniprogram/pages/checkout/index.vue:650,752,849`，`pages/order/list.vue:113`，`pages/order-detail/index.vue:213,230,278,314,352`，`pages/logistics/detail.vue:65`，`utils/api.js:9–44` 区分 HTTP、业务码及不确定失败。 |
| 管理端 | `ecommerce-admin/src/views/order/list.vue:9,183,198,213` 平台列表、售后与补偿、释放占用；`src/views/merchant/orders.vue:9,97`、`src/views/merchant/dashboard.vue:47` 商家列表；`src/components/AfterSalesDialog.vue:62–64,83,126,147`。本次全仓检索未发现数字 GET /orders/{id} 或管理状态 PUT 的生产前端调用，兼容保留。 |

### 容易被合并而改变的查询规则

| 用途 | 实际归属计算与失败语义 |
|---|---|
| 商家列表及整单财务/写入授权 | 用 `getSpuIdsByMerchant` 的历史 SPU 作为辅助。商品异常吞掉，历史集合空。列表候选 SQL 先选存储 merchantId 或 `scope_recorded=false` 的 SPU，视图再逐行按已记录快照优先计算可见明细（两处条件并非完全一致），混单 `merchantManaged=false`、总额/积分/收件信息置空，originalAmount 用可见行和，原有优惠券字段等保留。财务与状态写入要求非空明细且全部归属；不同于列表的部分可见。 |
| 发货快照 | 对未记录的行按 SKU 批查；已记录的 null 是平台归属。非 200 或缺响应数据映射空，抛出的 Feign 异常传播；重复 SKU 取首，整单唯一非混合归属才形成商家字段。 |
| 售后申请归属 | 全部行已记录才直接算快照。只要包含历史行，当前会对全单 SKU 回查，非成功返回 E14，缺行/混合/平台进平台队列，传输异常未在本地捕获。立案后审核按持久化 merchantId。 |
| 物流降级 | 订单列表及详情把批量摘要异常、非 200 或无数据降为无摘要，重复摘要取首。专用轨迹必须先完成买家订单查询（当前也尝试一次摘要），再查非取消的最新运单，再查该运单轨迹。轨迹传输异常不被摘要降级规则吞掉。 |

[OrderServiceImpl 查询](https://github.com/ZeYuYang1024/ecommerce-platform/blob/c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f/ecommerce-order/src/main/java/com/ecommerce/order/service/impl/OrderServiceImpl.java#L492) · [发货快照](../ecommerce-order/src/main/java/com/ecommerce/order/controller/OrderController.java#L161) · [售后归属](../ecommerce-order/src/main/java/com/ecommerce/order/service/AfterSaleService.java#L410)

## 5. 调用链和事务

### 下单、付款和库存补偿

```mermaid
sequenceDiagram
  participant C as 买家 HTTP
  participant O as 订单普通下单
  participant DB as 订单及本地 Outbox
  participant F as 商品/券/会员
  participant B as MQ
  participant X as 付费与库存服务
  C->>O: createOrder
  Note over O,DB: Spring REQUIRED，调用入口经 Bean 代理
  O->>DB: 已有请求按 userId+requestId 检查指纹
  O->>F: 商品快照、券校验
  O->>DB: 插入订单、明细、order-created Outbox
  O->>F: 会员预留，注册回滚回调后调用券 use
  O->>DB: 保存积分预留号；事务提交后 Outbox 可读取
  O-->>C: 初次为空明细视图；同指纹重放返回已存明细
  DB->>B: 现有 Publisher 领取后重试投递
  B->>X: order-created，库存按订单事件去重
  X->>B: 库存确认 order-stock-reserved 或失败 order-paid(status=4)
  X->>O: 支付前 HTTP 读本人订单与截止快照
  X->>B: 支付库提交支付记录与 order-paid(status=1)
  B->>O: Consumer 先预读，再调用事务方法加锁
  O->>DB: 条件迁移；推荐、取消或退款 Outbox 同事务
```

1. **普通下单**：O41→I127–243：校验请求、按买家和结算号读重放，比较券与指纹；首次使用商品实际价格及商家小计，校验券和积分规则，写订单与每行快照、生产 `order-created`，之后同步预留积分、存入预留号，再注册 rollback synchronization 后调用 coupon use。唯一键冲突在同事务按 requestId `FOR UPDATE` 重查并核对指纹；没有 requestId 则传播原异常。首次空明细、重复用持久化明细及券，查询恢复用完整查询语义。捕获 RuntimeException 时尽力同步释放已取得预留号；这里只覆盖方法体抛错，提交失败/请求超时后远端成功等窗需运行验证。回调在 `STATUS_ROLLED_BACK` 调另外 Bean 的 REQUIRES_NEW 写 `coupon-release`，回调失败记日志。 [Checkout 写和回调](../ecommerce-order/src/main/java/com/ecommerce/order/checkout/OrderCheckoutImpl.java#L100) · [独立事务](../ecommerce-order/src/main/java/com/ecommerce/order/outbox/CouponReleaseOutboxService.java#L18)
2. **秒杀下单**：秒杀服务的 `seckill-order` → `SeckillOrderConsumer` → `SeckillOrderCreationService.create:29–78`。验证消息、按 orderNo 查重并核对 userId/fingerprint；用消息中的活动 ID/成交价及行快照，固定一件，写订单、明细、同型 `order-created`。应用现有 Saga 上下文。没有普通商品计价、券或积分调用；本地并发 INSERT 唯一冲突未像普通下单那样捕获重查，运行中由现有 MQ 重试策略承担。页面通过订单号或结算号恢复。`seckill-stock-release` 仍来自订单取消链。 [秒杀入口](../ecommerce-order/src/main/java/com/ecommerce/order/consumer/SeckillOrderConsumer.java) · [创建事务](https://github.com/ZeYuYang1024/ecommerce-platform/blob/c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f/ecommerce-order/src/main/java/com/ecommerce/order/service/SeckillOrderCreationService.java#L29)
3. **支付与库存确认**：payment `PaymentController:20–29` → `PaymentServiceImpl:66–118` 读取订单本人快照、核对状态/时限/金额，并在 payment 本地事务写成功记录与事件，库唯一键防一单多付。订单 P31–46 事务外预读并判消息状态，I586–614 按消息号加锁、支付时间缺省取当前时间。同一截止点及之后视为超时。成功 CAS 后以已有订单快照产生可选推荐，缺 SPU 不产生。Inventory 正常锁库时 `order-stock-reserved` 使待支付或已支付记录写 inventory_reserved=true，Mapper 不校验影响行数。支付 MQ 的 legacy REFUNDED 等状态被忽略。 [支付实现](../ecommerce-payment/src/main/java/com/ecommerce/payment/service/impl/PaymentServiceImpl.java#L66) · [订单支付消费者](../ecommerce-order/src/main/java/com/ecommerce/order/consumer/OrderPaidConsumer.java#L31) · [库存确认 SQL](../ecommerce-order/src/main/java/com/ecommerce/order/mapper/OrderMapper.java#L15)
4. **买家取消**：O155→I417–432，先存在和本人判断，再以旧 PENDING 状态 CAS；输掉竞态或已经非待支付返回原业务码。**超时关闭**：E14–22 每轮最多 200，30s 默认；I440 根据 createdAt、id 最旧优先选一批，I445 每条独立 REQUIRED 重读、到期判断、CAS，失败继续下一项。两者同事务进入 I460–473，生产 `order-cancelled`，有秒杀/券才投递各释放。积分取消的释放在下游消费/巡检，不将它提前搬到订单写事务。 [过期任务](https://github.com/ZeYuYang1024/ecommerce-platform/blob/c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f/ecommerce-order/src/main/java/com/ecommerce/order/service/OrderExpiryJob.java#L14) · [取消和过期](https://github.com/ZeYuYang1024/ecommerce-platform/blob/c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f/ecommerce-order/src/main/java/com/ecommerce/order/service/impl/OrderServiceImpl.java#L416)
5. **缺货补偿与迟到支付**：库存 `InventoryMessageServiceImpl:46–146` 以独立事务执行每次路径，按订单锁、事件键、条件库存更新去重；库存事务失败后另启事务登记失败，并用 `order-paid(status=4)` 通知。订单 I618–634 在待支付/已支付上 CAS 取消，已支付时追加退款请求，待支付迟到成功由 I590–600 受理。取消消息先到库存仍可阻止后到的锁库。已取消/超时收款通过标志位与锁控制 `order-refund-required`，平台重试产生新的 replay 消息。支付服务锁支付记录并按历史已成功金额计算剩余，重放复用已退款结局。退款成功后订单按现有状态推进，取消分支无第二次库存释放。 [库存执行](../ecommerce-inventory/src/main/java/com/ecommerce/inventory/service/impl/InventoryMessageServiceImpl.java#L46) · [支付退款](../ecommerce-payment/src/main/java/com/ecommerce/payment/service/impl/PaymentServiceImpl.java#L224) · [订单补偿](https://github.com/ZeYuYang1024/ecommerce-platform/blob/c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f/ecommerce-order/src/main/java/com/ecommerce/order/service/impl/OrderServiceImpl.java#L586)

### 履约、售后与退款

```mermaid
sequenceDiagram
  participant L as 物流本地事务
  participant O as 订单发货占用
  participant W as 托管仓储
  participant MQ as Outbox/MQ
  participant A as 订单售后
  L->>O: 取整单快照；先占用订单
  Note over O,A: 以订单行锁串行占用与退款
  L->>O: beforeCommit 续租
  L->>O: afterCommit 确认；回滚释放未确认占用
  L->>W: 托管出库任务经本地重试队列协调
  W->>MQ: outbound-shipped
  MQ->>L: 乐观更新运单，产生 shipping-dispatched
  MQ->>O: shipping-dispatched / order-delivered
  O->>MQ: 整单首次推进触发商业库存消耗
  A->>O: 锁订单并核验售后/占用与退款状态
  A->>MQ: after-sale-refund-requested
  MQ->>MQ: 支付库锁支付、去重并产生 order-refunded
  MQ->>A: 校验退款结果，符合条件才发库存释放
```

- **发货及履约**：物流先查询整单快照，校验行 ID、SKU、数量、收货及商家/仓库归属；以 `(order_id,client_request_id)` 判运单重放。先向订单取得占用：订单锁订单行、要求 PAID 和库存确认、无其他占用、无退款冲突，再按 orderId+shippingNo 写现有 claim，租期 30 分钟。物流本地事务 `beforeCommit` 续租、`afterCommit` 确认、回滚释放未确认占用。轻仓可直接 DISPATCHED 并写 Outbox；托管仓履约任务创建出库、分配实物库存并处理取消，托管调用保持当前跨服务时序。仓库出库事件到物流用版本 CAS 更新、产出交运事件。签收由轨迹去重、时间顺序、有效包裹签收和数量覆盖共同判定。订单按行锁和状态 CAS 推进，整单库存消耗事件同提交。管理与周期清理对过期占用验证证据，不可验证或仓库已出库时保留相应占用。 [物流创建和回调](../ecommerce-logistics/src/main/java/com/ecommerce/logistics/service/impl/ShippingServiceImpl.java#L80) · [托管任务](../ecommerce-logistics/src/main/java/com/ecommerce/logistics/service/ManagedOutboundService.java#L38) · [物流出库消费者](../ecommerce-logistics/src/main/java/com/ecommerce/logistics/consumer/OutboundShippedConsumer.java#L34) · [订单履约](../ecommerce-order/src/main/java/com/ecommerce/order/service/OrderFulfillmentService.java#L25) · [订单占用 SQL](../ecommerce-order/src/main/java/com/ecommerce/order/mapper/ShippingClaimMapper.java#L14)
- **买家售后**：申请在订单行锁内核对本人、支付未发货、余额/纯积分及现有申请；一单一条、重复返回原单。审核锁售后行，商家只能审核本归属，拒绝必填理由；同 txn 更新为 REFUNDING、递增 attempt、写退款请求。退款失败重试按订单→售后顺序上锁；结局事务也按此顺序。售后资格读取也可能触发占用核实和写入，不能施加只读事务或将它静态化。 [售后入口](../ecommerce-order/src/main/java/com/ecommerce/order/service/AfterSaleService.java#L49) · [占用核实](../ecommerce-order/src/main/java/com/ecommerce/order/fulfillment/evidence/ShippingEvidenceService.java)
- **人工退款与结局**：支付平台/商家端先校验金额及归属再 Feign 到订单。用 orderNo+requestId 和记录的退款 key 防重，占用或进行中申请阻挡不相容操作；合法请求写 key 和 `after-sale-refund-requested`。非法请求以 `noRollbackFor` 写 SENT 拒绝凭证并返回 E23。支付库判按 caseId+attempt 或人工 key 去重、锁支付、计算累计并发结局；订单根据关联、买家、金额、类型及 attempt 处理失败、累计部分退款和全退，已取消和发货后手工全退不释放库存。现有异常分支（缺订单、状态不一致或发现发货）记录警告，并不追加库存操作。会员另消费成功退款结果处理积分与成长值。 [人工受理](../ecommerce-order/src/main/java/com/ecommerce/order/service/AfterSaleService.java#L146) · [订单结局](../ecommerce-order/src/main/java/com/ecommerce/order/service/AfterSaleService.java#L221) · [支付人工入口](../ecommerce-payment/src/main/java/com/ecommerce/payment/service/impl/PaymentServiceImpl.java#L145)

### 查询、对账、运维调用链

| 链路 | AS-IS 可观察顺序 | TO-BE |
|---|---|---|
| 买家列表、详情、摘要 | 网关→O→I385/367/401；列表先分页再批量明细与摘要；摘要不调物流；编号/结算号先按买家选中，再按主键详情。B 轨迹复用编号详情鉴权后按订单找运单，再按运单读取。 | 买家 HTTP→Queries；结算恢复→Checkout→买家详情接口，轨迹仍执行同顺序。 |
| 商家列表 | 网关→A/M→I492；商品 SPU→候选 id→状态+时序分页→批量明细/摘要→只见自己的行与混单裁剪。 | A→Queries.merchantOrders→内部商家兼容规则；原候选 SQL 不改。 |
| 平台列表 | 网关→A→I477；状态可选，全局分页，后批量明细和物流摘要。 | A→Queries.platformOrders。 |
| 支付、会员、物流、评价 | Feign→O 各独立 projection；只有发货读取明细并补 merchantId；评价只有布尔；财务整单归属走 I528/546。 | 保留路由→InternalApi 按用例读取最小已承诺投影。 |
| 管理对账与支付批对账 | A 查询 createdAt，投影 updatedAt；O 的 POST 批次查 orderNo。支付对账把两个结果合成支付/退款核对，本身不改订单状态。 | 两路→InternalApi.reconciliationByCreatedAt / reconciliationByOrderNumbers，合同和排序独立。 |
| Outbox 查询及人工重试 | 后台或 monitor→A40–74→I666–686→common 查询、汇总或原子重置。订单退款重试→AS81→I653，是新事件。 | A→OutboxOperations→common；AS 退款重试→Lifecycle，同样产生业务重试事件。 |

### 目标写路径

| 现有入口 | 目标调用链 | 保留的提交点 |
|---|---|---|
| 买家下单、秒杀消息 | OrderController → Checkout.place；SeckillOrderConsumer → Checkout.SeckillIntake.accept | 两个独立 REQUIRED 入口均提交本地订单、明细和创建事件；只有普通结算执行同步券/积分与原回滚回调 |
| 支付结果、库存确认 | OrderPaidConsumer → Lifecycle.Events → 事务外预读 → OrderLifecycle.PaymentWrites；StockReservedConsumer → Lifecycle.Events → 单条 SQL | 收款/缺货事件处理各一笔事务；库存确认无新增事务 |
| 买家取消、管理变更、超时 | 各 Controller → Lifecycle 对应取消命令；OrderExpiryJob → Expiry.findDue → 逐 ID Expiry.expire | 每次状态 CAS 与取消事件同事务，扫描在写事务外 |
| 发货与签收、占用维护 | ShippingDispatchedConsumer / OrderDeliveredConsumer → Fulfillment.Events；内部占用 HTTP → Fulfillment.Claims；过期维护由 ShippingClaimCleanupJob 经 ClaimCleanup 委托 | 事件和订单库存消耗同事务；占用获取仍按订单→售后加锁；维护遵循既有证据及确认/删除规则 |
| 售后、人工退款和退款结局 | AfterSaleController → AfterSales 或 Manual；AfterSaleRefundedConsumer → Outcomes；售后内部 → ShippingEvidence | 现有逐用例 REQUIRED；人工拒绝在返回 E23 前按原 noRollbackFor 提交；退款结局与必要的库存释放同事务 |

### Spring 事务对照

| 已有调用点 | 当前事务、锁和提交责任 | 目标与验证点 |
|---|---|---|
| 普通、秒杀 create | 各自 REQUIRED，订单/明细/Outbox 在同数据源；普通路径 Feign 在 tx 内。唯一键恢复读用行锁；首次和重放返回不同形态。 | Checkout 两条公共入口维持不同 Bean 和时序；真实 MySQL 验证插入及 Outbox 任一步失败的回滚。 |
| 结算 rollback callback | 事务 synchronization active 时注册，rollback 后跨 Bean REQUIRES_NEW；积分只在原 catch 尝试同步释放。 | 保留回调注册点和 Bean 代理。通过 Spring 真实事务测试外层回滚、内层补偿独立提交及无活动同步行为。 |
| 支付路由、库存补偿 | P 预读和消息分派没有事务；I586/618 每路径 REQUIRED，锁消息订单号，状态 CAS + Outbox；前者用预读取 reco 的 ID/用户/号。 | Events 门面内部保留预读，跨代理调用同包事务实现。不要给整个 consumer/门面加事务；真实数据库区分快照和锁。 |
| 取消、过期、管理更新、补偿重试 | 各 REQUIRED。取消/管理/过期靠旧状态 CAS；重试退款按 ID 锁；merchant 管理 F SPU 仍在 txn 内。 | Lifecycle 命令/定时入口维持独立，过期扫描不包循环。验证冲突失败码和至少一次事件行为。 |
| 售后申请/审核/重试/结局 | REQUIRED。申请锁订单；审核锁售后；重试/结局先订单再售后。拒绝人工退款对特定异常 noRollbackFor。 | AfterSales 实现同注解、同锁顺序，同一事务写 case/key/outbox。拒绝记录在异常返回时仍可另连接读取。 |
| 占用四操作与履约 | claim REQUIRED 持订单锁并读售后冲突；confirm/release/releaseCancelled 与 reaper 无新增事务注解，可参与现有调用方事务；advance REQUIRED。 | Fulfillment Claims + Advance 各守原切面。核实 reaper 被售后调用时能写入并参与既有事务；不要在读取路径加 readOnly。 |
| 普通读、summary、人工 Outbox | 读路径无显式事务；common 重置一条 UPDATE，方案 01 持有 CAS 策略。 | Queries/InternalApi/OutboxOperations 禁止类级事务改变当前观察范围。 |
| 下游跨服务 | 无分布式数据库事务；物流回调 afterCommit/rollback 标志与支付、库存、仓储各有本地事务。 | 07 保留远程时序与异常。跨服务切换由 02/03/04/05 后续评审。 |

**已验证** Spring 代理控制订单事务入口。设计基线 I289/I355/I301 等同类调用为未标事务的读取，超时入口经跨 Bean 代理。Phase 0 与 Phase 1 的隔离验收已观测到事务连接、回调提交/回滚、锁等待与实际 SQL。物流批量发货的原实现使用外层一笔事务和同类 createShipping，后续履约迁移仍应单独验证。状态、回调或退款迁移需保留原事务入口、事务传播和锁前置条件。目标部署环境的事务管理器绑定和隔离设置留待联调。

## 6. 状态与一致性

**源码确认** `PENDING=0, PAID=1, SHIPPED=2, COMPLETED=3, CANCELLED=4, REFUNDED=5`。库存已确认、待补偿退款、人工退款 key、累计退款金额、物流占用与售后状态是独立事实。实现迁移按现有分支保留。 [枚举和文字](../ecommerce-common/src/main/java/com/ecommerce/common/constant/OrderStatus.java#L7) · [订单 SQL](../ecommerce-order/src/main/java/com/ecommerce/order/mapper/OrderMapper.java#L13)

```mermaid
stateDiagram-v2
  [*] --> Pending: 普通或秒杀创建
  Pending --> Paid: 期限内支付确认
  Pending --> Cancelled: 买家或管理取消、超时、缺货
  Paid --> Cancelled: 缺货补偿
  Paid --> Shipped: 交运
  Paid --> Completed: 整单签收先到
  Shipped --> Completed: 签收
  Pending --> Refunded: 合法全退结局先于支付事件
  Paid --> Refunded: 全退成功
  Cancelled --> Refunded: 补偿全退成功
  Shipped --> Refunded: 匹配人工全退
  Completed --> Refunded: 匹配人工全退
```

`CAS(a,b)` 是 `UPDATE order SET status=b WHERE id=? AND status=a`，以及通过 MyBatis-Plus 实体规则注入的逻辑删除筛选，以影响行数是否为 1 判定；实际 SQL 由运行回归采集。 `FOR UPDATE` 与写入在同一订单本地事务，除以下明确说明的非事务入口。

| 当前 → 目标 / 触发 | 前置、SQL 和事务 | 重复、非法、R/CAS 失败与事件 |
|---|---|---|
| 无 → 0 / 普通、秒杀 | INSERT，结算 `(userId,clientRequestId)` 唯一、订单号唯一，状态待支付，事务写明细 | 普通重放同指纹复原、冲突 E20 或原异常；秒杀重复同用户和指纹跳过，不符抛异常。 `order-created` 每次成功新建一次，Saga 元数据保留。 |
| 0 → 1 / 支付确认 | P 预读，I586 消息编号锁，PAID 消息、支付时点早于截止、CAS(0,1) | 已支付/已发货等不迁移；CAS 0 返回 false；有非空去重 SPU 才产生 `recommendation-signal`。 |
| 0/1 → 原状态 / 库存预留 | `markInventoryReserved` 按 orderNo、status IN(0,1)、deleted=0 置 true，无独立事务服务 | 重复置 true 或无匹配；当前忽略影响行数，无 Outbox。 |
| 0 → 4 / 买家或平台取消 | 买家归属，管理时 merchant 整单；CAS(0,4)，一笔事务 | 买家重复/竞态 E02；管理同状态成功且不写，其他目标 E07；仅赢 CAS 写 `order-cancelled`，附可选 `seckill-stock-release`、`coupon-release`。 |
| 0 → 4 / 超时扫描 | 候选 SQL cutoff 包含边界，单条事务重算截止和 CAS(0,4) | 状态已变、无订单、未到期或输 CAS 均跳过，事件同取消。 |
| 0 → 4 或 4 → 4 / 迟到收款 | 0 且 paidAt>=截止时锁内 CAS(0,4)，发取消并标退款；已 4 则只看退款旗标 | 旗标已置时不重复生成 `order-refund-required`；CAS 输无事件，confirmed=false。 |
| 0/1 → 4 / 库存失败 | P 按取消消息分派；I618 校验空值并锁、CAS(previous,4) | 其他状态无操作；成功发取消 3 类事件，previous=1 时才增加 `order-refund-required`。 |
| 4 → 4 / 人工补偿重试 | 行锁，取消且 `payment_refund_required=true` | 合法调用每次新建 `order-refund-required` replay 事件；缺单 E01、无待补偿 E19；支付端处理幂等。 |
| 1 → 2 / 交运 | F advance 锁订单行，整单交运要求已确认库存，CAS(1,2) | 整单且 CAS 成功写 `order-stock-consumed`；历史非整单交运可推进但不写该事件。整单缺库存或消费时明细为空抛异常，回滚并由 MQ 重试。 |
| 2 → 3 / 签收 | F 锁内 CAS(2,3)，此分支不再消费库存 | 相同签收再到已 3 不操作；历史非整单也允许从 2 到 3。 |
| 1 → 3 / 整单签收先到 | F 锁内 wholeOrder 且库存已确认，CAS(1,3)+库存消耗事件 | 非整单签收并且仍为 1 无操作；之后交运和重复签收不重新消费。 |
| 5 → 5 / 退款后交运或签收 | F 锁内、wholeOrder、inventoryReserved=true 时补写库存消耗 | 订单保持 REFUNDED，该分支未另加订单级去重，库存端仍按事件日志去重。 |
| 任意存在 → 原状态 / 合法部分退款 | AS 结果锁订单和售后；非 correlated、校验类型/人/余额；金额 SQL `GREATEST` 累计单调 | 旧累计不覆盖较大累计，无订单迁移、无库存释放；异常结局按原规则记录。 |
| 4 → 5 / 已取消全退 | AS 锁内校验全退和累计，CAS(4,5) | 记录售后结局，现有分支不依据返回值再次决定释放；无释放事件。已 5 只做可能的售后记录补齐。 |
| 0/1 → 5 / 付款迟到前已退或支付后全退 | 锁内核对退款金额、用户、相关申请和现有状态，CAS(旧,5) | 状态不匹配/输 CAS 或检测发货冲突记录警告，无自动库存释放；正常且未发货发 `after-sale-stock-release`。 |
| 2/3 → 5 / 发货后手工全退 | 只在本次结果 key 与订单里的手工退款 key 匹配，锁内 CAS | 不发库存释放；无 key 的成功与当前订单状态冲突时保留现有警告路径。 |
| — / 无法匹配或失败退款结果 | 缺单时按申请 ID/单号锁申请、核对 attempt，允许记录一致的成功；其余走失败或忽略现行分支 | 晚到失败不得覆盖新 attempt，重复已退款不应再次释放；真实支付成功和状态异常需人工核对。 |

### 6.1 状态迁移所有权（P1-02）

| 所有者 | 所有权及条件 | 锁和事务前置 | 同事务 Outbox | 禁止承担的操作 |
|---|---|---|---|---|
| Lifecycle | `0→1` 支付，`0→4` 买家/管理员/超时/迟到收款，`0/1→4` 缺货；`4→4` 迟到收款或补偿重试。`0/1` 的库存确认是状态不变的条件标记 | 支付与缺货按订单号锁行，补偿重试按 id 锁行。普通取消、管理与到期走旧状态 CAS；任务每单一事务。库存确认沿用单条 SQL | 期限内支付可发推荐，取消发库存及可选秒杀/券释放，需退款时发 `order-refund-required`。库存确认无事件 | 不接管 `2/3/5` 迁移、不绕过原状态判断或产生成功退款 |
| Fulfillment | `1→2` 交运、整单签收先到 `1→3`、`2→3` 签收；`5→5` 原补消费分支。发货占用是独立事实 | 履约事件锁订单再 CAS，整单分支核验库存。占用获取独立事务先锁订单，再核对售后 case；确认、释放与核证沿用各自进入路径的事务 | 仅原有整单迁移或已退款补消费条件下发送 `order-stock-consumed` | 不确认支付、取消或改写退款累计，不用发货事件替代售后结果 |
| AfterSales | `0/1/4→5` 合法全退、`2/3→5` 匹配人工全退、部分退款状态不变只更新累计；维护售后 case 和人工 key | 结局、申请、重试及人工入口按各自原规则锁行，需同时锁时按订单→售后；审核仅锁 case；拒绝保留 noRollbackFor | 受理发送 `after-sale-refund-requested`，未发货符合既有条件才发 `after-sale-stock-release`，拒绝写 SENT 记账 | 不负责支付、到期关闭与发货状态推进，不把拒绝记账改成普通发送，不替代补偿退款入口 |

初始 PENDING 归 Checkout 和秒杀创建。模块可复用既有 Mapper CAS 机制，业务条件、锁与事件由各能力自己编排；不引入统一状态机或集中状态写入模块。

### 售后和发货占用的独立状态

| 状态变化 | 条件与落库语义 |
|---|---|
| 无 → 售后 PENDING | 本人订单、已付未发、存在余额或纯积分，且无手工退款，订单行锁下 INSERT。重复申请返回现有记录。 |
| PENDING → REJECTED 或 REFUNDING | 审核按 ID 锁 case，商家限定已存 merchantId；拒绝需原因；同意递增 attempt、清错误、同事务 Outbox 请求。已审核再提交 E11。 |
| FAILED → REFUNDING | 读申请，锁订单后锁 case，核对状态与资格或已退款事实，再递增 attempt 并写请求。 |
| REFUNDING → FAILED，或符合现有成功分支 → REFUNDED | 失败限定当前申请/attempt 且仍为 REFUNDING；成功按现有关联及金额规则记录，`recordRefund` 可补非拒绝、未退款的 case。当前已 REFUNDED 或 REJECTED 的 case 保留；成功但无可安全释放库存证据时可带警告。 |
| 手工退款标记 | 同 orderNo+requestID 的拒绝记录持续返回拒绝，已活动或历史已请求直接幂等。非法输入记 SENT 后按 noRollbackFor 仍报错；合法锁订单，写 manual_refund_key 和 Outbox；匹配结局时清 key。现行查询结果 `REJECTED/PENDING/UNKNOWN` 原样。 |
| 占用获取、续租、确认、清理 | 订单行锁下校验 PAID、库存确认、无其他占用和退款冲突。claim INSERT/ON DUPLICATE 续期 30 分钟；已确认为 NULL 续租时仍为 NULL。普通 release 只删未确认，cancelled release 仅托管。到期核查使用 `expires_at<=NOW()` 条件确认/删除，管理可核实已确认托管；仓储已出库但物流缺失保留并报 E25。 |

**源码确认** Outbox 生产保留事务内写入与既定载荷。订单创建/秒杀用 `OrderInventoryMessage`，取消/履约/退款释放仍用该类型，秒杀释放、券释放、推荐信号、补偿退款、售后请求分别保持原 DTO。 `manual-refund-rejected` 是 SENT 记录，不属于发布 topic。方案 01 的 CAS 只管发送状态与至少一次交付，不能改变业务事务是否已提交。 [订单 topic 清单](design-01-outbox-relay.md#13-各模块-topic-清单迁移时必须显式注册不能依赖兜底)

## 7. 目标模块和 Java 接口草案

**建议** 接口按既有用例与适配方分组。下面的 `Page` 暂沿用 MyBatis-Plus Page 对外 JSON，理由是 records/current/size/total 等兼容。接口不接受 QueryWrapper、不返回订单实体、不把 Feign Client 注入 Controller。传输参数复用现有 DTO，普通领域异常继续映射到原 `BusinessException`。当前已需透传远程业务结果的购物车清理、物流轨迹与批对账错误继续用 `Result`，避免迁移过程中人为改变 HTTP 200 错误信封。

Java 草案省略 import。 `OrderVO/OrderSummaryVO/OutboxMessageVO` 来自既有订单 response 包；`OrderInternalVO/OrderMemberVO/ReconOrderVO/CheckoutCartLine/OrderPaidMessage/OrderInventoryMessage/SeckillOrderMessage/OrderRefundedMessage/ManualRefundCommand` 来自 common DTO；`TrackingVO` 为现有 order client DTO；`OutboxSummary` 来自 common Outbox。以下每个 public 顶层类型对应单独文件，嵌套接口随其顶层文件。

### 7.1 Checkout · 结算

```java
public interface OrderCheckout {
    OrderVO place(Long buyerId, CreateOrderRequest request);
    OrderVO recover(Long buyerId, String requestId);
    Result<Void> cleanPurchasedCart(Long buyerId, String orderNo, List<CheckoutCartLine> lines);

    interface SeckillIntake {
        void accept(SeckillOrderMessage message);
    }
}
```

- **职责和语义**：处理普通结算顺序、可信快照、价格、券/积分、请求幂等与回滚补偿。recover 恢复已持久的请求及券；clean 用真实成交数量和购物车行快照，保留重试结构。秒杀由独立输入接口承接带价格的 MQ 消息，共用已有 Saga 元数据与本地 Outbox 契约。
- **异常与事务**：普通下单保留 E04/E07/E16/E17/E20 及远程业务码，唯一键恢复和回滚回调完整保留；recover 保留 E01；cart 透传 Result 和现有降级。普通 place 和秒杀 accept 各自 REQUIRED，读/清理无新增事务。
- **内部依赖**：订单、明细 Mapper，ProductSpu/Member/Coupon/Cart Client，common Outbox 与既有跨 Bean CouponReleaseOutboxService；用窄 `BuyerOrderDetails` 读取当前详情，用内部 `OrderViews` 渲染首次/重放。保存事务不被查询模块反向调用。
- **职责边界、选择与测试**：支付与状态变更、商家列表、远程账务重设计仍归各自模块。复用秒杀 Bean，避免构造通用 SKU 入口而抹去两条证据链。删除此接口会让编排散回 HTTP/MQ，具有封装价值。用假 Feign 返回验证顺序、退化与返回；消费与结算接口分别用 Spring/MySQL 确认可观察的原子性与回滚。

**Phase 2 实际实现**。Controller 的下单、恢复和清车直接调用 Checkout。Phase 2 的三个无事务兼容方法已在 Phase 4 退役。普通 `place` 与秒杀 `SeckillIntake.accept` 分别保留原 REQUIRED 代理入口，恢复与清车通过 BuyerOrderDetails 复用原查询。隔离 MySQL 证实并发首次请求的输方在订单加锁重读后仍可能看到旧的明细快照。本次保留既有行为，后续新事务重放能返回完整明细。 [Phase 2 事务与并发证据](phase-2-order-deep-modules-report.md)

### 7.2 Lifecycle · 订单支付、取消与过期

```java
public interface OrderLifecycle {
    void cancelByBuyer(Long buyerId, Long orderId);
    void updateFromAdmin(Long orderId, Integer status, String userType, Long merchantId);
    void retryCompensationRefund(Long orderId);

    interface Events {
        void onPaymentStatus(OrderPaidMessage message);
        void stockReserved(OrderInventoryMessage message);
    }
    interface Expiry {
        List<Long> findDue(int limit);
        void expire(Long orderId);
    }
}
```

- **职责和语义**：隐藏支付状态路由、预读与行锁、截止判定、条件状态更新、补偿标志与事件。包内 `OrderPaymentWrites.confirmPayment(Order,...)` 的返回值用于支付事件成功日志。公开事件入口只接收消息。管理维持同状态 no-op、待支付→取消和商家整单保护。Expired 列表用 ID，调度可逐条续跑。
- **异常与事务**：E01/E02/E07/E19 原样，非法 MQ 路由延续现行丢弃/传播行为，仍交 MQ 容器重试。OrderPaymentEvents 的前置读取先于事务，经包内 `OrderPaymentWrites` 进入 OrderLifecycleImpl 事务代理。`OrderLifecycleImpl` 也持有取消、超时关闭及人工重试原 REQUIRED 事务。旧兼容入口已退役。消息按订单号锁定，预读快照继续决定推荐字段，stockReserved 沿用无自建事务的单条 SQL。
- **依赖、职责界限、方案比较**：OrderMapper/OrderItemMapper、内部商家范围与付款窗口、Outbox 生产；履约与售后不调用该模块来套单一状态机。若将支付消费者查库留在外部，调用方仍需理解实体状态，删除测试显示该复杂度应收进生命周期。候选期先沿用现有 CAS；不新增通用命令总线。
- **测试边界**：以用户取消/管理/事件/过期接口断言状态及消息，测试重复和过期的可观测行为；时点可测 helper，行锁、CAS、回滚用 Spring+MySQL。校验无论 Spring 使用哪种代理，时序仍符合表 5。

### 7.3 Queries · 买家与管理订单视图

```java
public interface BuyerOrderDetails {
    OrderVO buyerDetail(Long buyerId, Long orderId);
    OrderVO buyerDetailByNumber(Long buyerId, String orderNo);
}
public interface OrderQueries extends BuyerOrderDetails {
    Page<OrderVO> buyerOrders(Long buyerId, int page, int size, Integer status);
    List<OrderSummaryVO> buyerSummaries(Long buyerId, int limit);
    Result<TrackingVO> buyerTracking(Long buyerId, String orderNo);

    interface Management {
        Page<OrderVO> platformOrders(int page, int size, Integer status);
        Page<OrderVO> merchantOrders(Long merchantId, int page, int size, Integer status);
    }
}
```

- **职责和语义**：拥有买家隔离、分页/排序、明细批量装载、物流摘要容错、商家视图裁剪和轨迹协调。Checkout 只依赖共享详情，买家与后台各注入适用接口；一个实现可实现两个公开面。沿用已有 VO，保留 ID/编号查询错误差别、HTTP 轨迹透传和商家部分可见。
- **异常、事务和数据**：E01/E07、轨迹 code404 及可传播的 Feign 异常不变，无新增事务。Order/Item Mapper、LogisticsClient、商家兼容政策及现有投影映射。摘要容错以空字段体现；不使用售后占用核实代替视图物流查询。
- **选择、非职责和测试**：多个入口共享批量预取及视图语义，删除模块会让可见性和容错扩散。避免每个 Controller 再套一个等价 Service 或另建查询库。用买家/商家 page、排序、明细及金额/PII 款项测试；Feign 假实现覆盖退化，MySQL 验证分页以及 NULL/布尔历史行。

### 7.4 InternalApi · 服务间读契约

```java
public interface OrderInternalApi {
    Optional<OrderInternalVO> paymentSnapshot(String orderNo, Long buyerId);
    Optional<OrderInternalVO> shippingSnapshot(Long orderId);
    Optional<OrderMemberVO> memberSnapshot(String orderNo);
    boolean reviewEligible(Long orderId, Long buyerId, Long spuId);
    List<String> merchantOrderNumbers(Long merchantId);
    boolean merchantOwnsEntireOrder(Long merchantId, String orderNo);
    List<ReconOrderVO> reconciliationByCreatedAt(LocalDateTime start, LocalDateTime end);
    Result<List<ReconOrderVO>> reconciliationByOrderNumbers(List<String> orderNos);
}
```

- **职责、参数和异常**：仅为现有服务间用例构建投影，包含平台日期对账与内部号批对账。Optional.empty 映射既有 HTTP 200/code404。review 和归属为 boolean。批号规模检查维持业务码400，日期解析留 HTTP 适配层；未知号不填充，字段使用 common 对账 DTO。不将售后手工退款和物流占用写入口放入读接口。
- **数据与事务**：直接使用 OrderMapper/OrderItemMapper、商品批 SKU 和商家范围，复用付款窗口纯规则；无新增事务，不经过买家页面视图。支付/会员读取少字段且不加载物流，历史发货回查失败保持现状。
- **选择、替代及测试**：每种投影与调用者的授权/数据约束不同，共用一个“大详情”会暴露未请求的字段并诱导下游复刻规则。保留用例名，查询与兼容逻辑进一个模块。用实际 REST/Feign JSON 夹具断言投影、业务状态与历史归属，使用假商品响应覆盖回查，同步验证真实 SQL 的 IN 与时间边界。

### 7.5 AfterSales 与 Fulfillment · 实际能力

```java
public interface OrderAfterSales {
    record BuyerStatus(boolean canApply, AfterSale application, BigDecimal refundableAmount) {}

    BuyerStatus buyerStatus(Long buyerId, String orderNo);
    AfterSale apply(Long buyerId, String orderNo, String reason);
    Page<AfterSale> list(Long merchantId, AfterSale.Status status, int page, int size);
    AfterSale review(Long merchantId, Long caseId, boolean approved, String note);
    AfterSale retryRefund(Long caseId);

    interface Manual {
        void requestManualRefund(String orderNo, ManualRefundCommand command);
        String manualRefundState(String orderNo, String requestId);
    }
    interface Outcomes {
        void finish(OrderRefundedMessage result);
    }
}

public interface OrderFulfillment {
    interface Events {
        void dispatched(Long orderId, boolean wholeOrder);
        void delivered(Long orderId, boolean wholeOrder);
    }
    interface Claims {
        void claim(Long orderId, String shippingNo, Long shippingId, boolean managed);
        void confirm(Long orderId, String shippingNo);
        void releaseUnconfirmed(Long orderId, String shippingNo);
        void releaseCancelled(Long orderId, String shippingNo);
        int releaseExpired(Long orderId);
    }
}

// com.ecommerce.order.fulfillment.evidence
public interface ClaimCleanup {
    void cleanup();
}
```

- **售后**。AfterSaleService 直接实现三个接口，沿用原 case 实体、枚举、分页和 BuyerStatus JSON。平台列表与审核保持原 null 范围，商家入口依旧先校验商家头再按 case 归属过滤。申请、审核、重试、人工退款和结局的事务保留，拒绝记录沿用 noRollbackFor。CaseView 替换须满足 §8.2 后单独评审。
- **履约**。Events 的两个命名入口通过无事务适配器进入原 OrderFulfillmentService.advance 代理。Claims 由履约包内的 OrderFulfillmentClaims 实现，原 REQUIRED 由 claim 承担，确认及直接释放沿用无自建事务的单条 SQL。过期释放委托 ShippingEvidence。独立调度只依赖核证包的 ClaimCleanup，原 cleanup 循环、配置键、100 条批次和逾期核实保留。
- **证据与互斥**。AfterSaleService 通过 ShippingEvidence 核实发货证据。Claims 和人工退款在原位置使用 RefundShippingInterlock，保留先锁订单、原校验与短路逻辑，以及必要的 case 锁。售后事务实现仍在原包；原 ShippingClaimReaper 逻辑由包内 ShippingEvidenceService 承担。[调用及事务矩阵](phase-3c-order-deep-modules-report.md)

### 7.6 OutboxOperations · Phase 4 实际能力

```java
public interface OrderOutboxOperations {
    record Filter(String topic, Integer status, String aggregateId) {}

    Page<OutboxMessageVO> messages(Filter filter, int page, int size);
    OutboxSummary summary(Filter filter);
    int retryOne(Long messageId);
    int retryBatch(Filter filter, int limit);
}
```

实现位于 outboxoperations，Controller 直接注入该能力。查询、汇总及批量重试固定 order 范围，单条重试仍按 ID。现有分页投影、0/1 与批次数值保留。公共 OutboxService 负责参数白名单、明细和 SQL，异常由原 advice 处理；新增运维方法不另开业务事务。 `OrderOutboxPublisher` 与 `CouponReleaseOutboxService` 不依赖该界面。这里有分页包装与范围兼容价值，但不是新的可靠投递引擎；简化替代是管理适配层直接使用 common，代价是将 scope/filter/运维投影再次留在 Controller。以现有 A 路由测试和 common 状态测试验收。

## 8. 目标包和依赖方向

```text
com.ecommerce.order
  controller/
    OrderController, OrderInternalController, AdminOrderController
    BuyerLogisticsController, AfterSaleController
  checkout/
    OrderCheckout [public]
    OrderCheckoutImpl [package]
    SeckillOrderCreationService [package]
  lifecycle/
    OrderLifecycle [public]
    OrderLifecycleImpl, OrderPaymentEvents, OrderPaymentWrites [package]
    OrderExpiryJob
  query/
    OrderQueries, BuyerOrderDetails [public 接口]
    OrderQueriesImpl [package]
  internalapi/
    OrderInternalApi [public]
    OrderInternalApiImpl [package]
  aftersale/
    OrderAfterSales [public]
    interop/RefundShippingInterlock [内部协作，跨包公开]
  fulfillment/
    OrderFulfillment [public]
    OrderFulfillmentEvents, OrderFulfillmentClaims, ShippingClaimCleanupJob [package]
    evidence/ShippingEvidence, evidence/ClaimCleanup [内部协作，跨包公开]
    evidence/ShippingEvidenceService [package]
  service/AfterSaleService, service/OrderFulfillmentService [原事务实现，原位]
  outboxoperations/
    OrderOutboxOperations [public]
    OrderOutboxOperationsImpl [package]
  outbox/OrderOutboxPublisher, outbox/CouponReleaseOutboxService [原位]
  lifecycle/policy/OrderPaymentWindow
  query/view/OrderViews
  query/scope/OrderMerchantScope
  mapper/, entity/, client/, dto/, common/, consumer/, transaction/ [原位]
```

- **保留与移动**：Mapper、Entity、Feign 契约、原 DTO、`OrderApplication`、`OrderTransactionCoordinator`、Consumer 包和 Publisher 路由保留。迁移 Controller 方法到独立 `OrderInternalController` 时，类前缀仍 `/api/v1`，同一 HTTP 映射总是只注册一次。现有 DTO 和枚举公开语义不改变，客服类从相应模块迁移实现。跨包技术类型继续受约束，实体只出现在模块实现与兼容且明确的内部 helper 中。
- **拆分与新增**：旧实现中的显示和读路径先转到 query/internalapi，checkout 再取出同步下单与对账恢复，Lifecycle 最后取出事务写入。 `OrderViews` 提供同样的输出映射但由调用方指定原来允许加载的内容（首次创建、重放、列表和详情），避免因复用自动发生远程摘要。 `OrderPaymentWindow` 用单一配置复用有效期/截止语义。 `OrderMerchantScope` 收拢列表/整单权限跨模块共用的 SPU 回查和判定，shipping/售后保留各自 SKU 回查策略。 `RefundShippingInterlock` 只在已有锁内判断冲突，不直接负责审核、发货或事务开启。
- **Java 可见性和代理**：HTTP、MQ 及任务构造器只注入它们用到的公开接口；实现优先包可见，事务方法保持 public 和可代理（不设 final），逐步确认 Spring bean 注册、代理模式及计划任务入口。 五个共享类型放在业务所有者的子包，必须跨包访问时才公开，适配层不直接依赖。 `ShippingEvidence.reconcileClaimsAndCheckShipping` 为履约拥有的有副作用的内部证据接口，契约见 §8.1。若实际代理方式限制某 Bean 包可见，优先保留 Java 可见性并以依赖规则约束，而不是调整代理配置。
- **兼容层退役**。原 OrderService 和 OrderServiceImpl 已删除，最后四条运维入口已直接接到 OrderOutboxOperations。有效业务测试按能力迁移，Saga 保留。支付的事务写接口限定在生命周期包内，售后和履约的原事务实现留在原包。[迁移和回滚](phase-4-order-deep-modules-report.md)

```mermaid
flowchart TD
  Entry[Controller / Consumer / Job] --> API[所需能力接口]
  API --> Implementation[各包实现]
  Checkout[checkout] --> Detail[query.BuyerOrderDetails]
  Checkout --> Views[query.view]
  Checkout --> Window[lifecycle.policy]
  Read[query / internalapi] --> Window
  Read --> Merchant[query.scope]
  Lifecycle[lifecycle] --> Merchant
  Lifecycle --> Window
  Fulfillment[fulfillment] --> Service[service 中的原事务所有者]
  Fulfillment --> Evidence[fulfillment.evidence 核证与清理]
  Fulfillment --> Interlock[aftersale.interop]
  Service --> Evidence
  Service --> Interlock
  Evidence --> Access[Mapper / 物流和仓储 Feign]
  Interlock --> Access
  Operations[outboxoperations] --> Common[common Outbox]
  Publisher[outbox 发布器] --> Common
```

禁止 `Queries → Checkout`、`Lifecycle → AfterSales` 及业务能力反依赖 HTTP/MQ 入口。Phase 3C 的发货占用通过售后发布的 `RefundShippingInterlock` 协作，由其读取原 Mapper。售后通过 `ShippingEvidence` 使用证据核实。Phase 4.1 将 `ClaimCleanup` 的契约放在实现所在的 `fulfillment.evidence`，消除核证包回指 `fulfillment` 的类型依赖。原售后和履约事务类继续留在 `service`。图为关键包边，完整字节码包图及来源类见 [Phase 4.1 报告](phase-4.1-order-deep-modules-closure-report.md#完整包依赖图)。已有 Mapper、Feign 和业务事务继续承担原数据与远程行为。

### 8.1 共享组件的所有权（P1-01、P1-03）

| 组件、所有者 | 职责、调用方与依赖 | 事务前置与副作用 |
|---|---|---|
| OrderPaymentWindow · Lifecycle policy | 以配置的时长与 createdAt 计算截止，提供边界比较；Lifecycle、Expiry、Queries 与 InternalApi 共用。仅依赖配置和传入时点，接受外部提供的当次时间。 | 不开事务，不读库/MQ，无 I/O；调用方保留当前时钟取值和到期等号含义。 |
| OrderViews · Queries view | 只共享订单字段、明细和状态文本的映射。Checkout 明确使用 `created`（空明细、无物流）与 `replayed`（已存明细、无物流）；Queries 的 `detail` 接受授权后预装明细/摘要，商家视图在自己的入口先裁剪，保留现有可见字段和小计。没有 `includeItems`、`isMerchant` 等布尔组合。 | 传入已读取数据，不再追加查询、远程调用或事务；读取时机由 Checkout 或 Queries 负责。 |
| OrderMerchantScope · Queries scope | 同一 SPU 后备规则服务 Queries、InternalApi 财务投影及 Lifecycle 管理操作；分别暴露候选及整单判定。依赖现有 Mapper 和商品 SPU Client，不依赖调用模块。发货快照与售后继续各自的 SKU 归属及不同降级。 | 不增加事务。Lifecycle 在现有写事务内的商家判定保持原位置；其余查询原样。仅读取或 Feign 查询，商品 SPU 异常按现有空集合语义。 |
| RefundShippingInterlock · AfterSales interop | 售后发布的窄内部能力，履约 Claims 与售后人工退款使用。`blocksShipping(Long orderId, String manualRefundKey)` 有 key 直接返回，否则锁定 case 并判断 PENDING 或 REFUNDING，只依赖 AfterSaleMapper 和既有状态。 | 调用方已开启原事务并按订单→售后锁序持有订单行；仅冲突检查/锁定查询，不取得订单锁、不写 case、不新增事务。只读买家状态查询不通过强锁入口。 |
| ShippingEvidence · Fulfillment evidence | AfterSales 和 Claims 使用的占用核证接口，由包内 ShippingEvidenceService 实现。依赖 ShippingClaimMapper、LogisticsClient、WarehouseShipmentClient。保持对已生效占用的快速返回，其余过期占用按已有顺序核证。 | 不添加事务。买家状态调用无事务及订单行锁，产生的单条 SQL 会独立提交；申请/手工退款/结局/重试继承原事务和调用方已有的订单锁。可能调用物流摘要、撤销托管未出库单、条件确认或删除过期占用；远程撤销不能被本地回滚。禁止加 readOnly。 |
| ClaimCleanup · Fulfillment evidence | ShippingClaimCleanupJob 使用的单批清理能力，与 ShippingEvidence 由同一核证 Bean 实现。 | 无自建事务。原最多 100 条扫描、排序、逐条异常处理及证据核实。任务配置及唯一注册保留。 |

实际签名为 `boolean reconcileClaimsAndCheckShipping(Long orderId)`。true 仍表示有效占用、核实有物流，或仓库已出库但缺物流的保守分支；false 表示原路径未发现有效占用。物流响应为空、错误、缺行或托管缺 shippingId 时传播异常，不能折算为 false；仓储不可用亦传播。核证失败时不删除该条占用；无外层事务时已完成的早前占用操作仍可能保留。claim 内部用 `reconcileClaimsAndCheckOtherShipping(Long orderId, String shippingNo)` 排除本发货号。人工 `releaseExpired(Long orderId)` 与 ClaimCleanup 继续各自的扫描范围和异常策略。[现行证据](../ecommerce-order/src/main/java/com/ecommerce/order/fulfillment/evidence/ShippingEvidenceService.java) · [售后调用](../ecommerce-order/src/main/java/com/ecommerce/order/service/AfterSaleService.java)

依赖检查针对业务所有者包和上述调用列表，不保留一个通用 support 包。其他共享候选在出现第二个真实调用方并需要稳定契约前保持所属用例内部可见。

### 8.2 CaseView 启用门槛（P1-05）

现行 `AfterSale` 无父类业务字段（直接继承 Object），序列化范围是实体声明的字段和 Lombok getters。枚举按名称 `PENDING/REJECTED/REFUNDING/REFUNDED/FAILED` 输出，`failureReason` 的更新策略不决定 JSON；实体无 class-level null 排除，`Result.data` null 则由信封的 NON_NULL 处理。订单 JsonMapper 的 Long 字符串与秒级 LocalDateTime 文本需覆盖，包括超 JS 安全整数的 ID。买家状态嵌套 `application`，管理分页保留 Page 的 records/total/current/size/pages 等实际元数据与数值/字符串类型。队列中的 platform null merchantId、未审核 reviewNote、无退款号及 failureReason 需对照真实 HTTP；保持 missing 与 explicit null 的差别。 [实体](../ecommerce-order/src/main/java/com/ecommerce/order/entity/AfterSale.java#L11) · [Jackson](../ecommerce-common/src/main/java/com/ecommerce/common/config/JacksonConfig.java#L25)

Phase 0 已从当前控制器和生产 Jackson 配置取得申请、查询、审核和失败重试黄金样本，Phase 1 已将其固化到自动化回归。后续阶段应在同一序列化入口对候选 CaseView、BuyerStatus 和 Page 做 JSON tree 对比，并单测 Long、时间、失败与权限信封。不要求字段顺序一致；其余字段、值、null/缺失、枚举及类型须一致。Phase 0 不引入 CaseView。证据不足时 Phase 3B 保留实体响应，DTO 治理另立任务。

## 9. 兼容性和候选方案关系

| 约束 | 本方案的执行方式 |
|---|---|
| HTTP 与 JSON | 以 39 条方法/路径矩阵为基准。保留 Header 默认与必填、请求参数名、状态校验和错误编码，完整比对 Result、字段是否存在、null、Long 字符串、时间、Page 结构。适配层保留认证信息提取、协议转换与必要参数校验。 |
| 权限、数据隔离 | 网关权限维持不变，HTTP 提取信息交给业务模块继续执行本人/整单/部分视图/历史快照等原校验。监控 Feign 等直连调用与管理端入口同时回归。 |
| 查询 | 保留 SQL 条件、排序、分页、历史 NULL 行与降级。尤其是混合商家候选 SQL 与视图过滤存在差异、管理对账两端都有值才筛选、Outbox summary 忽略 status。 |
| 数据、事务、消息 | 不变更数据库表、DDL、索引、默认值、topic、group、payload；保留本地同步远程调用、行锁、异常传播、Outbox 与订单记录同事务及回调独立事务。锁和条件 SQL 的变化须单独批准。 |
| 01 | 本地 Phase 1 已合并，生产者和管理端通过现有 common 契约，Publisher 不移动、不重复实现 Relay。未来接入保持生产位置和 topic；若并行交付，先核对实际部署版本及 01 接口变化。 |
| 02 | 保留现有 `DistributedTransactionContext`、coordinator、库存与支付测试依赖，保留事务/幂等字段，未使用库存 Feign 也另行决策。 |
| 03 | 先固定 Checkout seam 与测试，保持商品/券/积分的同步调用和原事务。把远程写移出事务或把补偿全改成事件列入独立方案。 |
| 04 | 人工退款状态、`manual_refund_key`、SENT 拒绝记账、金额/退款结果契约均留原语义；不迁移手工状态存储。 |
| 05 | 保留物流/仓储/商业库存的跨服务状态机、占用 lease 和证据核实。拆订单接口可先行，变更发货状态图需单独审批。 |
| 08 | 保留 common 现有 DTO、枚举和自动装配，新增接口及内部投影仅在 order 包。 |
| 09 | 商家隔离和历史兼容按现有四套用例验证，允许抽取规则位置。身份、租户规则、历史回填及附加脱敏属于独立方案。 |

## 10. 分阶段实施与回滚

以下为已批准的迁移计划。Phase 0、Phase 1、Phase 2 已完成对应评审，Phase 3A 获单独授权并已实施。Phase 3B 与 Phase 3C 已独立提交，Phase 4 获单独授权、完成正式验收并独立提交。Phase 4.1 按独立审查结论收敛验收证据。编号按能验证的替换切片安排，每阶段提交应独立可回退。路径使用第 2 节的 O/ 和 T/。涉及保留旧实现的期间，各入口只指向一条实际业务路径，避免并行写入。

| 阶段与目标 | 预计文件、实施顺序 | 前置及兼容 | 测试、验收与回滚 |
|---|---|---|---|
| **0 证实基线**，不改订单行为 | 复查基线中 O/controller 全部 4 类、service/OrderService.java、service/impl/OrderServiceImpl.java、mapper 四个 SQL 声明类、OrderApplication.java、application.yml 与网关 AuthFilter/Gateway 路由、相关各服务 Feign。记录 39 路由、25 Java 声明、六类直接调用方；确认 01 当前进度、实际数据库迁移与事务代理。先运行现有 Probes/CI，无生产实现变更。新检查若要存档，建议仅新增 07 Phase 0 报告；新测试先于迁移属于后续授权。 | Design Review；隔离数据库、测试身份和可观测日志；现有业务库由人工决定只读权限。 | 记录命令、数量、失败与跳过；真实事务与 SQL 的已知缺口单列；确认没有 01 冲突。回滚仅停环境和测试，不需回退应用或库。 |
| **1 查询与内部投影**，Controller 不查库、不调 Feign | 新增 O/query/{OrderQueries,BuyerOrderDetails,OrderQueriesImpl}.java、internalapi/{OrderInternalApi,OrderInternalApiImpl}.java、controller/OrderInternalController.java、lifecycle/policy/OrderPaymentWindow.java、query/view/OrderViews.java、query/scope/OrderMerchantScope.java，修改 O/controller/{OrderController,AdminOrderController,BuyerLogisticsController}.java 与 O/service/impl/OrderServiceImpl.java。先建立真实 HTTP 合同和 view tests，再按支付/会员、发货/评价/财务、买家/平台/商家、轨迹逐组迁移；逐一移除旧 Controller 路由，留 Service 对 legacy 读调用的临时委托，Checkout 和 Lifecycle 旧写入口不移动。Phase 1A 先固化临时探针并在旧实现运行。Phase 1B 保留既有测试断言，通过真实模块夹具重接构造器；新增 T/architecture/OrderModuleBoundariesTest.java、网关路由回归和 Spring/MySQL 查询验证。现有 OrderMapper 与 OrderItemMapper 各共用一条原读取表达式，供兼容入口及新模块调用。完整文件清单与执行记录见 Phase 1 报告。 | Phase 0 固定实际 JSON/错误/分页，确认同一路由只注册一次；使用原 Feign，原 Mapper，保留历史 tenant 规则及 read/no-tx。 | 39 路由契约清单未减少，Controller package 的生产类无 Mapper 或 Feign Client 依赖，发货快照/金融整单/评价/轨迹及商品/物流失败的差异回归通过。可回滚每个路由切片及对应 bean；没有数据迁移。 |
| **2 Checkout 独立（已实施）** | Phase 2A 在旧生产实现通过 Checkout 专项测试。2B 新增 O/checkout/{OrderCheckout,OrderCheckoutImpl}.java，迁移三个 Checkout 方法及专属 helper，保留旧服务无事务委托。2C 将秒杀服务移到 checkout，通过 SeckillIntake 接入原消费者。原隔离脚本及 Saga 夹具继续使用，生产与测试文件见 Phase 2 报告。 | Phase 1 独立提交及冻结基线验证通过。普通和秒杀创建各持有原 REQUIRED 事务，券与积分调用时序保持原状。 | 隔离 MySQL 验证幂等与唯一键实际竞争、原子性、回滚和补偿。HTTP 路由与 MQ 黄金样本复核。按 Phase 2 报告独立回退接线、实现及测试。 |
| **3A 生命周期（已实施）** | 新增 O/lifecycle/{OrderLifecycle,OrderLifecycleImpl,OrderPaymentEvents}.java，移动 OrderExpiryJob，切换支付、库存确认、管理、买家及售后控制器的补偿重试接线。旧接口继续委托。 | Phase 2 独立提交验证通过；事务外预读与事务内锁定保持分离，保留原 CAS、批次、调度键与 topic/group。 | 新增 Lifecycle 专项测试在旧实现通过后再迁移，真实 MySQL 共观察 14 次锁等待。回滚见 Phase 3A 报告。 |
| **3B 售后与履约窄接口（已实施）** | 新增 OrderAfterSales、OrderFulfillment。售后原实现直接挂接口，履约事件与占用用无事务适配器，定时任务经 ClaimCleanup 委托。Controller 与退款、交运和签收 Consumer 改用窄接口。 | 独立 3A 基线及旧实现专项验证通过。保留原实体、锁顺序、Feign、占用及退款互斥行为。 | 保留冻结 HTTP/MQ 与 14 条锁等待路径，新增五条竞争。回滚独立恢复接线和调度注册，无需 3C。 |
| **3C 占用与退款互斥提取（已实施）** | 新增 O/fulfillment/evidence/{ShippingEvidence,ShippingEvidenceService}.java 和 aftersale/interop/RefundShippingInterlock.java。占用迁入现有 OrderFulfillmentClaims，原 ShippingClaimReaper 移除。测试覆盖实库证据失败、订单→证据→case 顺序及原事务代理。 | 独立 Phase 3B 基线通过；证据、互斥、占用三个切片分开回归。 | 验证真实数据库锁序、占用与退款竞争、证据异常及拒绝凭证提交。回滚按 Phase 3C 变更整组还原至 Phase 3B Bean 接线。 |
| **4 运维剥离与结构收尾（已实施）** | 运维抽取至 outboxoperations，验证旧实现与新入口的相同契约。按能力迁移有效测试，移除旧 OrderService 及实现，支付写接口收窄到生命周期包内。新增最终 Spring 装配、字节码和实库运维测试。 | Phase 3C 独立提交，完整基线通过。冻结契约、事务证据、common Outbox、Saga 均保留。 | 订单 305、全仓 1221、19 条真实锁等待，正式测试零失败、错误和跳过，分步 package 成功。回滚至 Phase 3C 原接线。[Phase 4 报告](phase-4-order-deep-modules-report.md) |
| **4.1 最终验收缺口收敛** | `ClaimCleanup` 迁到 evidence，增加全量字节码包环及方向检查，补齐 MVC 成功/失败与实库结果，19 条并发路径按当前业务连接对取证。 | Phase 4 已提交为 fa4f41f，隔离基线先复跑，保持冻结资源及原事务。 | 按 R07-01 至 R07-06 独立取证，当前增量及回滚见 [Phase 4.1 报告](phase-4.1-order-deep-modules-closure-report.md)。 |

**上线与并行工作建议**：各阶段优先在同一部署的同一版本激活，Controller 路由和 Consumer group 不做运行期开关。结构重构保持消息兼容，但切换前后要观察消费入站次数、取消/退款状态分布、Outbox 重复与错误码，回滚采用应用版本回退。涉及 01 Publisher 或 common 租约的独立变动从源头对齐，07 不随手覆盖它们。

## 11. 测试和验收矩阵

### 已有测试与夹具

历史 143 个订单测试实例分布如下。现有订单测试多用 Mockito、standalone MockMvc 或直接构造实例，未发现订单模块使用 `@SpringBootTest` 证明这些事务入口真实生效。本节记录设计时夹具，现行执行、用例迁移和结论见 Phase 4 报告。

| T/ 文件（历史实例数） | 已覆盖与缺口 |
|---|---|
| `controller/OrderControllerTest.java` (9)，`BuyerLogisticsControllerTest.java` (2) | 列表/状态、摘要、结算恢复、创建、支付/发货快照、旧商家字段、缺 U、轨迹顺序及不存在。未看到全面覆盖会员/评价/批对账/整单资格各错误的 MVC。 |
| `controller/AdminOrderControllerTest.java` (4)，`AdminOrderControllerValidationTest.java` (19) | Outbox 列表、汇总和重试，参数异常、0/1、非法批状态、持久化错误、管理状态校验及无旧发货路径。缺日期解析边界及售后 Controller 专门的 MVC。 |
| `service/impl/OrderServiceImplTest.java` (51)，`OrderServiceImplMerchantTest.java` (11)，`OrderServicePointsReservationTest.java` (6) | 可信快照、幂等视图、券、积分、查询、取消、补偿与租户行为。I-T144 的用例名暗示“漏券仍返回原单”，实际断言 E20，迁移按断言保持。I-T193–215 手动模拟 rollback synchronization，I-T417–428 使用额外 MQ mock 断言未直接发送；不能证明真实回滚、行锁或代理。 |
| `service/AfterSaleServiceTest.java` (10)，`SeckillOrderCreationServiceTest.java` (2)，`ShippingClaimReaperTest.java` (4) | 人工退款拒绝重放、互斥、归属、重复结果、退款重试、签收后全退、秒杀重放、清理证据。并发的 DB 锁顺序、真实持久化身份与退款提交仍空缺。 |
| `consumer/OrderPaidConsumerTest.java` (5)，`OrderDeliveredConsumerTest.java` (5)，`OrderConsumerGroupTest.java` (1)，`OrderPaidMessageConversionTest.java` (1) | 支付状态分派/晚到、整单签收先到和退款后补消费、group 隔离、日期转换。没有真实 Broker 抢占或 DB 锁竞争验证。 |
| `outbox/OrderOutboxPublisherTest.java` (11)，`transaction/OrderSagaFlowContractTest.java` (2) | Phase 1 的租约/发送状态；Saga 正常与缺货重放。Saga :19/39、:82/100/118 直接 new inventory/payment/order 实现，mock Mapper；保留接口依赖与历史断言直到替换测试通过。 |
| `src/test/resources/mockito-extensions/org.mockito.plugins.MockMaker` | 现有 Mockito 夹具，保持；未发现 JUnit 的订单 SQL 初始化或真实事务夹具。 |

### Phase 0 与后续的真实 MySQL 方案（P2-01）

每次在独立临时 MySQL 容器或独占隔离库初始化 `docs/init.sql` 及订单相关迁移（积分预留、售后、商务一致性、checkout、优惠券、履约退款、秒杀、交易 Outbox）。固定买家、SKU、订单号和各种状态作为夹具；测试结束丢弃临时库。业务库最多只做 metadata 读取。用生产 MyBatis-Plus 配置的映射、分页和 MetaObjectHandler，独立连接池/连接和实际 Spring 事务代理。远程 Feign 用可注入的确定性实现，区分 200、业务失败、异常，记录其调用次数与当前事务。固定事件 paidAt、用远离边界的创建时间或数据库会话固定时间；双线程用 latch/barrier 在 SQL/远程调用边界放行，超时时判失败。禁止 sleep 积攒概率，禁止包测试外层事务以免吞掉真实提交/回滚/REQUIRES_NEW。

Phase 0 使用临时 Java 探针。Phase 1 将其固化为 `OrderBaselineMySqlTest`，用 `scripts/test-order-phase1-mysql.sh` 启动隔离实例、验证沙箱标记并执行订单 reactor。脚本也为 common 既有 Outbox 套件准备独立库。普通 CI 缺端口时订单 MySQL 套件显式跳过，阶段并发验收须在启用隔离环境的执行中通过。全仓按 `mvn -B -ntp -fae clean test` 与 `mvn -B -ntp -Dmaven.test.skip=true package` 分步执行。 [命令和验证结果](phase-1-order-deep-modules-report.md#15-构建与测试)

### 验收要求与执行证据

| ID / 阶段 | 可观察行为和场景 | 环境与验收 | Phase 4.1 执行证据 |
|---|---|---| --- |
| T01 / 0–1 | 39 条路径的成功与代表性失败。比对 U/T/M、query 默认、分页、JSON 字段/null/Long/日期、HTTP 包装与业务码。特别是日期格式错/批号超限业务码与真 HTTP 400 的区分。 | standalone MockMvc 快速合同 + Spring 上下文真实全局 advice/Jackson；网关合同用现有路由/认证测试，生产部署时验证监控直连。 | 39 条真实本地 MVC 请求有成功与代表负向证据。36 份冻结样本、原错误与网关测试通过。生产网络未执行。 |
| T02 / 1 | InternalApi 本人/非本人/缺单、支付无 items、会员无 expiry、发货缺行/混合归属、评价状态+SPU、对账缺号不补及范围、整单 true/false。 | 服务接口测试，用商品假响应；SQL 范围和投影配 MySQL 小样本，无需起商品服务。 | 同/异用户、缺单及各投影、对账和两类商家范围通过实库 MVC。 |
| T03 / 1 | Queries 分页、状态、摘要空行/首项/数量、买家详情 01/07 错误、整单与混单支出和 PII 字段。 | MySQL 验证分页与排序，Feign 假端口返回事实，断言 JSON/VO。 | 分页/逻辑删除、摘要、详情、越权与 PII 裁剪的实库／模块测试通过。 |
| T04 / 2 | Checkout 同请求、异指纹/券、并发唯一保护、真实 SKU 与收货指纹、初次/重放/恢复三份 JSON。下游券/积分调用次序、cart 加购保护和错误透传。 | 假远程＋Spring/MySQL，核对订单 Outbox 内容及远程收到的业务参数。 | 普通/秒杀、同/异指纹竞争、首次/重放/恢复与购物车的实库及受控远程测试通过。 |
| T05 / 3 | 表 6 的生命周期数据驱动用例，涵盖重复、非法、超时等号、空 paidAt 及 CAS 输。 | 业务接口用已知固定数据和 fake 时钟/控制时点；SELECT FOR UPDATE 与 CAS 真 MySQL。 | 支付截止等号、状态与迟到返回 false、库存及超时逐单验证通过。 |
| T06 / 2–3 | 重复秒杀、重复确认/取消、缺货先到等；补偿重试下游幂等、迟到旧 attempt、全单签收先到与退款后旧消息。 | 状态与 Outbox 断言，必要时复用 Saga 夹具；消息契约可离线验证，实际消费重试用隔离 Broker 组。 | 重复、乱序和重放本地验证通过，发送存储及 wire 已比较。真实 Broker 重投未运行。 |
| T07 / 1、3 | merchant A、merchant B、平台 null、混单、历史 false 或 null，严格区分部分可见列表、整单财务写与售后归属。 | 真 MySQL fixture + 商品假响应；覆盖候选 SQL 与实际行裁剪差异、已记录 null、历史下游失败。 | 历史 SKU/SPU、平台 null、部分可见、整单和售后范围的实库断言通过。 |
| T08 / 1 | 物流摘要空/异常按现状降级；轨迹双调用先鉴权，查单失败 code404、tracking Result 和未捕获异常。 | 假 Feign + standalone MVC，断言无跨用户轨迹，保持返回字段。 | 物流摘要降级、轨迹绑定和错误信封在本地 MVC 通过，Feign 网络未运行。 |
| T09 / 1–3 | 历史订单无请求号/指纹、缺库存标志、旧 shipment whole_order=false、历史 NULL 金额/merchant，已发货和退款累计。 | 加载既有历史数据形状到隔离库，明确行为与产品审阅项，别在测试建立虚构十全数据。 | 隔离夹具验证历史请求号/指纹、NULL SPU、旧履约及退款形状；真实历史数据分布待核查。 |
| T10 / 0、3 | 两个事务抢支付/取消；占用与售后、退款同时争用；取消/超时扫描/退款同记录；影响行数、实际锁范围、死锁/超时结果。 | MySQL InnoDB、独立连接、同步栅栏可控放行，断言赢家、持久状态、事件数和失败码；不靠 sleep。 | 19 条原业务路径精确匹配 InnoDB 连接对、CAS 与结果；另有无关等待负向用例。未注入真实死锁或锁超时。 |
| T11 / 2–3 | 在明细之后、写 Outbox 之前/之后及 commit 前异常，订单/明细/Outbox 原子；取消/履约/售后同事务事件；保留人工拒绝的独立语义。 | 真 MySQL + Spring 事务，事务外第二连接观察提交与回滚，mock mapper 不能替代。 | 原事务方法的失败回滚、Outbox 原子性及人工退款拒绝独立提交通过，JDBC 提交应答失败未注入。 |
| T12 / 2–3 | Spring 代理识别实际公开入口；checkout coupon rollback 的 REQUIRES_NEW、积分异常、手工 noRollbackFor，定时每行独立事务，支付预读 tx 外，售后读取 reaper 可写。 | Spring 实际 Bean，检查注册的 synchronization 并从另一连接核对结果，验证异常和 afterCompletion；只反射注解不算通过。 | 实际 class-based Spring 代理、REQUIRES_NEW、noRollbackFor、证据副作用与逐单事务通过；完整 Boot 部署未运行。 |
| T13 / 1、4 | Controller/Consumer/Job 依赖所需接口，Controller 无 Mapper 或远程客户端 Bean，Consumer 无 Mapper；模块方向、无旧入口、无包环、仍保持独立 Outbox Publisher。现有 DTO 即使在 client 包也可用于协议返回。 | 建议先用 JUnit 静态依赖扫描/现有 `rg` CI 验证 import、注解、允许的包边，配 Spring context 防漏/重复 Bean；覆盖构造器和直接字段并检查全限定名。ArchUnit 能提供稳定字节码依赖、间接环及测试报告，但增加 test scope 下载、CI 维护与缓存成本，首次无需为几个规则引入；多模块规则扩大后再评估。 | 全量生产字节码包图无环，方向及负向测试、七能力与三调度装配通过。 |
| T14 / 0、每阶段、4 | 模块编译、全仓测试、可执行打包、关键调用方 fixture 与网关回归。 | `mvn -B -ntp -pl ecommerce-order -am test` 及分步 `mvn -B -ntp -fae clean test`、`mvn -B -ntp -Dmaven.test.skip=true package`。真实 DB 与 Broker 测试分别标是否运行，基线比较覆盖、失败和跳过。 | 原隔离脚本四步测试与打包执行通过；已知单次 clean verify 独立登记。 |

验收报告应把接口行为测试、MySQL/Spring 验证和真实远程 MQ 验收分开。透过同一个新接口构造测试调用，不以 Mapper 调用次数代替结果。保留现有测试到新合同能覆盖旧能力，再删除因内部拆分而重复的白盒断言。

## 12. 方案比较与 ADR

### 方案比较

| 方案 | 封装深度与变更局部性 | 测试成本 | 事务风险与迁移成本 | 长期维护 |
|---|---|---|---|---|
| 大 Service 按方法直接拆多个 Service | 物理类更小；调用方仍要知道 Mapper、顺序、校验和异常 | mocks 按类迁移，跨类规则用例仍重复 | 短期低，容易在抽方法时改代理入口 | 横向规则继续散布，结构容易回到万能入口 |
| **按业务能力建立深模块** | 入口表达结算、状态、视图和内部投影，远程/SQL/授权在同一用例内 | 增加可复用的行为回归，真 MySQL/Spring 费用明确 | 分阶段中等，显式保持事务、失败范围和远程口径 | 修改职责集中，新增业务可沿既有能力演进 |
| 完整 DDD / 六边形重构 | 有机会强约束跨域模型，但当前实体、编排和旧协议会同时迁移 | 需要重建大量端口、映射和上下文契约 | 高，调整 DDL 映射、聚合或事务更容易改变行为 | 只有域契约独立演进的收益能偿还长期映射成本 |
| 进一步拆分微服务 | 服务独立发布，但当前 checkout、状态、退款占用共用事务与锁 | 新增跨服务契约、重试、对账、观测和演练成本 | 最高，将订单本地原子写和竞争变为跨服务一致性 | 引入独立发布和运行负担，当前无足够依据拆进程 |

### ADR（架构方向已批准，Phase 4 已实施）

| 编号 | 决策与理由 | 代价及复议条件 |
|---|---|---|
| 07-A | 单进程保留四个主要模块；售后、履约、Outbox 按已有独立语义给窄接口。深度来自隐藏整段行为，当前模块删除后复杂度会回到多个调用者。 | 多个显式 Java 接口，接口测试和依赖约束要维护。只有独立演进证据明确才新增模块或部署单元。 |
| 07-B | 查询投影和聚合规则进模块，保留现有 DTO/Page/Result 兼容；用 Optional 表达内部快照缺失，在适配层还原信封。 | 保留部分持久化框架类型的传输耦合。未来独立契约版或多个真实 DTO 适配器可推动清理。 |
| 07-C | 事务随业务入口移动，支付预读、发货证据、手工拒绝记账和结算回滚补偿仍在其原时机运行。 | 保留锁内远程调用和已知失败窗口。只有经 03/04/05 Review 才改变。 |
| 07-D | 历史归属统一代码位置与测试边界，按列表、整单、发货快照、售后四种调用契约保留不同路径。 | 不消除历史行为差异。09 有持久化治理和数据迁移方案后复议。 |
| 07-E | 利用仓库现有 MyBatis、Feign、Spring test 和 MySQL，新增架构检查先使用轻量门槛。 | 源码扫描不能保证完整运行时图；阶段 4 复核注入 Bean。跨模块规则扩张时再评审 ArchUnit 或更强静态分析。 |

## 13. 风险清单和待人工确认

| 风险 | 证据级别、处置与归属 |
|---|---|
| 支付与超时占用交错；支付预读快照和行锁行可不同 | **源码确认** 两段读取与消息时点条件；**已验证** Phase 0 和 Phase 1 隔离数据库中两种赢家、推荐及晚到补偿。07 不重写支付时限规则。 |
| 结算同步券/积分调用在事务里，外部结果不确定 | **源码确认** 现行释放回调与积分 best effort；**已验证** 回滚补偿使用独立事务及连接。**待运行** 提交时异常和 Feign 超时但远端已执行。候选 03 决定可靠性改造，不在此调整。 |
| 历史归属不一致或过宽的掩码字段 | **源码确认** 候选 SQL、列表裁剪、快照与售后回查不同；**待人工** 若要改变旧 null、平台、混单或 extra 反查结果，走候选 09。 |
| 旧 `wholeOrder=false` 先签收、退款成功但状态/占用异常、重复补发库存消息 | **源码确认** 有跳过、保留及重复分支；**已验证** 两次全单履约可使 REFUNDED 订单两次写库存消耗事件（BUG-07-005）。库存消费者有订单锁和幂等记录；**待运行** 真实 Broker 投递和库存端到端数量验证。调整库存与发货状态由 04/05 决定。 |
| 物流超时任务只扫已发出，状态更新与 Outbox 无共同事务 | **源码确认** `ecommerce-logistics/.../scheduler/StuckShipmentChecker.java:25–49`，属于后续履约可靠性工作；07 不改。 |
| 物流占用可能跨服务持锁，历史 backfill 可能使取消件留下确认占用 | **源码确认** reaper 核证调用、旧迁移缺取消状态条件；**待运行** 目标库历史比例、超时与锁等待，必要时走 05 或单独数据治理。 |
| Outbox 运维单条只看 id，summary 不用 status | **源码确认** 01 当前契约；**待人工** 是否收紧/调整，可能影响现有 monitor 和管理台。本轮保留。 |
| 权限行为依赖网关和服务直连入口 | **源码确认** 公开路由及身份重写；**已验证** 本地网关路由和权限回归。**待运行** 目标环境内部访问治理及 Feign 直连。本轮不新增鉴权。 |
| 大型 IN/物流慢调用、历史全量对账 | **源码确认** 商家先收集订单 ID，内部接口 100 上限、日期支持空范围；**已验证** 受控非成功及异常降级。**待运行** 目标量级 SQL、P95 与网络超时。变更分页或缺省走协议评审。 |
| Spring 代理与 SQL 生成细节 | **已验证** 隔离环境中的真实事务代理、锁、逻辑删除、单笔回滚与独立提交。目标部署环境的 Bean 装配和数据仍另行核对。Phase 4 退役兼容接口，真实事务入口继续由各能力持有。 |

人工确认项：

1. 批准四个主要接口、独立售后/履约/Outbox 与先读后写的迁移顺序。七个目标能力与 Phase 0 至 Phase 4 已获各阶段对应授权。Phase 4 独立 Code Review 已完成；Phase 4.1 等待人工 Review。
2. 确认可用于锁、回调、MyBatis 和 MQ 的隔离环境，以及目标环境基线需核验的权限、索引、历史数据与订单/物流时钟。
3. 对需要业务决策的问题分别选定后续路径：管理状态允许值与合法转换的偏差、历史归属/脱敏字段、Outbox 单条 scope、过期占用核证、结算和退款窗口。若必须先解决才可迁移，替代方案仅为收窄当期改造（保留相关旧实现）、或单独批准对应候选及迁移方案。
4. HTTP 与 MQ 黄金样本自 Phase 1 纳入隔离回归，Phase 4 再次通过。手工退款、历史归属或生产消息结构的后续语义调整须另行评审。

**交付边界**。最终验收、回滚和退役矩阵见 [Phase 4 报告](phase-4-order-deep-modules-report.md)，统一风险及候选方案交付见 [最终总结](order-deep-modules-final-report.md)。
