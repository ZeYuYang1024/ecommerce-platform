# 候选方案 07 · 订单深模块最终交付

候选 07 将订单模块的调用入口收敛到七个业务能力。订单或履约状态、数据模型、跨服务协议及生产依赖继续运行在原 ecommerce-order Maven 模块和单个微服务内。Phase 4 在 `fa4f41f` 将运维接入窄接口并退役旧门面。Phase 4.1 收敛独立审查的验收缺口，提交状态为工作区增量。正式验收的范围为隔离 MySQL、本地 Spring MVC、网关权限与路由测试、本地 MQ 转换、全仓测试和打包。真实跨服务联调留作独立验证。[Phase 4 实施及验收](phase-4-order-deep-modules-report.md) · [独立 Code Review](order-deep-modules-final-code-review.md) · [Phase 4.1 收敛报告](phase-4.1-order-deep-modules-closure-report.md)

## 原始问题与入口依赖

架构审查原始提交为 33f5c6b。该提交的 OrderService 有 25 个声明、24 个方法名，三参与四参 listByUser 分别计数。OrderServiceImpl 为 1051 行 Java（含空行和注释），包含写事务、视图、远程配合、补偿和运维投影，直接依赖两个 Mapper、五个 Feign 协作者和两个 Outbox 协作者。候选 07 开始实施的 c4cdfbb 已纳入候选 01 Phase 1，仍是相同的 25 个声明及 1051 行实现。

| 原入口 | 在 33f5c6b 的直接依赖 | 最终入口 |
| --- | --- | --- |
| OrderController | OrderService、OrderMapper、OrderItemMapper、ProductSpuClient，控制器参与查询、快照和资格组装 | OrderController 调用 Checkout、Queries、Lifecycle，内部分发由 OrderInternalController 调用 InternalApi |
| BuyerLogisticsController | OrderService 和 LogisticsClient，先读订单再请求物流 | Queries 封装轨迹调用与原降级 |
| AdminOrderController | OrderService，订单列表、状态、对账、运维共用一个接口 | Management、Lifecycle、InternalApi、OutboxOperations |
| AfterSaleController | AfterSaleService、OrderService、ShippingClaimReaper | AfterSales、Manual、Lifecycle 和 Claims |
| OrderPaidConsumer / StockReservedConsumer | 前者直接查 OrderMapper 并调用 OrderService，后者直接调用 OrderMapper | Lifecycle.Events，保留事务外预读和原库存更新 |
| SeckillOrderConsumer | 具体 SeckillOrderCreationService | Checkout.SeckillIntake |
| AfterSaleRefundedConsumer | 具体 AfterSaleService | AfterSales.Outcomes |
| ShippingDispatchedConsumer / OrderDeliveredConsumer | 具体 OrderFulfillmentService | Fulfillment.Events |
| OrderExpiryJob | OrderService | Lifecycle.Expiry |
| 原 ShippingClaimReaper 调度 | 同类既持有调度也直接调用 ShippingClaimMapper、LogisticsClient、WarehouseShipmentClient | ShippingClaimCleanupJob 只依赖 ClaimCleanup，证据核实和副作用由 ShippingEvidenceService 承担 |
| OrderOutboxPublisher | common OutboxService、RocketMQTemplate、JSON 映射 | 原依赖和调度保留，运维模块独立 |

原风险集中在控制器和消费者了解存储细节、同一接口混合读写与补偿，以及跨业务的事务所有权难以从签名确认。迁移按可独立回归的阶段拆开这些依赖，保留了支付预读与锁读、优惠券独立补偿和退款占用互斥的原时序。

## 最终七个模块

