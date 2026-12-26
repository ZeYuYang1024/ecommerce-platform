# 候选方案 07 · Phase 1 实施与验收报告

Phase 1 交付买家、平台和商家查询模块，以及支付、会员、发货、评价与对账的内部投影模块。旧实现先通过 22 个固化测试，再迁移生产入口。39 条 HTTP 方法与路径在真实 Spring MVC 上全部匹配，查询抽取前后的 36 份 HTTP 黄金 JSON、9 个 MQ topic 和 8 次真实锁竞争均通过对应验证。交付等待人工 Code Review。

## 1. Git 基线与工作区

开始和结束时均在 `master`，HEAD 为 `c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f`，与本地 `origin/master` 引用一致。设计基线一致，可以实施。开始时无已跟踪改动，已有未跟踪 `.openidea/.gitignore`、`docs/architecture-review-2026-12-26.html`、两份 07 评审文档。仅在获授权的设计文档中追加本阶段状态与接口说明。原方案 01 Phase 1 已在 HEAD，common Outbox CAS、租约和旧 Publisher 均沿用其现状，统一 Relay 尚未落地。 [详细设计](design-07-order-deep-modules.md) · [Phase 0 报告](phase-0-order-deep-modules-report.md) · [方案 01 Phase 1](phase-1-outbox-relay-report.md)

## 2. Phase 0 资产固化清单

`/tmp/ecommerce-order-phase0.C1RySx/` 的探针、样本及运行日志均可读。将其有效断言迁为 `OrderBaselineMySqlTest`，36 份 HTTP、9 份存储与 wire 配对 JSON、1 份 SENT 拒绝记账 JSON 和 39 行路由清单均置于 classpath。原始样本保留，JUnit 没有生成或覆写样本的入口。 [JUnit 套件](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderBaselineMySqlTest.java) · [黄金样本](../ecommerce-order/src/test/resources/order-phase1/) · [比对器](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/GoldenJson.java)

[隔离脚本](../scripts/test-order-phase1-mysql.sh) 使用 Docker MySQL 26.10.0、回环随机端口、tmpfs 和按次生成的临时账号凭据。按 `docs/init.sql` 及订单、结算、售后、履约、秒杀和 Outbox 所需的现有迁移初始化。测试账号只拥有本容器订单库和独立 `outbox_phase1_test` 的 DML 权限，以及标记表和锁等待表的 SELECT 权限。测试先核对随机令牌，按用例清理测试行，退出销毁容器。测试的调度时钟通过固定 `createdAt`、`paidAt` 和足够清晰的过期数据控制。并发推进由 latch 和另一个连接观测到的真实锁等待决定。

脚本设置 `ORDER_PHASE1_MYSQL_PORT`、`ORDER_PHASE1_MYSQL_USER`、`ORDER_PHASE1_MYSQL_PASSWORD`、`ORDER_PHASE1_MYSQL_TOKEN`，并为既有 common 集成测试设置 `OUTBOX_PHASE1_MYSQL_URL`、`OUTBOX_PHASE1_MYSQL_USER`、`OUTBOX_PHASE1_MYSQL_PASSWORD`。日常可执行以下命令。缺少 `ORDER_PHASE1_MYSQL_PORT` 时 JUnit 明确跳过订单 MySQL 套件。请求启用套件而容器、连接或标记不正确时命令失败。CI 可直接用脚本包住现有 Maven 命令，当前工作未配置新的 CI job。

```bash
# 整个订单 reactor 与真实数据库套件
scripts/test-order-phase1-mysql.sh

# 只跑订单的真实 HTTP、MQ 转换、MySQL 和 Spring 事务验证
scripts/test-order-phase1-mysql.sh -- mvn -B -ntp -pl ecommerce-order -am \
  -Dtest=OrderBaselineMySqlTest -Dsurefire.failIfNoSpecifiedTests=false test
```

## 3. 测试覆盖迁移

| Phase 0 探针 | Phase 1 JUnit | 旧生产实现 | 新生产实现 |
|---|---|---|---|
| 8 个并发赢家路径 | 支付/取消、支付/到期、占用/售后、占用/人工退款各两项 | 8 通过 | 8 通过 |
| 6 个事务及副作用 | 原子写入、拒绝记账、券补偿、支付双读、任务逐单事务、售后证据核实 | 6 通过 | 6 通过 |
| 3 组 HTTP | `checkoutAndInternalSnapshotsMatchGolden`、`merchantAndReconciliationProjectionsMatchGolden`、`afterSaleAndOutboxMatchGolden` | 36 份通过 | 36 份通过 |
| 1 组 MQ | 生产存储与 Publisher wire 分别断言，含 SENT 记账校验 | 9 个 topic 通过 | 9 个 topic 通过 |
| 4 组额外基线 | 39 路由，订单详情与轨迹，分页/逻辑删除/对账边界，商家/发货历史语义 | 4 通过 | 4 通过 |
| Phase 1B 新增 | 4 种接口类型的 Spring 唯一装配与无事务读取 1 项，编译类依赖 3 项，网关 1 项 | 随新模块加入 | 5 通过 |

