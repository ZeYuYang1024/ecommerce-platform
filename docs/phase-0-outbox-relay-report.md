# 候选方案 01 · 统一 Outbox Relay · Phase 0 执行报告

**2026-12-26，Phase 0 完成，等待人工 Review 和 Phase 1 实施授权。** 在当前 Maven CI 的分步命令下，测试与打包基线已建立。本地已完成七个数据库的只读核对。Phase 1 代码实施可在授权后开始，合并前须完成隔离 MySQL 的写入与竞争验收，目标环境发布前须确认时钟条件。

基线为本地 `master` 的 `33f5c6b9e09f54bea2c421a4fc26245c43f3ce0d`，与设计稿声明一致。开始时 Git 已跟踪文件无改动，`docs/architecture-review-2026-12-26.html` 和本地最新版设计稿均未跟踪。原设计稿 SHA-256 为 `b92b55f227420eaf68835c736deac9880d6b878ed0508143e3fb3f985d974a04`。本轮仅修订设计稿并增加本报告；没有修改 Java、POM、数据库结构、业务数据、topic、DTO、消费者或事务边界。 [修订后的设计](design-01-outbox-relay.md)

## 1. 代码现状与设计差异

| 核对项 | 当前代码与 Phase 0 决策 |
|---|---|
| 领取与完成更新 | `markSending` 返回 boolean，成功时把新状态和新截止时间写回传入对象。现有完成方法读取的是写回后的值。它们返回 void 并忽略影响行数。Phase 1 改为显式返回 `Optional<OutboxLease>`，完成方法返回 boolean。7 个旧 Publisher 和直接 mock 须同时适配。 |
| 发布结果 | 7 个旧 Publisher 均忽略 `syncSend` 的返回值。发送与 `markSent` 在同一 try 中，数据库失败可能落入旧的发送失败分支。Phase 1 移出成功状态 UPDATE；第 3 阶段的 RocketMQ 适配器执行严格的 `SEND_OK` 判断。 |
| 重试与清空 | `retryResetUpdate` 未给 `retry_count` 赋值，实体中的 `lastError=null` 被更新策略过滤。耗尽消息即使回到 PENDING，仍被扫描条件过滤。批量重试带 `status=2` 可复活 SENT。Phase 1 用显式 SET 清空并在公共服务验证状态白名单。 |
| Relay 装配与数据异常 | 现有自动配置提供 mapper、serializer 和 service；Relay 与 Registry 尚未实现。第 2 阶段在启用条件成立时独立验证 Registry Bean 存在并且非空，覆盖自定义 Relay 和全局懒加载。输入异常在同批耗尽后继续处理，定义、程序异常交给调度器。 |
| HTTP 契约 | 订单/支付直接管理端点已有缺字段校验，但未限制重试状态。全局处理器对参数异常返回实际 HTTP 400，对普通系统异常返回 HTTP 500 和通用文案。合法零行由现有端点返回 HTTP 200、`data=0`。monitor 是 Feign 转发链路，直接端点的状态码结论不能用于认定 monitor 的响应。 |

[OutboxServiceImpl](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxServiceImpl.java) · [OutboxAutoConfiguration](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxAutoConfiguration.java) · [GlobalExceptionHandler](../ecommerce-common/src/main/java/com/ecommerce/common/exception/GlobalExceptionHandler.java) · [订单控制器](../ecommerce-order/src/main/java/com/ecommerce/order/controller/AdminOrderController.java) · [支付控制器](../ecommerce-payment/src/main/java/com/ecommerce/payment/controller/AdminPaymentController.java) · [monitor 转发](../ecommerce-monitor/src/main/java/com/ecommerce/monitor/service/impl/ReliabilityServiceImpl.java)

### OutboxService 调用点

按 Git 跟踪的 Java 文件检索类型引用，再回溯变量名、常量和生产 payload。共有 25 个主源码文件和 20 个测试文件引用 `OutboxService`。主源码包括公共层的接口、实现、装配，以及以下 22 个业务文件。Publisher 是现有领取和完成方法的全部业务调用者，其他 API 无签名变更。mapper 仅在 common 的接口、实现和装配中出现。