| 能力及公开接口 | 真实实现和内部协作 | 事务所有权 |
| --- | --- | --- |
| **OrderQueries**。BuyerOrderDetails 的 buyerDetail、buyerDetailByNumber；buyerOrders、buyerSummaries、buyerTracking；Management.platformOrders、merchantOrders。 | OrderQueriesImpl 共用买家与管理视图实现，使用 OrderViews、OrderMerchantScope、OrderPaymentWindow 和实际 Mapper/物流客户端。 | 无自建事务，保留物流异常边界和商家列表裁剪。 |
| **OrderInternalApi**。paymentSnapshot、shippingSnapshot、memberSnapshot、reviewEligible、merchantOrderNumbers、merchantOwnsEntireOrder、reconciliationByCreatedAt、reconciliationByOrderNumbers。 | OrderInternalApiImpl 使用目的专一的快照与对账投影。共用必要的归属及付款窗口，发货快照仍按原历史 SKU 回查。 | 无自建事务。 |
| **OrderCheckout**。place、recover、cleanPurchasedCart，SeckillIntake.accept。 | OrderCheckoutImpl、SeckillOrderCreationService 共同归属下单能力，分别使用原创建算法。Checkout 通过 BuyerOrderDetails 恢复详情，复用 OrderViews 的首单和重放视图，CouponReleaseOutboxService 继续承担券回滚补偿。 | 普通及秒杀各自 REQUIRED。恢复、清车无自建事务。券补偿 REQUIRES_NEW，积分同步异常路径保留。 |
| **OrderLifecycle**。cancelByBuyer、updateFromAdmin、retryCompensationRefund，Events.onPaymentStatus、stockReserved，Expiry.findDue、expire。 | OrderLifecycleImpl、OrderPaymentEvents、包内 OrderPaymentWrites、OrderExpiryJob。策略为 OrderPaymentWindow，管理授权复用 OrderMerchantScope。 | 买家取消、管理更新、逐单关闭、支付写、库存补偿和人工补偿退款重试走原 REQUIRED。支付预读、扫描及库存确认无自建事务。 |
| **OrderAfterSales**。buyerStatus、apply、list、review、retryRefund，Manual.requestManualRefund、manualRefundState，Outcomes.finish。 | AfterSaleService 是唯一原事务实现，保留实体响应。使用 ShippingEvidence 核实发货证据，发布售后所有的 RefundShippingInterlock。 | 原售后写操作 REQUIRED。RejectedManualRefund 保持 noRollbackFor；资格与读入口保持无自建事务和原副作用。 |
| **OrderFulfillment**。Events.dispatched、delivered，Claims.claim、confirm、releaseUnconfirmed、releaseCancelled、releaseExpired。 | OrderFulfillmentEvents 无事务适配原 OrderFulfillmentService；OrderFulfillmentClaims 负责占用，ShippingEvidenceService 实现核证与 evidence 包的 ClaimCleanup，调度经该清理接口调用。调用售后发布的 RefundShippingInterlock。 | advance 和 claim 各自 REQUIRED。确认、直接释放、人工核实及清理保持无自建事务；核证继承原调用方边界。 |
| **OrderOutboxOperations**。Filter、messages、summary、retryOne、retryBatch。 | 包内 OrderOutboxOperationsImpl 固定 order 查询范围、映射原运维 VO，重试委托原 common OutboxService。 | 无自建事务，保留原单条和批量 SQL、CAS 与错误信封。 |

~~~mermaid
flowchart LR
    C[HTTP] --> Q[Queries]
    C --> I[InternalApi]
    C --> X[Checkout]
    C --> L[Lifecycle]
    C --> A[AfterSales]
    C --> F[Fulfillment]
    C --> O[OutboxOperations]
    MQ --> X
    MQ --> L
    MQ --> A
    MQ --> F
    J[业务定时任务] --> L
    J --> K[ClaimCleanup in fulfillment.evidence]
    X --> QD[BuyerOrderDetails / OrderViews]
    Q --> QD
    Q --> M[OrderMerchantScope]
    I --> M
    L --> M
    Q --> W[OrderPaymentWindow]
    I --> W
    X --> W
    L --> W
    A --> S[ShippingEvidence in fulfillment.evidence]
    K --> SM[ShippingEvidenceService]
    S --> SM
    F --> S
    F --> R[RefundShippingInterlock]
    A --> R
    O --> CO[common OutboxService]
    P[订单原 Publisher] --> CO
~~~