订单已有 **143** 个测试原样保留，构造方式调整后断言继续执行。旧单测的真实模块与 Mapper mock 由夹具接线，买家轨迹测试进一步断言订单号读取、按主键校验、运单查找、轨迹读取的先后。Saga 夹具仍串接原库存、支付和订单代码。HTTP 控制器单测在同一 MockMvc 注册买家和内部控制器，实际投影仍由新模块生成。

## 4. 文件清单

`O` 为 `ecommerce-order/src/main/java/com/ecommerce/order`，`T` 为该模块的 `src/test/java/com/ecommerce/order`。

| 范围 | 变更 |
|---|---|
| 生产新增 9 | `O/controller/OrderInternalController.java`、`O/internalapi/{OrderInternalApi,OrderInternalApiImpl}.java`、`O/lifecycle/policy/OrderPaymentWindow.java`、`O/query/{BuyerOrderDetails,OrderQueries,OrderQueriesImpl}.java`、`O/query/scope/OrderMerchantScope.java`、`O/query/view/OrderViews.java` |
| 生产修改 6 | `O/controller/{OrderController,AdminOrderController,BuyerLogisticsController}.java`、`O/mapper/{OrderMapper,OrderItemMapper}.java`、`O/service/impl/OrderServiceImpl.java` |
| 订单测试新增 6 | `T/architecture/OrderModuleBoundariesTest.java`、`T/baseline/{GoldenJson,OrderBaselineMySqlTest}.java`、`T/internalapi/OrderInternalApiFixture.java`、`T/query/OrderQueriesFixture.java`、`T/service/impl/OrderServiceFixture.java` |
| 订单测试修改 8 | `T/controller/{AdminOrderControllerTest,AdminOrderControllerValidationTest,BuyerLogisticsControllerTest,OrderControllerTest}.java`、`T/service/impl/{OrderServiceImplMerchantTest,OrderServiceImplTest,OrderServicePointsReservationTest}.java`、`T/transaction/OrderSagaFlowContractTest.java` |
| 网关测试修改 1 | `ecommerce-gateway/src/test/java/com/ecommerce/gateway/GatewayRouteConfigTest.java` |
| 测试资源与脚本 | `ecommerce-order/src/test/resources/order-phase1/` 中的 HTTP 36、MQ 10、路由清单 1。新增 `scripts/test-order-phase1-mysql.sh` |
| 文档 | 修改 `docs/design-07-order-deep-modules.md`，新增本报告 |
| 删除 | 0 个文件、0 个业务入口、0 个既有测试 |

## 5. 模块接口及职责

| 接口或组件 | 实际职责 |
|---|---|
| `BuyerOrderDetails` | `buyerDetail` 与 `buyerDetailByNumber`。按 ID 保留缺单与越权的不同业务码，按单号仍以买家先筛选。 |
| `OrderQueries` | 继承买家详情，提供 `buyerOrders`、`buyerSummaries`、`buyerTracking`。保持分页后批量取行、摘要降级、轨迹先查单和异常透传。 |
| `OrderQueries.Management` | `platformOrders`、`merchantOrders`，共享同一实现 Bean。封装候选集、分页、明细组装和混单裁剪。 |
| `OrderInternalApi` | `paymentSnapshot`、`memberSnapshot`、`shippingSnapshot`、`reviewEligible`、`merchantOrderNumbers`、`merchantOwnsEntireOrder`、`reconciliationByOrderNumbers`、`reconciliationByCreatedAt`。缺快照由 MVC 映射回原 404 业务码，批量校验保留原 Result。 |
| `OrderPaymentWindow` | `order.payment-window:30m`、创建时间可空、`now >= deadline` 到期，扫描 cutoff 使用相同时长。 |
| `OrderViews` | `created`、`replayed`、`detail`、`merchantView`、`summary`。映射预加载数据，首次仍为空明细，重放为已存明细，两者均不调物流。 |
| `OrderMerchantScope` | 商家 SPU 候选和整单判定。商品调用降级与历史条件不变，售后和发货快照的 SKU 回查由原用例各自持有。 |

两个实现类都为包可见。两个既有 Mapper 各新增一个默认读方法以共用原 wrapper 表达式。旧日期对账仍可取得实体，新入口在同一查询上投影。批量明细查询继续使用 `order_id IN`，供下单重放、Queries 与财务投影调用。 [查询接口](../ecommerce-order/src/main/java/com/ecommerce/order/query/OrderQueries.java) · [内部投影接口](../ecommerce-order/src/main/java/com/ecommerce/order/internalapi/OrderInternalApi.java)