| 服务 | 领取与完成 | 生产、查询或人工重试 |
|---|---|---|
| order | `OrderOutboxPublisher` | `OrderServiceImpl`（生产、查询、汇总、单条及批量重试）、`AfterSaleService`（生产及 `recordCompleted`）、`OrderFulfillmentService`、`SeckillOrderCreationService`、`CouponReleaseOutboxService`（生产） |
| payment | `PaymentOutboxPublisher` | `PaymentServiceImpl`（生产、退款去重/结果查询、查询、汇总、单条及批量重试） |
| inventory | `InventoryOutboxPublisher` | `InventoryMessageServiceImpl` |
| warehouse | `WarehouseOutboxPublisher` | `OutboundServiceImpl`、`StockServiceImpl` |
| logistics | `LogisticsOutboxPublisher` | `ShippingServiceImpl`、`OutboundShippedConsumer`、`StuckShipmentChecker` |
| merchant | `MerchantOutboxPublisher` | `MerchantServiceImpl` |
| product | `ProductOutboxPublisher` | `ProductServiceImpl`、`ReviewController` |

### Publisher 和 topic 契约

| Publisher 所属模块 | 默认批量 | 旧版未知 topic 行为 | 从生产代码确认的 topic → payload |
|---|---:|---|---|
| order | 50 | 按 `OrderInventoryMessage` 读取 | `order-created` / `order-cancelled` / `order-stock-consumed` / `after-sale-stock-release` → `OrderInventoryMessage`；`seckill-stock-release` → `SeckillStockReleaseMessage`；`coupon-release` → `CouponReleaseMessage`；`recommendation-signal` → `RecommendationSignal`；`order-refund-required` → `CompensationRefundRequest`；`after-sale-refund-requested` → `AfterSaleRefundRequest` |
| payment | 20 | 按 `OrderPaidMessage` 读取 | `order-paid` → `OrderPaidMessage`；`order-refunded` → `OrderRefundedMessage` |
| inventory | 20 | 按 `OrderInventoryMessage` 读取 | `order-stock-reserved` → `OrderInventoryMessage`；`order-paid` → `OrderPaidMessage` |
| warehouse | 50 | 显式抛异常并退避 | `outbound-shipped` → `OutboundShippedMessage`；`warehouse-stock-changed` → `WarehouseStockChangedMessage` |
| logistics | 50 | 显式抛异常并退避 | `shipping-dispatched` → `ShippingDispatchedMessage`；`order-delivered` → `OrderDeliveredMessage`；`shipping-exception` → `ShippingExceptionMessage` |
| merchant | 20 | 领取前跳过，可长期留在队头 | `merchant-approved` → `MerchantApprovedMessage`；`merchant-closed` → `MerchantClosedMessage` |
| product | 20 | 显式抛异常并退避 | `product-created` → `ProductCreatedMessage`；`product-search-sync` → `ProductSearchSyncMessage`；`review-created` → `ReviewCreatedMessage` |