OrderViews 与 OrderMerchantScope 归查询模块，OrderPaymentWindow 归生命周期，RefundShippingInterlock 归售后，ShippingEvidence 与 ClaimCleanup 归履约。售后的证据依赖和履约的互斥依赖均终止于原持久化或客户端边界，Phase 4.1 将 ClaimCleanup 从履约的嵌套接口调整到核证包，去掉两条 Java 包环。完整包图的循环检测、反向写依赖、Controller 与 Consumer 直接依赖 Mapper/Feign、Checkout 直接接入 RocketMQ、Publisher → OutboxOperations 均有字节码检查。基础设施保留原数据源、Mapper、实体、DTO、Publisher、Saga 上下文及租约实现。

## 量化对照

行数用 git ls-tree/git show 读取基线、用实际工作区对应目录统计最终 Java 文件的换行数，含空行和注释，排除生成产物、资源、SQL、Markdown 及其他微服务。依赖按入口类直接注入的协作者字段槽统计，同一接口分别注入时分别计数，排除配置值、静态常量和 DTO 引用。该口径描述依赖方向，未用于推断性能或覆盖率。

| 指标 | 33f5c6b 原始 | c4cdfbb 实施前 | Phase 4 |
| --- | ---: | ---: | ---: |
| 旧 OrderService 声明数 | 25 | 25 | 0 |
| 旧 OrderServiceImpl 行数 | 1051 | 1051 | 0 |
| 订单生产 Java 文件 / 行 | 55 / 3380 | 55 / 3400 | 77 / 4118 |
| 订单测试 Java 文件 / 行 | 16 / 2945 | 16 / 3147 | 43 / 9082 |
| Controller 直接协作者 | 10 | 10 | 13 |
| Controller 直接 Mapper / Feign | 2 / 2 | 2 / 2 | 0 / 0 |
| MQ Consumer 直接协作者（含 Mapper） | 7（2） | 7（2） | 6（0） |
| 订单三条业务/发布调度直接协作者 | 7 | 7 | 5 |
| 注入旧 OrderService 的生产入口 | 6 | 6 | 0 |
| 订单测试 / 全仓（历史基线与正式验收） | 126 / 953 | 143 / 1054 | 305 / 1221 |
| 可观察真实 InnoDB 锁等待路径 | 原审查无此实测 | Phase 0 探针 8 条 | 19 |
| 路由 / HTTP 冻结样本 / MQ topic 样本 | 39 条路由 | 39 / 36 / 9，Phase 0 探针 | 39 / 36 / 9，自动化执行 |

| 能力 | 最终 Java 文件 / 行 | 直接协作者字段槽 |
| --- | ---: | ---: |
| Queries（含 view、scope） | 5 / 409 | 8 |
| InternalApi | 2 / 214 | 5 |
| Checkout（含秒杀） | 3 / 706 | 13 |
| Lifecycle（含 policy、调度及包内支付写接口） | 6 / 402 | 8 |
| AfterSales（含原位 AfterSaleService 和互斥） | 3 / 465 | 8 |
| Fulfillment（含原位 OrderFulfillmentService、证据及清理） | 7 / 336 | 12 |
| OutboxOperations | 2 / 76 | 1 |

原 Publisher 与券补偿 Bean 计入订单生产总量，属于保留的跨能力基础设施。Phase 3C 消除了 Claims 对具体售后服务、Claims 对原 Reaper、售后对原 Reaper 三处过渡关系。Phase 4 消除了 AdminOrderController 对旧门面和兼容层十个协作者字段，退役了公开支付写兼容签名。没有基准负载、延迟或生产稳定性测量。

## 阶段与证据