## 6. 依赖关系

```mermaid
flowchart LR
  subgraph Before[重构前]
    C1[订单和内部控制器] --> L1[OrderServiceImpl]
    C1 --> D1[Mapper 和 ProductSpuClient]
    T1[轨迹控制器] --> L1
    T1 --> F1[LogisticsClient]
    A1[管理控制器] --> L1
  end
  subgraph After[Phase 1]
    C2[买家和轨迹控制器] --> Q[OrderQueries]
    A2[管理控制器] --> M[OrderQueries.Management]
    A2 --> I[OrderInternalApi]
    C3[内部控制器] --> I
    C2 --> L2[旧 OrderService]
    A2 --> L2
    L2 --> Q
    L2 --> M
    L2 --> I
    Q --> D2[Mapper 和 LogisticsClient]
    I --> D3[Mapper 和 ProductSpuClient]
    Q --> S[OrderMerchantScope]
    I --> S
    L2 --> S
  end
```

旧入口仍接普通下单、恢复、清车、取消、生命周期、售后补偿及 Outbox 运维。消费者、后台任务与写入口的事务代理接线保留原有关系。设计 §8.1 明示未来履约占用只依赖售后发布的内部 `RefundShippingInterlock`，其实现直接读取 Mapper，同售后业务实现无反向引用。 [详细设计](design-07-order-deep-modules.md#81-共享组件的所有权p1-01p1-03)

## 7. OrderService 方法迁移

接口仍有 25 个声明、24 个方法名。原直接调用类中，买家轨迹退出旧接口，买家、管理、售后、支付消费者和超时任务仍按既有入口处理其余职责。

| 现有声明 | 本阶段落点 |
|---|---|
| `getOrder`、`getOrderByOrderNo` | 委托 `BuyerOrderDetails` 的两种查询 |
| `listByUser` 三参、`listByUser` 四参、`listSummariesByUser` | 委托 `OrderQueries`。三参仍复用四参，兼容既有 Java 调用 |
| `listAll`、`listByMerchant` | 委托 `OrderQueries.Management` |
| `listOrderNosByMerchant`、`merchantOwnsEntireOrder` | 委托 `OrderInternalApi` |
| `listForRecon` | 共用 `OrderMapper.findForReconciliation`，保留原 List&lt;Order&gt; 签名 |
| `paymentExpiresAt`、`expiredPendingOrders` | 使用 `OrderPaymentWindow`，旧到期扫描入口仍在 |
| `createOrder`、`getOrderByCheckoutRequest`、`cleanPurchasedCartItems` | 旧入口。创建和重放只接纯映射、恢复复用买家详情 |
| `cancelOrder`、`expirePendingOrder`、`updateStatus`、`applyInventoryCompensation`、`retryCompensationRefund`、`confirmPayment` | 旧写入口与事务。管理员商家守卫复用已有整单规则提取后的组件 |
| `listOutbox`、`getOutboxSummary`、`retryOutboxMessage`、`retryOutboxBatch` | 旧运维入口 |

[原接口](../ecommerce-order/src/main/java/com/ecommerce/order/service/OrderService.java#L18) · [兼容实现](../ecommerce-order/src/main/java/com/ecommerce/order/service/impl/OrderServiceImpl.java)

## 8. HTTP 映射对照

实际装配为买家 8、管理 8、内部投影 7、售后 15、轨迹 1，共 39 条。以下所有路径都带 `/api/v1`。路径变量、请求参数、默认值、header 和响应约束参见详细设计 §4。

| 方法 | 路径 | 旧 Controller | 当前入口 |
|---|---|---|---|
| DELETE | `/internal/orders/{id}/shipping-claim` | AfterSaleController | AfterSaleController.releaseShipping |
| DELETE | `/internal/orders/{id}/shipping-claim/cancelled` | AfterSaleController | AfterSaleController.releaseCancelledShipping |
| GET | `/admin/merchant/orders` | AdminOrderController | AdminOrderController → Management.merchantOrders |
| GET | `/admin/merchant/orders/after-sales` | AfterSaleController | AfterSaleController.merchantList |
| GET | `/admin/orders` | AdminOrderController | AdminOrderController → Management.platformOrders |
| GET | `/admin/orders/after-sales` | AfterSaleController | AfterSaleController.platformList |
| GET | `/admin/orders/outbox` | AdminOrderController | AdminOrderController → OrderService.listOutbox |
| GET | `/admin/orders/outbox/summary` | AdminOrderController | AdminOrderController → OrderService.getOutboxSummary |
| GET | `/admin/orders/recon` | AdminOrderController | AdminOrderController → InternalApi.reconciliationByCreatedAt |
| GET | `/internal/orders/merchant/order-nos` | OrderController | OrderInternalController → InternalApi.merchantOrderNumbers |
| GET | `/internal/orders/merchant/owns-entire-order` | OrderController | OrderInternalController → InternalApi.merchantOwnsEntireOrder |
| GET | `/internal/orders/no/{orderNo}` | OrderController | OrderInternalController → InternalApi.paymentSnapshot |
| GET | `/internal/orders/no/{orderNo}/member` | OrderController | OrderInternalController → InternalApi.memberSnapshot |
| GET | `/internal/orders/{id}/review-eligible` | OrderController | OrderInternalController → InternalApi.reviewEligible |
| GET | `/internal/orders/{id}/shipping-snapshot` | OrderController | OrderInternalController → InternalApi.shippingSnapshot |
| GET | `/internal/orders/{orderNo}/manual-refunds/{requestId}` | AfterSaleController | AfterSaleController.manualRefundState |
| GET | `/orders` | OrderController | OrderController → Queries.buyerOrders |
| GET | `/orders/checkout/{requestId}` | OrderController | OrderController → OrderService.getOrderByCheckoutRequest |
| GET | `/orders/no/{orderNo}` | OrderController | OrderController → Queries.buyerDetailByNumber |
| GET | `/orders/no/{orderNo}/after-sale` | AfterSaleController | AfterSaleController.get |
| GET | `/orders/no/{orderNo}/logistics` | BuyerLogisticsController | BuyerLogisticsController → Queries.buyerTracking |
| GET | `/orders/summaries` | OrderController | OrderController → Queries.buyerSummaries |
| GET | `/orders/{id}` | OrderController | OrderController → Queries.buyerDetail |
| POST | `/admin/orders/after-sales/{id}/retry` | AfterSaleController | AfterSaleController.retryRefund |
| POST | `/admin/orders/outbox/retry` | AdminOrderController | AdminOrderController → OrderService.retryOutboxMessage |
| POST | `/admin/orders/outbox/retry-batch` | AdminOrderController | AdminOrderController → OrderService.retryOutboxBatch |
| POST | `/admin/orders/{id}/compensation-refund/retry` | AfterSaleController | AfterSaleController.retryCompensationRefund |
| POST | `/admin/orders/{id}/shipping-claims/release-expired` | AfterSaleController | AfterSaleController.releaseExpiredClaims |
| POST | `/internal/orders/reconciliation` | OrderController | OrderInternalController → InternalApi.reconciliationByOrderNumbers |
| POST | `/internal/orders/{orderNo}/manual-refunds` | AfterSaleController | AfterSaleController.manualRefund |
| POST | `/orders` | OrderController | OrderController → OrderService.createOrder |
| POST | `/orders/no/{orderNo}/after-sale` | AfterSaleController | AfterSaleController.apply |
| POST | `/orders/no/{orderNo}/cart-cleanup` | OrderController | OrderController → OrderService.cleanPurchasedCartItems |
| PUT | `/admin/merchant/orders/after-sales/{id}/review` | AfterSaleController | AfterSaleController.merchantReview |
| PUT | `/admin/orders/after-sales/{id}/review` | AfterSaleController | AfterSaleController.platformReview |
| PUT | `/admin/orders/{id}/status` | AdminOrderController | AdminOrderController → OrderService.updateStatus |
| PUT | `/internal/orders/{id}/shipping-claim` | AfterSaleController | AfterSaleController.claimShipping |
| PUT | `/internal/orders/{id}/shipping-claim/confirm` | AfterSaleController | AfterSaleController.confirmShipping |
| PUT | `/orders/{id}/cancel` | OrderController | OrderController → OrderService.cancelOrder |

运行 `mvcRegistersExactlyTheBaselineRoutes` 比对 classpath 基线集合、计数并检查重复。网关增加一次通过生产 YAML 匹配公开买家与管理路径、验证七个内部投影地址均无法被任何网关路由匹配的测试。既有 AuthFilter、角色和路由测试一并运行。 [HTTP 矩阵](design-07-order-deep-modules.md#4-http-迁移矩阵) · [路由清单](../ecommerce-order/src/test/resources/order-phase1/routes.txt)

## 9. HTTP 黄金样本结果

**36/36** 通过，包含下单首次/重放/恢复与秒杀恢复、支付正确用户和错误用户、会员字段、发货快照、评价资格、买家摘要、物流摘要异常降级与轨迹错误、商家混单、两个对账入口、售后申请/审核/重试/退款拒绝及 Outbox 运维。响应通过生产 MVC controllers、Jackson 自定义和异常处理器生成。每个样本断言 HTTP 与业务码、字段集合、JSON 节点类型、null/缺失、金额及状态。动态雪花 ID 在同组保持关联一致，时间仍保留格式类型；单独断言首单和恢复的创建时间相等、截止时间相差 30 分钟。

额外场景覆盖缺失支付单、买家详情缺失与无权、轨迹成功/无运单/运输异常、评价 SPU 不符及非完成状态、归属 true 和 false、平台 null、软删、单端日期为空、闭区间边界、分页元数据类型。错误信封区分 HTTP 200 的业务 404/E01/E07 与运输异常的 HTTP 500。 [合同断言](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderBaselineMySqlTest.java)

## 10. 商家隔离与历史归属

真实混单页只暴露相应商家的明细，混单的整额、积分和收货字段沿用裁剪，`merchantManaged=false`。财务查单号和单笔授权要求每条行均通过原商家判定，混单返回 false，整单返回 true。历史发货快照在未记录行按 SKU 回查，已记录的平台归属显式 null，同时验证 SKU 可回查到本商家的历史行在 SPU 规则不满足时仍不会进入该商家列表。售后历史归属仍由既有申请用例处理，申请、审核和重试的原实体黄金 JSON 通过。 [归属规则](../ecommerce-order/src/main/java/com/ecommerce/order/query/scope/OrderMerchantScope.java) · [发货快照](../ecommerce-order/src/main/java/com/ecommerce/order/internalapi/OrderInternalApiImpl.java)

## 11. MySQL SQL 与结果

以下为 MyBatis trace 中执行过的 SQL 子句，省略投影列和占位参数。日志同时含连接标识、事务开关与影响行数。分页插件的结果另用实际返回数据校验。

| 持久化路径 | 实际 SQL 或条件 | 可观察结果 |
|---|---|---|
| 买家分页 | `WHERE deleted=0 AND (user_id = ? AND status = ?) ORDER BY created_at DESC` | 2 条有效行，软删排除，size=1 只取 LATEST，元数据仍为 Long 字符串 |
| 商家候选 | `WHERE deleted=0 AND (merchant_id = ? OR (merchant_scope_recorded = ? AND spu_id IN (?,?)))` | 保持旧候选集及后续授权，保留本商家行 |
| 明细与资格 | `WHERE deleted=0 AND (order_id IN (...))`；评价 COUNT 含 `order_id = ? AND spu_id = ?` | 只加载对应订单行，错误 SPU/状态返回 false |
| 日期对账 | `WHERE deleted=0 AND (created_at BETWEEN ? AND ?) ORDER BY created_at ASC` | 两端相同可命中边界，单端为空省去 BETWEEN，软删排除 |
| 锁与状态 | 订单 `FOR UPDATE`，`UPDATE ... WHERE deleted=0 AND (id = ? AND status = ?)` | 两线程实际等待；状态获胜及事件数量见 §13 |
| 到期任务 | `WHERE deleted = 0 AND status = 0 AND created_at <= ? ORDER BY created_at, id LIMIT ?` | 扫描事务外，首单回滚后次单独立提交 |
| 占用核证 | `INSERT ... ON DUPLICATE KEY UPDATE` 续租 30 分钟；`DELETE ... WHERE order_id = ? AND shipping_no = ? AND expires_at <= NOW()`；相同条件下 UPDATE expiry 为 NULL | 仓储允许撤销则删除 1 行，已出库则确认 1 行，证据不可用保留占用 |

使用与 Phase 0 一致的项目 DDL，包含结算唯一键、订单到期索引、商家行索引、售后唯一键、占用主键/到期索引与 Outbox 索引。生产 DDL、索引及历史数据沿用现状。 [DDL 核对](phase-0-order-deep-modules-report.md#3-实际-ddl-和索引)

## 12. Spring 装配与架构检查

Spring web 上下文扫描订单实际组件，载入生产 Jackson、真实 MyBatis 与 JdbcTransactionManager，以 Feign 合同替身控制外部结果。Bean 工厂禁止循环引用，查询、管理、买家详情和内部投影接口均各自唯一。订单与售后写入口仍是事务代理。跟踪实际 MVC 请求发现独立查询及投影 SQL 为 `tx=false`，售后核证的原副作用见下节。

3 个轻量字节码检查覆盖 Controller 不依赖 Mapper 或标注 Feign 的客户端、查询模块对旧 OrderService 和 Checkout 的反向依赖、Publisher 与六个 Consumer 的存在。接口响应使用的 client DTO 允许依赖。实际 MVC 注册集合与冻结的 39 路由一致。 [边界检查](../ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderModuleBoundariesTest.java)

## 13. 写路径、事务及并发

8 个双方向用例都观测到 InnoDB 锁等待，再按 latch 放行，读取另一个连接的可见性、状态和 Outbox 行。所有行数和事件数取自真实 MySQL。

| 案例 | 结果 |
|---|---|
| 支付 ↔ 买家取消 | 支付赢，PAID、推荐 1、取消 0，输家返回 40010002。取消赢，CANCELLED、取消 1、补偿 1、推荐 0。 |
| 支付 ↔ 超时关闭 | 超时赢，CANCELLED、取消 1、补偿 1；支付赢，PAID、超时无操作。 |
| 发货占用 ↔ 售后申请 | 占用赢，claim 1、case 0、事件 0，申请返回 40010010。申请赢，claim 0、case 1，占用返回 40010013。 |
| 发货占用 ↔ 人工退款 | 退款赢，写退款 key 与退款请求 1，claim 0，发货返回 40010013。占用赢，claim 1，退款返回 40010023，并提交 SENT 拒绝记账。 |
| 普通与秒杀下单 | 点对点订单/明细/Outbox 在同连接写，成功各 1，三条 INSERT 后注入故障回滚整笔。秒杀事件重放保持原订单与恢复响应，取消产生单条秒杀库存释放。 |
| 人工退款拒绝 | 两次超额拒绝只提交 1 条 SENT 记账，退款 key 为空，查询为 REJECTED。 |
| 券 REQUIRES_NEW | `coupon.use` 失败后三项创建写入回滚，独立事务和连接提交 1 条券释放事件。 |
| 支付事务分段 | 消费者事务外按编号预读，再经业务代理在事务内加锁并提交状态及推荐。 |
| 超时任务逐条 | 首单 Outbox 故障回滚至 PENDING，次单提交 CANCELLED，仅次单取消事件 1 条。 |
| 售后买家资格 | 证据不可用传播异常、保留占用。可撤销则产生仓储替身调用和占用 DELETE，已出库则确认占用并阻止申请。两种 SQL 在原无事务查询路径可见。 |

## 14. MQ 契约

已对下列九个 topic 逐项验证业务路径的 Outbox 存储 JSON，同时用真实旧 Publisher、RocketMQTemplate、本地消息转换器验证 wire JSON。SENT 拒绝记账另验存在且不会被发送。转换器产出的实际字节交给 Producer 测试替身，返回 `SEND_OK` 后通过真实 common CAS 路径变为 SENT。JSON 断言保留存储与 wire 之间的 Long 类型差异。

`order-created`、`order-cancelled`、`recommendation-signal`、`order-refund-required`、`coupon-release`、`after-sale-refund-requested`、`after-sale-stock-release`、`order-stock-consumed`、`seckill-stock-release`。拒绝记账 topic 为 `manual-refund-rejected`。

六个消费者的生产文件均未改动，对应 `order-paid`、`order-stock-reserved`、`shipping-dispatched`、`order-delivered`、`order-refunded`、`seckill-order`，group 沿用各类的 `${spring.application.name}` 后缀。 [MQ 样本](../ecommerce-order/src/test/resources/order-phase1/mq/) · [消费者](../ecommerce-order/src/main/java/com/ecommerce/order/consumer/)

## 15. 构建与测试

所有正式验收命令在同一个脚本创建的隔离容器生命周期内顺序执行。

```bash
scripts/test-order-phase1-mysql.sh -- bash -e -c '
  mvn -B -ntp -pl ecommerce-order -am test
  mvn -B -ntp -pl ecommerce-gateway -am test
  mvn -B -ntp -fae clean test
  mvn -B -ntp -Dmaven.test.skip=true package
'
```

| 执行 | 实际结果 |
|---|---|
| Phase 1A 旧生产实现，定向 `-Dtest=OrderBaselineMySqlTest -Dsurefire.failIfNoSpecifiedTests=false` | **22 通过**，8 次真实锁等待，0 失败/错误/跳过。首次移植遗漏测试的 JSON mapper 声明导致 testCompile 失败，补齐后在生产代码改动前重跑通过。 |
| `mvn -B -ntp -pl ecommerce-order -am test` | **390 通过**，其中订单 **169**，隔离订单套件 **23**，既有 common MySQL **20**。0 失败/错误/跳过。 |
| `mvn -B -ntp -pl ecommerce-gateway -am test` | **90 通过**，其中网关 **32**、common **58**。0 失败/错误/跳过。 |
| `mvn -B -ntp -fae clean test` | **1081 通过**，其中订单 **169**，0 失败/错误/跳过，全部启用的 reactor 模块构建成功。 |
| `mvn -B -ntp -Dmaven.test.skip=true package` | **BUILD SUCCESS**，按 CI 配置跳过测试编译及执行。 |

订单由 Phase 0 的 143 增至 169（23 项真实 Spring/MySQL 合同与事务、3 项字节码架构检查），网关增加 1，全仓由 1054 增至 1081。Phase 0 报告的订单 reactor 306 是库存 66、支付 97、订单 143 的小计。相同口径现在为 332，另外包含 common 58 后为 390。一轮开发过程的无容器快速回归记录了订单 22 个和 common 8 个条件跳过，已由最终零跳过的正式验收覆盖。测试日志由 Maven Surefire 输出，重跑上述命令可复现。

**验收结论**。Phase 1 已达到查询抽取、39 条路由、HTTP/MQ 黄金合同、商家隔离、真实 MySQL/Spring 写路径、网关合同及分步构建验收，等待人工 Code Review。

## 16. 未执行项与技术债

- 真实服务网关、服务发现、Feign 下游网络、RocketMQ Broker 投递与消费重试未执行。本轮运行本地 MVC、网关路由及鉴权测试、受控远程响应与发送转换，数据库为隔离 MySQL。目标网络联调应在可控多服务环境运行。
- 生产库 DDL/索引漂移、历史数据比例、高负载 SQL 与下游超时的 P95 未重测。单次 `clean verify` 的已知 Saga 类路径问题保留，使用两个 CI 步骤验证。
- 已登记的业务问题保留，包括管理状态入参和可执行迁移的偏差、Outbox 单条重试未按聚合类型过滤、汇总忽略 status、售后资格核实含写副作用、历史归属规则分歧。CaseView 兼容仍待以后评审，本阶段原实体黄金 JSON 已可复用。

## 17. 独立回滚

回退本报告 §4 的 6 个已修改生产文件到本阶段基线，移除 9 个新增生产文件，恢复各旧 Controller 原路由和显式构造接线。同批回退依赖新接口的测试接线、字节码边界检查与 Spring 新 Bean 用例。若保留 Phase 1A 验证资产，使用旧实现已验证的 22 项版本及同一冻结样本；隔离脚本与数据合同可独立复用。回滚无部署数据迁移，方案 01 基线随原分支保留。验证使用同一 39 路由清单和隔离 Maven 命令。

## 18. Git diff --stat

以下为从 HEAD 核对的 `git diff --stat`，临时索引用 intent-to-add 纳入新增项。实际 Git 索引未改变。设计文档在本阶段开始前已是未跟踪文件，Git 因此按全文显示。本表只纳入本阶段交付的两份文档、订单源码与测试、网关测试和隔离脚本。Phase 0 报告、架构 HTML、.openidea 继续保留。

```text
 docs/design-07-order-deep-modules.md                                |  732 +++++++++++++++++
 docs/phase-1-order-deep-modules-report.md                           |  347 ++++++++
 .../src/test/java/com/ecommerce/gateway/GatewayRouteConfigTest.java |   48 ++
 .../java/com/ecommerce/order/controller/AdminOrderController.java   |   27 +-
 .../com/ecommerce/order/controller/BuyerLogisticsController.java    |   20 +-
 .../main/java/com/ecommerce/order/controller/OrderController.java   |  158 +---
 .../com/ecommerce/order/controller/OrderInternalController.java     |   65 ++
 .../main/java/com/ecommerce/order/internalapi/OrderInternalApi.java |   21 +
 .../java/com/ecommerce/order/internalapi/OrderInternalApiImpl.java  |  193 +++++
 .../com/ecommerce/order/lifecycle/policy/OrderPaymentWindow.java    |   29 +
 .../src/main/java/com/ecommerce/order/mapper/OrderItemMapper.java   |    6 +
 .../src/main/java/com/ecommerce/order/mapper/OrderMapper.java       |    8 +
 .../src/main/java/com/ecommerce/order/query/BuyerOrderDetails.java  |    8 +
 .../src/main/java/com/ecommerce/order/query/OrderQueries.java       |   20 +
 .../src/main/java/com/ecommerce/order/query/OrderQueriesImpl.java   |  184 +++++
 .../java/com/ecommerce/order/query/scope/OrderMerchantScope.java    |   68 ++
 .../src/main/java/com/ecommerce/order/query/view/OrderViews.java    |  129 +++
 .../java/com/ecommerce/order/service/impl/OrderServiceImpl.java     |  332 +-------
 .../com/ecommerce/order/architecture/OrderModuleBoundariesTest.java |   85 ++
 .../src/test/java/com/ecommerce/order/baseline/GoldenJson.java      |  134 ++++
 .../java/com/ecommerce/order/baseline/OrderBaselineMySqlTest.java   | 1416 +++++++++++++++++++++++++++++++++
 .../com/ecommerce/order/controller/AdminOrderControllerTest.java    |    8 +
 .../order/controller/AdminOrderControllerValidationTest.java        |   10 +-
 .../ecommerce/order/controller/BuyerLogisticsControllerTest.java    |   42 +-
 .../java/com/ecommerce/order/controller/OrderControllerTest.java    |   30 +-
 .../com/ecommerce/order/internalapi/OrderInternalApiFixture.java    |   17 +
 .../test/java/com/ecommerce/order/query/OrderQueriesFixture.java    |   17 +
 .../java/com/ecommerce/order/service/impl/OrderServiceFixture.java  |   45 ++
 .../ecommerce/order/service/impl/OrderServiceImplMerchantTest.java  |    6 +-
 .../java/com/ecommerce/order/service/impl/OrderServiceImplTest.java |    4 +-
 .../order/service/impl/OrderServicePointsReservationTest.java       |    4 +-
 .../com/ecommerce/order/transaction/OrderSagaFlowContractTest.java  |    7 +-
 .../src/test/resources/order-phase1/http/batch-recon-empty.json     |    1 +
 .../src/test/resources/order-phase1/http/batch-recon.json           |    1 +
 .../resources/order-phase1/http/buyer-list-summary-failure.json     |    1 +
 .../src/test/resources/order-phase1/http/buyer-order.json           |    1 +
 .../src/test/resources/order-phase1/http/buyer-summary.json         |    1 +
 .../src/test/resources/order-phase1/http/case-apply.json            |    1 +
 .../src/test/resources/order-phase1/http/case-approve.json          |    1 +
 .../src/test/resources/order-phase1/http/case-buyer.json            |    1 +
 .../src/test/resources/order-phase1/http/case-failed.json           |    1 +
 .../src/test/resources/order-phase1/http/case-final.json            |    1 +
 ecommerce-order/src/test/resources/order-phase1/http/case-none.json |    1 +
 ecommerce-order/src/test/resources/order-phase1/http/case-page.json |    1 +
 .../src/test/resources/order-phase1/http/case-retry.json            |    1 +
 .../src/test/resources/order-phase1/http/checkout-first.json        |    1 +
 .../src/test/resources/order-phase1/http/checkout-recover.json      |    1 +
 .../src/test/resources/order-phase1/http/checkout-replay.json       |    1 +
 .../src/test/resources/order-phase1/http/manual-refund-reject.json  |    1 +
 .../src/test/resources/order-phase1/http/manual-refund-state.json   |    1 +
 .../src/test/resources/order-phase1/http/member-projection.json     |    1 +
 .../src/test/resources/order-phase1/http/merchant-mixed.json        |    1 +
 .../test/resources/order-phase1/http/merchant-ownership-mixed.json  |    1 +
 .../src/test/resources/order-phase1/http/order-recon-bad-date.json  |    1 +
 .../src/test/resources/order-phase1/http/order-recon.json           |    1 +
 .../src/test/resources/order-phase1/http/outbox-batch-invalid.json  |    1 +
 .../src/test/resources/order-phase1/http/outbox-list.json           |    1 +
 .../src/test/resources/order-phase1/http/outbox-retry-batch.json    |    1 +
 .../src/test/resources/order-phase1/http/outbox-retry-none.json     |    1 +
 .../src/test/resources/order-phase1/http/outbox-summary.json        |    1 +
 .../src/test/resources/order-phase1/http/payment-other-buyer.json   |    1 +
 .../src/test/resources/order-phase1/http/payment-projection.json    |    1 +
 .../src/test/resources/order-phase1/http/review-eligible.json       |    1 +
 .../src/test/resources/order-phase1/http/review-wrong-buyer.json    |    1 +
 .../src/test/resources/order-phase1/http/seckill-recover.json       |    1 +
 .../src/test/resources/order-phase1/http/ship-mixed-history.json    |    1 +
 .../src/test/resources/order-phase1/http/tracking-no-shipment.json  |    1 +
 .../test/resources/order-phase1/http/tracking-transport-error.json  |    1 +
 .../test/resources/order-phase1/mq/after-sale-refund-requested.json |   25 +
 .../test/resources/order-phase1/mq/after-sale-stock-release.json    |   27 +
 .../src/test/resources/order-phase1/mq/coupon-release.json          |   13 +
 .../src/test/resources/order-phase1/mq/manual-refund-rejected.json  |    6 +
 .../src/test/resources/order-phase1/mq/order-cancelled.json         |   27 +
 .../src/test/resources/order-phase1/mq/order-created.json           |   27 +
 .../src/test/resources/order-phase1/mq/order-refund-required.json   |   15 +
 .../src/test/resources/order-phase1/mq/order-stock-consumed.json    |   27 +
 .../src/test/resources/order-phase1/mq/recommendation-signal.json   |   25 +
 .../src/test/resources/order-phase1/mq/seckill-stock-release.json   |   13 +
 ecommerce-order/src/test/resources/order-phase1/routes.txt          |   39 +
 scripts/test-order-phase1-mysql.sh                                  |   60 ++
 80 files changed, 4055 insertions(+), 505 deletions(-)
```

## 19. Phase 2 前置条件与待确认事项

本阶段代码等待人工 Review。下一步若获授权，先在同一 Git 基线及隔离套件复跑首次、重放、结算恢复、普通/秒杀下单、事务内券和积分调用、回滚回调及 Outbox 同事务。有意改变下单同步语义或移动远程写事务需走候选 03。若要治理历史商家归属、替换售后响应或移动履约锁，需分别按原设计的候选及后续阶段评审。对于目标环境权限和全网链路，确认独立多服务环境后补充验收。 [后续阶段设计](design-07-order-deep-modules.md#10-分阶段实施与回滚)