合计 23 个按服务计的注册项、22 个不同的 topic 名，`order-paid` 在两个独立 Outbox 中使用。设计第 1.3 节保留了每个生产位置。未发现动态拼接 topic。订单的 `manual-refund-rejected` 直接记 SENT；cart 推荐与 seckill 下单直接调用 MQ，均不进入 Registry。7 个服务均启用调度，仓库配置均为 5000ms 固定延迟且启用各自的 Outbox。product 仍是后续 Relay 的可选迁移对象，但 Phase 1 必须同步适配它的编译调用点。 [生产位置与契约](design-01-outbox-relay.md#13-各模块-topic-清单迁移时必须显式注册不能依赖兜底)

### Maven 依赖

根 reactor 有 21 个子模块。七个发布模块均直接依赖 common 和 RocketMQ starter，common 的解析依赖树没有 RocketMQ。order 还以 test scope 依赖 inventory、payment，因此 Saga 测试需要读取它们的普通类路径。以 Maven Dependency Plugin 3.8.1 逐模块核对，实际解析为 Spring Boot 4.2.0、RocketMQ Spring 2.3.6、RocketMQ Client 5.3.2、MyBatis-Plus 3.5.18.1、Jackson Databind 3.1.8。当前没有适配器模块。未来的 `业务 → adapter → common` 是设计边界，Phase 1 无需调整生产依赖图。 [根 POM](../pom.xml) · [common POM](../ecommerce-common/pom.xml) · [order POM](../ecommerce-order/pom.xml)

## 2. 最新 Review 的风险验证

### 秒级租约与时钟

`OutboxServiceImpl` 的扫描、领取到期检查和人工重试使用 JVM 的 `LocalDateTime.now()`，领取时将 `now + 120s` 截断到秒。七库的 `next_retry_at` 均是 `DATETIME(0)`。同一候选快照的并发领取由状态、旧截止时间和重试次数保护。直接从过期 SENDING 重领时，领取者需要先满足旧截止时间已到期，因此会写入更大的截止值。单纯超时且原租约仍在行上时，完成更新目前可以成功，超时只允许竞争者来领取。

快钟会提前回收，慢钟或回拨会延迟回收。跨代 ABA 也有条件可达。例如 A 在应用时刻 0 领取、截止秒为 120、计数为 0；另一个实例在其时刻 120 批量重置过期 SENDING；发生大幅回拨后，PENDING 可以被再次人工重置到应用时刻 0。此时再领取会写回相同截止秒和计数，A 持有的凭据可误命中新 SENDING。对照当前 CAS 条件推演了这一反例，未在数据库中造数据。

保留结构时，所有同库实例须使用一致的固定偏移时区和 JDBC DATETIME 映射，时钟同步且运行中不得发生墙钟跳变，不可绕过服务强制重置有效 SENDING。单节点最大时钟误差为 S 时，正常领取到完成的总耗时预算 D 应满足 `D + 2*S + 1s < 120s`，涵盖转换、MQ、线程停顿和 DB 更新。未能约束部署时钟时，暂缓多实例启用并重新评审租约身份。CAS 无法撤销已发生的 MQ 发送，重复投递仍由现有至少一次语义承担。 [现行领取与完结代码](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxServiceImpl.java#L54) · [设计约束](design-01-outbox-relay.md#71-多实例部署与租约竞争)

### Payload 分类和启动校验

用仓库实际 `JacksonConfig`、Jackson 3.1.8 和 `AfterSaleRefundRequest` 在临时 JVM 做探针。JSON `null` 确实返回 Java null；空内容、全空白、类型错误和尾随值触发 `MismatchedInputException`；JSON 字符串 `""` 触发其子类 `InvalidFormatException`；截断 JSON 触发 `UnexpectedEndOfInputException`。合法对象能解出 DTO。第 2 阶段 reader 将 Java null、空白或绑定结果 null，以及 `StreamReadException`/`MismatchedInputException` 统一为 `INVALID_PAYLOAD`。领取后以同一租约标记耗尽、跳过发送并继续处理下一条。映射定义错误、构造器实现故障及其他程序异常传播给调度器。Registry 校验应覆盖缺失、空表、关闭和正常注册四种情形，另测覆盖默认 Relay 和全局懒加载的情形。探针验证了依赖行为，这些新 Relay 路径尚无实现。 [Jackson 配置](../ecommerce-common/src/main/java/com/ecommerce/common/config/JacksonConfig.java) · [设计第 3.3、3.5 和 3.9 节](design-01-outbox-relay.md#33-topicregistry)

### RocketMQ 同步确认

已阅读本地 Maven sources JAR 的对应版本：

| 证据 | 核实结果 |
|---|---|
| `rocketmq-spring-boot:2.3.6`，`RocketMQTemplate.java:474–487, 680–724` | 业务使用的 Object 重载使用 producer 的发送超时。同步路径在同一 try 内转换对象与调用 producer，返回原始 `SendResult`；内部异常包为 Spring `MessagingException`，入参错误可能在 try 前发生。 |
| `rocketmq-client:5.3.2`，`MQClientAPIImpl.java:831–880`、`SendStatus.java:19–23` | Broker 的 `SUCCESS`、`FLUSH_DISK_TIMEOUT`、`FLUSH_SLAVE_TIMEOUT`、`SLAVE_NOT_AVAILABLE` 分别生成四种 `SendStatus`；其他响应码抛 `MQBrokerException`。 |
| `DefaultMQProducerImpl.java:750–855`、`DefaultMQProducer.java:116–140` | 同步发送可以直接返回非 OK。默认 `retryAnotherBrokerWhenNotStoreOK=false`；即使开启，耗尽内部尝试后仍可能返回已有的非 OK 结果。producer 与 Spring 属性默认 timeout 均为 3000ms，七个仓库配置未覆盖；未验证部署注入值。 |

第 3 阶段只有非空结果且 `SendStatus.SEND_OK` 才调用 `markSent`，并检查 CAS 是否成功。非 OK、空结果和空状态视为未确认，退避重试时原消息可能已在 Broker。检查型发送故障按可重试处理，模板包住的程序异常解包后传播。中断恢复线程中断标记并结束本轮。Phase 0 没向 Broker 发消息，也没模拟 Broker 故障。

### 退避和 MyBatis-Plus 更新策略

`GlobalConfig.DbConfig` 默认 `NOT_NULL`，`TableFieldInfo#getSqlSet` 据此跳过实体 null；`LambdaUpdateWrapper#set` 单独生成显式赋值。仓库未发现覆盖 Outbox 更新策略的配置或字段注解。`markSent` 已用 wrapper 清空旧错误。 `markFailed` 传 null 时旧错误会保留，`retryResetUpdate` 的空字段同样不能清空。现有测试捕获实体并断言 null，不证明生成的 SQL 会清空列。 [实体](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxMessage.java) · [状态实现](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxServiceImpl.java#L90) · [当前测试](../ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxServiceImplTest.java#L175)

选 Java 退避。把 CAS 已核验的 `retryCount` 放入 `OutboxLease`，完成时同时比对 ID、SENDING、截止秒和旧计数，在一次 UPDATE 写入新状态、计数和时间。直接调用现行 Java 方法验证，旧计数 0/1/8/19 对应新计数 1/2/9/20、延迟 5/10/300/300 秒。MySQL 表达式也能原子更新，但要保证 `next_retry_at` 先使用自增前的计数，还要维护 SQL 与 Java 两份公式。采用 Java 可以沿用原实现，保持单次条件更新、零额外读。Phase 1 仍需用真实 MySQL 验收 SQL、JDBC 精度和影响行数。

### HTTP 行为

临时 MockMvc 探针挂载项目原有 `GlobalExceptionHandler`，实测 `IllegalArgumentException` → HTTP 400 / `code=400`，普通 `IllegalStateException` → HTTP 500 / `code=500` 与 `Internal server error`，成功零行 → HTTP 200 / `code=200,data=0`。源码还有 `ErrorResponse` 的 HTTP 状态透传分支，以及仅返回业务 Result 的 `BusinessException` 分支。探针验证处理器与 MVC 的映射；SENT/非法 status 和持久化故障的完整订单、支付端点回归留到 Phase 1。 [处理器源码](../ecommerce-common/src/main/java/com/ecommerce/common/exception/GlobalExceptionHandler.java#L21) · [已有 MVC 测试](../ecommerce-order/src/test/java/com/ecommerce/order/controller/AdminOrderControllerValidationTest.java#L140)

## 3. 数据库只读基线

使用工作区现有的 `ecommerce-mysql` 容器和七个本地业务库，逐库执行附录 SQL，7 次均正常退出。为满足实际 DDL 核对，在附录增加了 `SHOW CREATE TABLE` 和只读时区/版本查询，执行范围仅限附录。采样时间为 2026-12-26 01:38:17（UTC+08:00）。实际服务端为 MySQL 26.10.0，七个表 DDL 相同，与迁移脚本一致。PK 为 `id`；有 `idx_outbox_status_retry(status,next_retry_at)` 和 `idx_outbox_aggregate(aggregate_type,aggregate_id)`；三列时间为秒级 DATETIME，`updated_at` 由 `ON UPDATE CURRENT_TIMESTAMP` 自动更新。 `retry_count` 和 `max_retry_count` 为 NOT NULL，`last_error` 可空。 [迁移 DDL](../docs/sql/migrations/2026-05-28-transactional-outbox.sql) · [诊断 SQL](design-01-outbox-relay.md#12-附录phase-0-只读诊断-sql)

| 本地库 | topic 分布（全部为 SENT） | 诊断 #2 的样本行 / 已耗尽 | EXPLAIN |
|---|---|---:|---|
| order | after-sale-refund-requested 13，after-sale-stock-release 13，order-cancelled 278，order-created 302，recommendation-signal 24 | 0 / 0 | 状态/时间索引范围扫描，再按主键排序 |
| payment | order-paid 24，order-refunded 13 | 0 / 0 | 同上 |
| inventory | order-stock-reserved 290 | 0 / 0 | 同上 |
| warehouse | 空表 | 0 / 0 | PRIMARY 索引扫描 |
| logistics | 空表 | 0 / 0 | PRIMARY 索引扫描 |
| merchant | merchant-approved 66，merchant-closed 62 | 0 / 0 | 状态/时间索引范围扫描，再按主键排序 |
| product | product-created 17，product-search-sync 49 | 0 / 0 | 同上 |

共 1,151 条 SENT，无注册清单外 topic，也无 PENDING、SENDING 或 FAILED。本地 SQL 客户端的 MySQL 会话为 `SYSTEM/UTC`，而 Maven/JVM 所在环境是 Asia/Shanghai。附录的 `NOW()` 与应用本地墙钟相差 8 小时，可能改变有活跃行环境的到期统计和查询计划。此次没有活跃行，所以本地结果不受此差值影响；目标库诊断应先核对时间口径，并使用等价应用 cutoff 解释计划。查询计划只反映这次本地数据分布。

## 4. 测试和构建基线

Maven 4.0.0-rc-7、Java 21.0.13.1、Node 26.15.1。测试与打包按仓库 CI 拆成两次 Maven 调用，并另外记录了单次 verify 的现有失败。 [CI 工作流](../.github/workflows/ci.yml)

| 实际执行 | 结果 |
|---|---|
| 定向 Maven `test`，选择七个发布模块、gateway/monitor 与上游，筛选已有 Publisher、OutboxService、装配、异常处理、生产及管理端相关测试 | **通过**，9 个模块实际运行 335 个测试，0 failure、0 error、0 skip。现有直接 Publisher 测试仅在 order、payment、inventory，各 3 个。 |
| `mvn -B -ntp -Dstyle.color=never -fae clean verify` | **失败**。17 个模块先运行了 827 个测试，order 在 `testCompile` 报 `OrderSagaFlowContractTest` 无法解析 inventory/payment 包，order 测试未在此命令执行。日志显示上游 JAR 已被 Boot repackage 替换；实际 JAR 类位于 `BOOT-INF/classes/`，普通 `.jar.original` 则在根类路径。这与 order 的 test scope 跨模块依赖及分步命令的结果一致。 |
| `mvn -B -ntp -Dstyle.color=never -fae clean test` | **通过**，根项目与 21 子模块均成功。18 个模块合计 953 个测试，0 failure、0 error、0 skip；file、recommendation、notification 无该次 Surefire 测试。order 126 个通过，含 Saga 测试。 |
| `mvn -B -ntp -Dstyle.color=never -Dmaven.test.skip=true package` | **通过**，全 reactor 打包成功。该命令显式跳过测试编译与执行。 |
| Maven Dependency Plugin 3.8.1 `dependency:tree` | **通过**，核对 common 和 7 个发布模块。首次离线按前缀调用因本地无该插件映射失败，改用完整插件坐标后成功。 |
| admin / web 的 `npm run build` | **通过**，分别使用仓库 Vite 与 Nuxt 构建入口。 |
| `node --test ecommerce-miniprogram/tests/*.test.mjs` | **通过**，414 通过、8 跳过、0 失败。小程序产物编译未运行，仓库无 package build 脚本，README 记录 HBuilderX / 微信开发者工具流程。 |
| 购物、退款、Outbox 回放端到端演示 | **未执行**，演示流程会写入业务数据。 |

日志与探针留在本机 `/tmp/ecommerce-outbox-phase0.18Hiuq/`，主要文件为 `targeted.log`、`verify.log`、`full-test.log`、`package.log`、`dependency-tree-online.log`、`probe.log`。报告中的数据库汇总没有记录业务 ID 或 payload。

## 5. 尚未验证的风险

- 目标环境的 DDL 漂移、真实历史 topic/耗尽数据、规模下的查询计划、部署注入的 MQ timeout、JVM 及 JDBC 时区、节点实际时钟偏差和长停顿。本轮证据来自本地库、仓库配置和依赖源码。
- Phase 1 代码在隔离 MySQL 的 CAS、affected rows、显式 NULL、应用时间往返、并发重领、异常及完整 HTTP 路径。现有测试及只读 SQL 均未覆盖实际写入。
- 第 2/3 阶段的启用 fail-fast、毒消息处理、非 OK MQ 响应、可能已送达的故障重试和消费者重复投递表现；后续切换窗口和新旧轮询互斥。
- monitor 到订单/支付的 Feign 链路遇到下游 HTTP 400/500 时的外部响应。现行客户端没有在本次验证中进行带故障的端到端调用。
- 单次 Maven `clean verify` 的已有失败可独立修复；本候选方案以仓库现有分步 CI 命令作为基线。若人工 Review 将单次 verify 设为硬性门槛，须先单独处理该构建问题。

## 6. Phase 1 预计文件清单

| 范围 | 文件 |
|---|---|
| common 生产代码 | `ecommerce-common/src/main/java/com/ecommerce/common/outbox/` 下修改 `OutboxService.java`、`OutboxServiceImpl.java`；新增 `OutboxLease.java`、`OutboxPersistenceException.java`。 |
| 7 个旧发布入口 | `ecommerce-<服务>/src/main/java/com/ecommerce/<服务>/outbox/` 下的 `OrderOutboxPublisher.java`、`PaymentOutboxPublisher.java`、`InventoryOutboxPublisher.java`、`WarehouseOutboxPublisher.java`、`LogisticsOutboxPublisher.java`、`MerchantOutboxPublisher.java`、`ProductOutboxPublisher.java`。 |
| 现有测试 | common `src/test/.../outbox/OutboxServiceImplTest.java`；order、payment、inventory 各自 `src/test/.../outbox/` 的 `OrderOutboxPublisherTest.java`、`PaymentOutboxPublisherTest.java`、`InventoryOutboxPublisherTest.java`；order、payment 各自 `src/test/.../controller/` 的 `AdminOrderControllerValidationTest.java`、`AdminPaymentControllerValidationTest.java`。 |
| MySQL 验收 | 预计新增 `ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxServiceMySqlIntegrationTest.java`，复用仓库现有 DDL 与独立测试库。测试装配按已有依赖实现，确需 Maven 测试配置时限定在 common 测试范围。 |

状态白名单由 `OutboxServiceImpl` 统一负责，现有控制器和调用它的业务类可继续使用原 API。Registry、Relay、RocketMQ 适配器和发布切换都在后续阶段。

## 7. Phase 1 顺序及验收

1. 在同一变更内引入不可变租约及持久化异常，修改公共接口和 7 个 Publisher。领取写入的截止时间与返回值逐秒一致，原消息不变；只有领取成功才发送，且完成调用使用同一个 lease。旧 Publisher 的发送 try 与成功 UPDATE 分开，`markSent` 的异常不能落入 `markFailed`。
2. 实现三种完成 CAS、Java 退避及人工重试修复。隔离 MySQL 实测同快照双实例只有一个领取成功、直接过期可回收、旧/错租约或旧计数更新 0 行、耗尽可恢复且错误清空、SENT 和活动 SENDING 不被重置。验证 0/1/8/19 边界、持久化异常与程序异常。模拟时钟偏差、回拨和人工重置，验证支持边界并记录大幅回拨下的限制。
3. 补订单和支付直接 HTTP 测试。缺过滤、limit 0/101、SENT 和非法状态返回 HTTP 400 且不执行更新。合法请求返回 HTTP 200 与实际行数，零行也返回 200。持久化异常返回 HTTP 500，不暴露 SQL 细节。验证单条人工重试继续返回 1/0。
4. 复跑定向测试、全仓 clean test 和 CI 打包命令，对照 335/953 的基线及新增测试，记录所有 skip、失败和未执行项。Phase 1 验收须在真实隔离 MySQL 上完成，mock 不能替代。生产发布前补查时钟和运行配置。

**阶段判定：Phase 0 已交付，分步 CI 基线满足进入 Phase 1 评审的条件。实施尚未获授权。** 进入 Phase 1 时由人工确认秒级租约约束、分步构建基线及隔离 MySQL 验收安排。当前停在 Phase 0。