| 阶段 | Git 与范围 | 测试变化、事务与契约 | 此阶段后仍留有的工作 |
| --- | --- | --- | --- |
| [Phase 0](phase-0-order-deep-modules-report.md) | c4cdfbb 上审查、无独立代码提交 | 订单 143／全仓 1054，另 18 组探针，8 条锁等待、39 路由盘点、36 份 HTTP 和 9 个 MQ 样本。建立退款拒绝提交、支付两次读取和 Outbox 原子性基线。 | 探针需固化，暂未抽取业务能力。 |
| [Phase 1](phase-1-order-deep-modules-report.md) | 3b9fdc9，查询和内部投影 | 169／1081，相比前阶段 +26／+27，探针迁入 Spring/MySQL/JUnit，8 条锁等待，冻结 HTTP/MQ 进入回归。 | Checkout 和生命周期暂兼容委托。 |
| [Phase 2](phase-2-order-deep-modules-report.md) | 2584a17，普通和秒杀 Checkout | 186／1098，+17／+17，10 条锁等待，实库唯一键、重查、订单/明细/Outbox 原子性及券/积分补偿。 | BUG-07-001/002，支付和取消仍待迁移。 |
| [Phase 3A](phase-3a-order-deep-modules-report.md) | 87bd67f，Lifecycle | 226／1138，+40／+40，14 条锁等待。真实支付预读/锁、CAS、逐单关单和原补偿。 | BUG-07-003/004，旧支付兼容入口及售后/履约待收敛。 |
| [Phase 3B](phase-3b-order-deep-modules-report.md) | 6ce7f42，售后和履约窄接口 | 265／1177，+39／+39，19 条锁等待。售后原代理、拒绝提交、资格副作用、重复售后/审核/结局/占用。 | 占用与核证具体依赖待 Phase 3C。 |
| [Phase 3C](phase-3c-order-deep-modules-report.md) | fcd652b，证据、退款互斥、占用 | 288／1200，+23／+23，三段回归各保留 19 条锁等待。验证事务外核证、条件 SQL、仓储调用及本地回滚区别。 | BUG-07-005，原门面只剩运维运行调用。 |
| [Phase 4](phase-4-order-deep-modules-report.md) | fa4f41f（起点 fcd652b） | 305／1221，+17／+21，19 条锁等待。运维真实 SQL、支付可达性、七能力装配、三调度、39／36／9 契约及分步打包。 | 现有一致性与运行环境技术债继续独立治理。 |
| [Phase 4.1](phase-4.1-order-deep-modules-closure-report.md) | fa4f41f 上的验收增量，等待人工 Review | 338／1254，较 Phase 4 各增 33 项，原 19 条业务锁等待均按连接对取证。39 条请求行为、冻结 36／9 样本、无包环、分步构建。 | 部署网络、完整 Boot、CI 与业务技术债继续单独跟踪。 |

Phase 4 实施报告统计的是当时 35 个文件。其后按用户授权一起提交的 `.openidea/.gitignore`、架构 HTML 与 Phase 0 报告，使 fa4f41f 相对 fcd652b 的实际提交成为 38 个文件。原报告和独立审查保留当时的时点与 Findings。量化表中的 Phase 4 列仍以 fa4f41f 为口径。


## 统一技术债

| 编号 / 建议优先级 | 复现、证据和影响 | 当前状态、治理及风险关闭条件 |
| --- | --- | --- |
| BUG-07-001 / P2 | REPEATABLE READ，同指纹唯一键竞争的失败方使用 FOR UPDATE 读到赢家，普通读明细仍从旧快照返回空。后续新事务恢复可得完整明细。[Phase 2 并发证据](phase-2-order-deep-modules-report.md) | 已复现，原算法和用例保留。独立评估当前读或事务外恢复及锁序；须真库竞争证明失败方响应符合批准语义且无新增死锁或事务差异。 |
| BUG-07-002 / P2 | Checkout 正常返回后外层回滚，券补偿执行，积分方法体异常释放没有触发。会员默认预留一小时，任务默认 60000ms 扫描，仅在查单业务 404 时尝试释放。[Phase 3A 会员核查](phase-3a-order-deep-modules-report.md) | 已确认补偿窗口，未验证最终释放。先巡检积分释放与积压，持续积压时升级 P1。进入候选 03，建立跨服务外层回滚、网络失败和对账用例，以会员可见状态和释放可重试证据关闭。 |
| BUG-07-003 / 旧入口风险已关闭 | 旧 Java 兼容入口允许传入 A 的预读快照和 B 的订单号；状态更新 B，推荐取 A。Phase 3A 旧测试已复现。[Phase 4 可达性](phase-4-order-deep-modules-report.md#bug-07-003-可达性复核) | 旧入口退役，包内写能力只由 MQ 编排生成同一消息号的预读。正常可达的真实 MQ 用例保留推荐数据源与两个读边界。风险关闭来自调用面收窄，支付算法不变。 |
| BUG-07-004 / P1 历史问题核查 | 历史明细 spu_id 为 NULL 的单列投影可能映射 null 对象，推荐遍历抛 NPE 并回滚支付 CAS。[Phase 3A](phase-3a-order-deep-modules-report.md) | 有实际可达的消费者复现，用例仍执行。独立核对历史数据与推荐契约，验证修订后状态、事件及异常处理符合业务评审。 |
| BUG-07-005 / P2 | REFUNDED、库存已保留的订单重复收到全单履约通知，可重复写库存消耗 Outbox。库存消费者有订单级串行化、topic/orderNo 幂等和唯一键、取消记录保护及库存数量条件更新，现有替身验证重复消费不再调用 consume。[Phase 3C 核查](phase-3c-order-deep-modules-report.md#历史缺陷与已有行为) | 重复事件已确认。真实 Broker 重复投递和库存数量未验证。独立验证真实消费者与库存库上的重放、取消和数量后果，再评审履约产生侧去重。 |
| 隔离 MySQL 不是强制 CI / P2 | 有一键脚本，普通环境缺端口会跳过；阶段正式验收通过该脚本运行。 | 独立 CI 授权后，纳入沙箱完整执行并禁止将跳过算通过。 |
| 单次 clean verify 的 Saga 类路径 / P2 | 跨模块 Saga 用例在分步 test/package 执行成功，保留已知单次构建问题。 | 独立修复构建生命周期后比较 Saga 发现、执行与测试数。 |
| JDBC 提交失败及远程成功后应答丢失 / 待观测 | 隔离用例覆盖方法体和事务回滚。未执行提交不确定、远端已执行且本地不能确认的故障窗口。 | 独立故障注入、对账及可重试验证，记录外部真实可见结果。 |
| 仓储撤销无法随本地回滚 / 已确认边界 | 实库回滚恢复订单侧占用，受控仓储记录调用仍发生。[Phase 3C](phase-3c-order-deep-modules-report.md) | 如需改变，一致性及重放归候选 05 或单独业务授权。用真实仓储、订单和异常窗口验证。 |
| 完整 Boot、真实 Feign、网关、Broker 联调 / 未执行 | 本地契约测试和 wire 转换有结果，跨服务网络及 Broker 运行行为尚未测量。 | 在隔离多服务环境验证路由、授权、真实消费 ACK/重试和消息幂等。 |

## 回滚与能力选择

Phase 4.1 可按独立增量回到 fa4f41f，再按 Phase 4 独立增量回到 fcd652b。已提交的阶段按依赖逆序回退，Phase 3C → 3B → 3A → 2 → 1，从 fcd652b、6ce7f42、87bd67f、2584a17、3b9fdc9 分别恢复直接前置验收版本。Phase 0 是设计与探针基线；保留候选 01 的 c4cdfbb 作为整套 07 的起点。每段回滚按对应报告重跑阶段冻结测试。候选 07 的回滚不含数据或消息迁移，无须重置 Outbox 或移除已提交业务数据。

开发者新增买家和管理视图时使用 Queries，增加消费者专用读契约时使用 InternalApi，下单和原结算恢复用 Checkout，支付、取消和到期用 Lifecycle，售后及人工退款用 AfterSales，交运和占用用 Fulfillment，消息查询与重置用 OutboxOperations。HTTP、消费者和任务继续注入对应窄接口。涉及新事务、远程调用位置或业务状态变更的需求单独评审，验证所属模块的公开行为及实际提交边界。

候选 07 的代码与报告已备最终人工 Code Review。后续 CI、幂等、补偿和环境验证分别归独立工作项。
