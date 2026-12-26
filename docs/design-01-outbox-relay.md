# 候选方案 01 详细设计：统一 Outbox Relay

> 状态：Phase 0 核对与 Phase 1 验收已完成。Phase 2 已实现默认关闭的公共 Relay，等待人工 Review。见 [Phase 0 执行报告](phase-0-outbox-relay-report.md)、[Phase 1 执行报告](phase-1-outbox-relay-report.md) 和 [Phase 2 执行报告](phase-2-outbox-relay-report.md)。
>
> 范围：目标六个域 `order / payment / inventory / warehouse / logistics / merchant`，并评估同构的第七份实现 `product`\
> 基础：当前 master 工作区（commit `33f5c6b`）\
> 目标：用一个小接口把 Outbox 投递的可靠性逻辑封装为深模块，同时保持每个服务独立数据库、独立 topic 注册和显式契约。

---

## 0. 结论摘要

1. **全仓实际有 7 份 Publisher，不是 6 份。** 目标域有 6 份（order、payment、inventory、warehouse、logistics、merchant），`ecommerce-product` 还有同构的 `ProductOutboxPublisher`。设计覆盖六份，并把 product 作为可选的第七个迁移对象；不建议为它单独发明另一套方案。
2. **七个 Publisher 共用同一轮询和发送模式，主要有四处差异：** topic → payload 类型映射、batch-size 默认值、未知 topic 的行为、测试覆盖（其中 warehouse/logistics/merchant/product 没有 Publisher 单测）。
3. **核心抽象放在 `ecommerce-common`，RocketMQ 适配器放到新模块 `ecommerce-outbox-rocketmq`。** `ecommerce-common` 不引入 RocketMQ 依赖，避免污染不需要 MQ 的服务；业务服务继续只依赖自己需要的模块。
4. **每个服务仍然使用自己数据库中的 `message_outbox` 表。** Relay 是嵌入每个服务 JVM 的库，不是集中式 Outbox 服务；`OutboxService/OutboxMapper` 仍在各服务本地数据库上运行，不新增跨服务数据库访问。
5. **topic 与 payload 类型必须由业务模块显式声明。** Relay 只负责抽象机制，不知道任何业务 topic；禁止保留 `default -> OrderInventoryMessage` 这类猜测式兜底。
6. **保持至少一次（at-least-once）投递语义。** 多实例部署下用现有租约 + CAS 抢占；崩溃或租约过期会重发，重复发送由消费者幂等处理。Relay 不承诺 exactly-once。
7. **毒消息分两类处理：** 未知 topic、payload JSON 无法按声明类型反序列化属于永久失败，标记为耗尽（exhausted）并继续处理下一条；MQ 临时故障继续指数退避重试，耗尽后人工重试。
8. **同时修复现有 OutboxService 的状态更新问题：**
   - `markSent` / `markFailed` 当前返回 `void` 且忽略 `outboxMapper.update(...)` 的影响行数，Relay 无法判断自己的租约是否已被其他实例抢占；
   - 耗尽消息人工重试时 `retry_count` 与 `last_error` 实际上没有清零（MyBatis-Plus 3.5.18.1 全局默认 `FieldStrategy.NOT_NULL`，实体 null 字段不进入 SET），耗尽消息重置为 PENDING 后仍被 `retry_count < max_retry_count` 过滤掉；
   - `retryBatch` 对 `status=SENT` 的过滤条件会把已发送消息重置回 PENDING，导致重新投递；
   - 修订方案让领取返回 `Optional<OutboxLease>`，完成更新返回 `boolean`（是否真正更新到行），并统一用显式 `LambdaUpdateWrapper.set(...)` 写需要清空的字段。
9. **迁移采用服务级开关逐模块切换，且切换发布采用单轮询入口的停机/Recreate 方式，** 避免滚动发布期间旧 Publisher 实例与新 Relay 实例同时轮询同一张表；`outbox.relay.enabled=false` 时旧 Publisher 保持行为，回滚按同样方式切回。

---

## 复核结论（A/B）

本节是对原设计文档的代码级复核结果。后续章节已按此修订，不再保留与代码不符的描述。

### A. 代码现状核对表

| 检查项 | 当前实现 | 存在的问题 | 代码位置 | 是否需要修改 |
|---|---|---|---|---|
| Publisher 数量 | 目标域 6 份 + `ecommerce-product` 1 份，共 7 份 | 原设计已说明 6+1，但需在迁移范围明确 product 是可选第 7 份 | 各模块 `outbox/*OutboxPublisher.java` | 迁移时 7 份统一替换（product 可选） |
| topic → payload 映射 | order/payment/inventory 有 wildcard 默认类型；warehouse/logistics/product 显式 switch 抛异常；merchant 未知 topic `continue` | 未知 topic 会按错误类型发送、重试耗尽或永久卡队头；无启动期校验 | `OrderOutboxPublisher:43-52`、`PaymentOutboxPublisher:68-73`、`InventoryOutboxPublisher:40-42`、`MerchantOutboxPublisher:38-42`、`WarehouseOutboxPublisher:37-44`、`LogisticsOutboxPublisher:37-44`、`ProductOutboxPublisher:40-47` | 是：显式 `TopicRegistry`，禁止 wildcard 兜底 |
| 实际发布 topic 完整性 | 通过真实 `enqueue` 调用点核对：7 个服务共 23 个 topic 注册项（order 9、payment 2、inventory 2、warehouse 2、logistics 3、merchant 2、product 3） | 原设计 topic 清单基本完整；需补充 `recordCompleted("manual-refund-rejected")` 不属于发布 topic、以及 cart/seckill 直接 `RocketMQTemplate` 发送不属于 Outbox | 见第 1.3 节增强后的证据表 | 否（保持 topic 名称和 payload 契约）；注册表必须覆盖全部 23 项 |
| `loadPendingBatch` | `status IN (0,1,3) AND next_retry_at <= now AND retry_count < max_retry_count ORDER BY id LIMIT limit`；`limit` 经 `Page(1, limit, false)` | 多实例会扫到相同候选行，靠 `markSending` CAS 去重；SENDING 过期行可被回收 | `OutboxServiceImpl.java:63-76` | 否（保留租约语义；补充测试） |
| `markSending` | 以 `id + status + retry_count + next_retry_at + next_retry_at<=now + retry_count<max` 做 CAS，更新 `status=SENDING, next_retry_at=now+120s`；修改入参 message 并返回 `boolean` | CAS 条件完整，但**没有把本次实际获得的新租约时间返回给调用方**；当前通过修改入参让调用方看到新值，接口依赖该副作用 | `OutboxServiceImpl.java:79-99` | **是**：改为返回 `Optional<OutboxLease>`，不修改入参；后续完成更新全部使用 `OutboxLease` |
| `markSent` | 接收 `OutboxMessage`，返回 `void`，不检查影响行数；用 `currentLease(message)` 校验领取时写回入参的 `next_retry_at` | 租约失效时更新 0 行但调用方仍按成功处理；完成更新依赖领取时对入参的原地修改 | `OutboxServiceImpl.java:101-106`、`OutboxService.java:17` | **是**：`boolean markSent(OutboxLease lease)`，WHERE 校验 `id + status=SENDING + leaseUntil + lease.retryCount` |
| `markFailed` | 接收 `OutboxMessage`，返回 `void`，不检查影响行数；用 message 的原 `retryCount` 和领取后写回的 `nextRetryAt` 计算并更新 | 租约失效时更新 0 行无法感知；`error` 为 null 时 `lastError` 因 NOT_NULL 策略不更新；可变 message 同时保存候选和租约状态；失败计数需区分 CAS 丢失与 DB 异常 | `OutboxServiceImpl.java:108-117`、`OutboxService.java:19` | **是**：`boolean markFailed(OutboxLease lease, String error)`；从已领取的 retryCount 在 Java 计算退避和新计数；一条带租约 CAS 的 UPDATE 显式写字段 |
| `markPermanentlyFailed` | 不存在 | 无法区分永久毒消息和可重试故障；merchant 用 `continue` 处理未知 topic 导致永久 PENDING 队头；新接口必须使用 `OutboxLease` 做 CAS | `OutboxService.java`、`OutboxServiceImpl.java` | **是**：新增 `boolean markPermanentlyFailed(OutboxLease lease, String error)`，`FAILED + retry_count=max_retry_count + 错误码` |
| `retryMessage` | 返回 `update(...) == 1`；`retryResetUpdate()` 用实体设置 `status=PENDING, lastError=null, nextRetryAt=now` | MyBatis-Plus 3.5.18.1 全局 `updateStrategy=NOT_NULL`：实体 null 字段不写入 SET；`retry_count` 未赋值、`last_error` 不清理；耗尽消息重置后仍被 `retry_count < max_retry_count` 过滤 | `OutboxServiceImpl.java:135-140, 176-182`；`OutboxServiceImplTest.java:175-196` 只断言实体字段为 null | 是：显式 wrapper `.set(retryCount,0).set(lastError,null)` |
| `retryBatch` | 返回影响行数；`status=null` 时限定 PENDING/FAILED，`status=SENDING` 时限定过期 SENDING；其他 status 仅由 `applyQueryFilters` 做 `eq(status)` | ① 同样存在 null 字段不清理、retry_count 不重置；② **`status=SENT`(2) 会把已发送消息更新回 PENDING**，无任何拦截 | `OutboxServiceImpl.java:142-159, 232-248`；`AdminOrderController.java:64-75`、`AdminPaymentController.java:58-69` 未限制 status 值 | 是：修复字段重置；限制只允许 PENDING/FAILED/过期 SENDING，拒绝或忽略 SENT/非法 status |
| MyBatis-Plus null 更新策略 | MyBatis-Plus 3.5.18.1 全局 `updateStrategy = FieldStrategy.NOT_NULL`；实体为 null 的字段不进入 SET；`LambdaUpdateWrapper.set(column, null)` 会显式生成 set 片段 | 原设计的“用实体置 null 清空字段”不可行；需要用 wrapper 显式 set 或 `@TableField(updateStrategy=ALWAYS)`（不推荐改实体全局行为） | `GlobalConfig.java` 3.5.18.1 源码；`Update.java`/`LambdaUpdateWrapper.java` 源码；`OutboxServiceImpl.java:105, 176-182` | 是：状态更新统一显式 wrapper set，并加真实 SQL/集成测试断言 |
| 租约时长 vs MQ 超时 | 租约 `SEND_LEASE_SECONDS=120`；项目 `rocketmq.version=2.3.6`（依赖 `rocketmq-client 5.3.2`）；`RocketMQProperties.Producer.sendMessageTimeout=3000ms`，`DefaultMQProducer.sendMsgTimeout=3000ms`；`RocketMQTemplate.syncSend(topic, payload)` 使用 `producer.getSendMsgTimeout()`；所有服务 yml 未配置 `rocketmq.producer.send-message-timeout` 覆盖 | 120s 远大于默认 3s 单次发送超时；但若后续调大 producer timeout 超过租约，会出现租约过期并发重发 | `OutboxServiceImpl.java:20`；根 `pom.xml:46`；`RocketMQTemplate.java:474-475, 700+`；`RocketMQProperties.java`；各 `application.yml` | 否（保持 120s）；增加配置约束/文档和测试检查，防止未来修改 timeout 超过租约 |
| 旧 Publisher 调度互斥 | 7 个 Publisher 都是无条件的 `@Component` + `@Scheduled(fixedDelayString="${outbox.publisher.fixed-delay-ms:5000}")` | 无 `outbox.relay.enabled` 开关；同一服务滚动发布时旧版本 Pod 的 Publisher 与新版本 Relay 可能同时轮询同一 Outbox 表 | 各 `*OutboxPublisher.java` 的 `@Scheduled` 方法；各服务 `*Application.java` 均有 `@EnableScheduling` | 是（迁移期）：旧 Publisher 加 `@ConditionalOnProperty(prefix="outbox.relay", name="enabled", havingValue="false", matchIfMissing=true)`；切换发布使用 Recreate/停旧起新，避免混部同时轮询 |
| 每服务独立 Outbox 数据库 | 7 个服务 datasource 各自独立（`ecommerce_order`/`ecommerce_payment`/`ecommerce_inventory`/`ecommerce_warehouse`/`ecommerce_logistics`/`ecommerce_merchant`/`ecommerce_product`），`OutboxMapper` 自动配置在本地 | 符合约束；新 Relay 必须继续使用本地 `OutboxService`，不得共享数据源 | 各服务 `application.yml`；`OutboxAutoConfiguration.java:14-36` | 否（保持约束） |
| 公共模块依赖 | `ecommerce-common/pom.xml` 无 RocketMQ 依赖；`OutboxAutoConfiguration` 注册在 `AutoConfiguration.imports` | 新 Relay 核心不得引入 RocketMQ；适配器放新模块 | `ecommerce-common/pom.xml`；`META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` | 是（新增 `ecommerce-outbox-rocketmq`），common 保持无 RocketMQ |
| 消息序列化兼容性 | 生产者用 `OutboxPayloadSerializer`（注入 `JsonMapper` bean，`JacksonConfig` 配置 Long→String、日期格式）；DTO 的 `LocalDateTime` 均有匹配的 `@JsonFormat("yyyy-MM-dd HH:mm:ss")`（`OrderPaidMessage`/`OrderRefundedMessage`/`OrderDeliveredMessage`/`OutboundShippedMessage`/`ShippingDispatchedMessage`/`ShippingExceptionMessage`/`WarehouseStockChangedMessage`）；record DTO 已存在（`AfterSaleRefundRequest`/`CompensationRefundRequest`/`MerchantClosedMessage`/`RecommendationSignal`） | 未发现字段不兼容；`PaymentServiceImpl` 另有 `REFUND_MAPPER = JsonMapper.builder().build()` 仅 `readTree` 读取手动退款结果，与 Relay 无关；Relay 必须复用同一个 `JsonMapper` 且继续“反序列化成对象再交给 RocketMQ 模板”，不能改发原始字符串 | `JacksonConfig.java`、`OutboxAutoConfiguration.java`、各 DTO、`PaymentServiceImpl.java:50, 347-349`、`JacksonConfigTest.java` | 否（保持契约）；新增每个 topic 的序列化往返/黄金 JSON 测试 |
| 消费者幂等基础 | 库存有 `inventory_event_log` + `inventory_order_lock`；订单用条件状态迁移和发货占用；支付用 Outbox 查询去重；会员用业务锁/bizKey；物流 `OutboundShippedConsumer` 检查状态 | 至少一次投递下重复消费仍可能发生；`warehouse-stock-changed` 当前无消费者（候选 06 处理，不动） | 各消费者实现（见 7.2 节） | 否（本次不重构消费者，遵循约束 7） |

### B. 原设计问题清单

#### B.1 已确认的问题（必须修订）

1. **`markSent` / `markFailed` 返回 `void` 且忽略影响行数**：原设计 `DefaultOutboxRelay` 在 `markSent(message)` 后直接 `sent++`，当租约过期被其他实例抢占、更新影响 0 行时，Relay 会错误认为发送成功。修订：三种完成更新返回 `boolean`（`update(...) == 1`），Relay 仅在返回 true 时增加对应成功/失败计数；返回 false 计入 `leaseLost`。
2. **状态更新数据库异常时的计数错误**：原设计 `markPermanent`/`markRetryableFailure` 辅助方法捕获 DB 异常后仍由外层 `permanentlyFailed++` / `retryableFailed++`，与“更新是否真正成功”不一致。修订：辅助方法返回更新结果（`UPDATED`/`LEASE_LOST`/`ERROR`），Relay 只在 `UPDATED` 时增加分类计数，DB 异常计入 `stateUpdateErrors`，不增加成功/失败分类计数。
3. **`markSending` 数据库异常路径未明确**：当前 `markSending` 抛异常会中断旧 Publisher 循环；Relay 中 `markSending` 异常向上抛出（本轮不返回汇总结果），由 `OutboxRelayScheduler` 捕获并记录，下一轮重新加载。
4. **`retryBatch` 可以把 SENT 消息复活为 PENDING**：`retryBatch` 在 `status=2 (SENT)` 时只加上 `eq(status,2)`，随后更新为 PENDING、`next_retry_at=now`，导致已发送消息被重新投递。修订：只接受 `status` 为 null、PENDING、FAILED 或过期 SENDING；其他值拒绝/不更新，并补测试。
5. **人工重试字段重置缺陷的范围比原设计描述更大**：除 `retry_count`/`last_error` 外，`markSent` 虽通过 wrapper 清空 `last_error`，但 `markFailed` 在 `error == null` 时实体 null 不会清空旧错误；修订统一状态更新使用显式 `LambdaUpdateWrapper.set(...)` 并检查影响行数。（原设计已指出 retry 的 null 字段问题，这里补充完整范围与代码级验证：MyBatis-Plus 3.5.18.1 `GlobalConfig.updateStrategy=NOT_NULL`，`LambdaUpdateWrapper.set(null)` 可以显式 SET NULL，因此不能依赖实体 null。）
6. **迁移互斥在滚动发布期间不成立**：原设计只给旧 Publisher 加条件注解并依赖 `outbox.relay.enabled` 开关，但 Spring `@ConditionalOnProperty` 只在启动时求值；滚动发布过程中旧版本 Pod 仍运行旧 Publisher，新版本 Pod 运行 Relay，会出现旧/新同时轮询同一 Outbox 表（虽然有 CAS 保护，但不满足“不能同时轮询”的要求）。修订：明确每个服务切换使用单实例/停止旧 Pod 后再启动新 Pod（Recreate 或 scale to 0 → deploy → scale up），回滚同理；如业务要求零停机，需另行设计共享轮询锁（本次不引入额外 DB 表/基础设施）。
7. **原设计错误计数与 `RelayRunResult` 字段不足**：缺少 `leaseLost`、`stateUpdateErrors` 等结果字段，无法区分“CAS 抢占失败”“发送后状态更新租约丢失”“数据库异常”。修订扩展 `RelayRunResult` 并给出计数不变量。
8. **原设计 `markSending` 后未明确 `markFailed`/`markSent` 返回语义**：已纳入上述修订；`OutboxService` 接口签名修改会影响旧 Publisher（返回值和参数发生不兼容变更，7 个旧 Publisher 和对应 mock 必须同步适配），需在 Phase 1 单独完成并跑全部模块测试。
9. **原设计 topic 清单需要更明确的来源与边界**：核对真实 `enqueue` 调用点后确认 7 个服务共 23 个 topic；`AfterSaleService.recordCompleted("manual-refund", ..., "manual-refund-rejected", ...)` 写入 SENT 行，不参与 Relay，不需要注册；`ecommerce-cart` 的 `CartRecommendationPublisher` 与 `ecommerce-seckill` 的 `RocketMQTemplate.syncSend("seckill-order", ...)` 是直接发送，不经 Outbox，不在本次范围。修订第 1.3 节补充证据与方法。
10. **租约标识没有在接口层闭环传递**：`markSending` 成功后数据库 `next_retry_at` 已是新租约，但现有实现在领取成功时把新租约写回 `OutboxMessage`；修订明确把新租约作为返回值传给 `markSent`/`markFailed`/`markPermanentlyFailed`。修订：引入不可变 `OutboxLease(messageId, leaseUntil, retryCount)`；`markSending` 返回 `Optional<OutboxLease>`，所有完成更新只接收该 `OutboxLease`，WHERE 校验 `id + status=SENDING + next_retry_at=leaseUntil + retry_count=lease.retryCount`。
11. **异常分类过宽**：原设计及旧 Publisher 多处 `catch (RuntimeException)`，会把 JSON 解析失败、MQ 发送失败、数据库持久化失败和程序内部异常混在一起。修订：定义 `InvalidOutboxPayloadException`、`OutboxSendException`、`OutboxPermanentSendException`、`OutboxPersistenceException` 四个边界异常；Relay 只按类型捕获并分类，其他 `RuntimeException` 作为程序 Bug 向上抛；调度器仅在顶层兜底并区分记录。
12. **自动配置示例 import 与实际 Spring Boot 版本不一致**：`OutboxRelayAutoConfiguration` 与 `RocketMQOutboxAutoConfiguration` 中使用了 `@ConditionalOnExpression` 却保留无用 `ConditionalOnProperty` import，且原 `OutboxPayloadReader` 使用泛型 SAM 方法无法用普通 lambda 可靠实现。修订：按 Spring Boot 4.2.0 核对包路径，补齐 `ConditionalOnExpression` import、删除无用 import，`OutboxPayloadReader` 改为非泛型 `Object read(String, Class<?>)`。
13. **管理端 retryBatch 错误契约不完整**：原设计只说明“拒绝非法状态”，未明确 Controller 返回码、SENT 状态处理、持久化失败和 0 行结果。修订：`retryBatch` 只接受 `null/PENDING/FAILED/过期 SENDING`，`SENT`/非法状态抛 `IllegalArgumentException`，经 `GlobalExceptionHandler` 返回 400；合法无匹配行返回 200 data=0；持久化异常返回 500 且不部分更新；在公共服务增加状态白名单，补充现有 Controller 的 HTTP 测试。

#### B.2 潜在风险（需验证/监控，不改变方向）

- **租约过期重发**：RocketMQ 默认 `sendMsgTimeout=3000ms`、`rocketmq.producer.send-message-timeout` 未覆盖，120s 租约足够；但未来若调大超时或网络/GC 停顿超过 120s，会发生并发重复发送。至少一次语义下可接受，消费者幂等必须保留；建议增加启动/配置测试或文档约束（发送超时 < 租约/2）。
- **MQ 成功后 `markSent` 返回 false 或抛 DB 异常**：消息会按租约到期重发；这是至少一次的正常代价，不应把它标为发送失败，也不应立即重试。
- **反序列化宽松性**：Jackson 对缺失字段默认可能填充 null 而非报错；Relay 只负责“能按声明的类反序列化”，语义完整性仍由消费者/契约测试保证，不新增业务校验。
- **MQ 发送边界**：只有非空结果且状态为 `SEND_OK` 才能进入完成更新；其余确认结果走可重试路径。包装的程序异常以及中断按第 3.4 节处理。
- **多实例扫描竞争**：`loadPendingBatch` 未用 `SKIP LOCKED`，多个实例会读到相同候选行，靠 CAS 抢占；当前规模可接受，后续消息量增大再评估 `SKIP LOCKED`/分区，本次不引入。
- **`warehouse-stock-changed` 无消费者**：Relay 仍会可靠投递该 topic，但不顺手处理其消费问题（候选 06）；需在迁移验收中确认不影响现有行为。
- **消费者幂等与顺序**：Relay 保持逐条顺序处理，但多实例间无全局顺序；消费者不得依赖跨实例顺序。

#### B.3 设计不完整（原设计需要补全）

- 租约标识在 `markSending` → 发送 → `markSent`/`markFailed`/`markPermanentlyFailed` 全链路的传递（`OutboxLease`）与 CAS WHERE 语义；
- 状态更新的影响行数语义、返回值、失败结果分类与计数不变量；
- 永久失败/可重试失败的代码级分类与 `last_error` 稳定错误码（建议 `UNKNOWN_TOPIC:` / `INVALID_PAYLOAD:` / `PERMANENT_SEND_FAILURE:` / `RETRYABLE_SEND_FAILURE:`，不新增数据库列）；
- 多实例滚动切换期间的单轮询保证方式；
- `retryBatch` 的 status 白名单与安全管理端重试；
- 每个服务的 topic 证据（从 `enqueue` 调用点反查）、`recordCompleted` 与直接 MQ 发送的边界；
- 异常分类边界（JSON 解析、MQ 发送、数据库持久化、程序内部异常）与各层 catch 范围；
- 真实 SQL 集成测试（验证 MyBatis-Plus null 更新策略、CAS 影响行数、租约 WHERE、retry 后耗尽行重新可拉取）。

#### B.4 无需修改的部分

- 每个服务独立数据库、独立 `message_outbox`、独立 `OutboxService`/`Mapper` 的设计约束（已核对 7 个服务 datasource，均独立）；
- `OutboxService.enqueue`、`recordCompleted`、`queryMessages`、`summarize` 的既有语义；
- 现有 topic 名称、payload DTO 与 JSON 结构、消费者实现及业务事务边界；
- `OutboxAutoConfiguration` 的 `outbox.enabled=true` + MyBatis 条件装配，以及 `ecommerce-common` 不依赖 RocketMQ 的边界；
- 120 秒租约与当前 RocketMQ 默认 3 秒发送超时的组合（保留；补充约束与测试）。

---

## 最终修订说明（租约闭环 / 异常分类 / 自动配置 / 管理端重试）

本轮在不改变整体架构方向的前提下，完成以下四项修订：

1. **租约身份闭环**：新增不可变 `OutboxLease(Long messageId, LocalDateTime leaseUntil, int retryCount)`；`OutboxService.markSending(OutboxMessage)` 返回 `Optional<OutboxLease>`，成功时返回实际写入的租约，CAS 失败返回空；`markSent(OutboxLease)`、`markFailed(OutboxLease, String)`、`markPermanentlyFailed(OutboxLease, String)` 的 WHERE 全部校验 `id + status=SENDING + next_retry_at=leaseUntil + retry_count=lease.retryCount`；`DefaultOutboxRelay` 只保存和使用该租约，不再依赖旧 `OutboxMessage` 的 `nextRetryAt` 或副作用修改。满足第 7.1 节时钟约束时，旧实例在租约被重领后更新 0 行。
2. **精确异常分类**：新增 `InvalidOutboxPayloadException`（JSON 解析/类型绑定）、`OutboxSendException`（MQ 可重试）、`OutboxPermanentSendException`（MQ 永久，继承 `OutboxSendException`）、`OutboxPersistenceException`（数据库持久化边界）；Relay 只捕获这些具体类型并映射到永久失败/可重试失败/`stateUpdateErrors`，其他 `RuntimeException` 作为程序 Bug 原样抛出，由调度器顶层记录为 unexpected failure，不再统一归为数据库异常或毒消息。`OutboxServiceImpl` 仅把 `DataAccessException`/`PersistenceException` 包装为 `OutboxPersistenceException`。
3. **自动配置与接口可编译性**：按项目 Spring Boot 4.2.0 核对包路径与注解；两个自动配置类补齐 `ConditionalOnExpression` import、删除无用的 `ConditionalOnProperty` import；`OutboxPayloadReader` 改为非泛型 `Object read(String, Class<?>)`，使 Spring lambda 实现与测试 fake 可编译。
4. **管理端重试契约**：`retryBatch` 明确状态白名单（`null/PENDING/FAILED/过期 SENDING`），`SENT(2)` 与其他非法状态抛 `IllegalArgumentException`，经现有 `GlobalExceptionHandler` 返回 HTTP 400；合法无匹配行返回 200 data=0；数据库持久化异常返回 500 且单条 UPDATE 不产生部分更新；白名单校验由公共服务负责，订单和支付补充直接 HTTP 端点的测试。

**原设计与修订设计差异摘要：**

| 关注点 | 修订前 | 修订后 |
|---|---|---|
| 领取结果 | `boolean markSending(OutboxMessage)`，修改入参 message 的 nextRetryAt | `Optional<OutboxLease> markSending(OutboxMessage)`；成功返回 ID、写入的截止时间和领取时重试计数；失败返回 `Optional.empty()` |
| 完成更新 | `markSent(OutboxMessage)` / `markFailed(OutboxMessage, String)`，读取领取时写回入参的 nextRetryAt | `markSent(OutboxLease)` / `markFailed(OutboxLease, String)`；WHERE 校验 `id + SENDING + leaseUntil + retryCount` |
| 永久失败 | `markPermanentlyFailed(OutboxMessage, String)` | `markPermanentlyFailed(OutboxLease, String)` |
| Relay 执行 | `boolean` 判断 + 旧 `message` 完成更新 | `Optional<OutboxLease>` 领取 + `OutboxLease` 完成更新；计数不变量不变 |
| 异常处理 | 多处 `catch (RuntimeException)` 归类为 JSON/MQ/DB | 4 类边界异常 + 程序 Bug 透传；调度器顶层兜底并区分日志 |
| Payload 读取接口 | 方法级泛型 `<T> T read(...)`（lambda 实现不可靠） | 非泛型 `Object read(String, Class<?>)` |
| 自动配置 import | 使用 `ConditionalOnExpression` 但 import 无用 `ConditionalOnProperty`；未核对 Boot 4.2 包路径 | 按 Spring Boot 4.2.0 验证包路径，补齐 `ConditionalOnExpression`，删除无用 import |
| retryBatch 错误 | 只描述“拒绝非法状态” | 明确 400/200/500 契约、SENT 拒绝、0 行语义、控制器校验与测试 |

---

## 1. 七个 Publisher 的代码现状

### 1.1 逐文件对照

| 模块 | 类 / 方法 | 调度与批量 | topic → payload 映射 | 未知 topic 行为 | 反序列化/发送失败行为 | 测试覆盖 |
|---|---|---|---|---|---|---|
| order | `OrderOutboxPublisher.publishPending` | `@Scheduled(fixedDelayString="${outbox.publisher.fixed-delay-ms:5000}")`；`batchSize` 默认 **50**，yml 也是 50 | 6 分支 `switch`：`RecommendationSignal`、`AfterSaleRefundRequest`、`CompensationRefundRequest`、`CouponReleaseMessage`、`SeckillStockReleaseMessage`；**`default -> OrderInventoryMessage.class`** | 落到默认分支，按 `OrderInventoryMessage` 反序列化 | `catch (RuntimeException)` → `log.warn` + `markFailed` | 有 `OrderOutboxPublisherTest`（3 个测试，含默认分支） |
| payment | `PaymentOutboxPublisher.publishPendingMessages` | `fixed-delay-ms:5000`；`batchSize` 默认 **20**，yml 20；额外有一个包级 3 参数构造器，硬编码 20（测试用），4 参数构造器标 `@Autowired` | `deserializePayload`：`"order-refunded"` → `OrderRefundedMessage`，**其余全部 → `OrderPaidMessage`** | 静默按 `OrderPaidMessage` 反序列化 | 同上；`catch (RuntimeException)` → `markFailed` | 有 `PaymentOutboxPublisherTest`（3 个测试） |
| inventory | `InventoryOutboxPublisher.publishPendingMessages` | `fixed-delay-ms:5000`；`batchSize` 默认 **20**，yml 20 | 三元表达式：`OrderInventoryMessage.RESERVED_TOPIC` → `OrderInventoryMessage`，**其余 → `OrderPaidMessage`** | 静默按 `OrderPaidMessage` 反序列化 | 同上；`markFailed` | 有 `InventoryOutboxPublisherTest`（2 个测试） |
| warehouse | `WarehouseOutboxPublisher.publishPending` | `fixed-delay-ms:5000`；`batchSize` 默认 **50**，yml 50 | 显式 `switch`：`outbound-shipped`、`warehouse-stock-changed` | 抛 `IllegalStateException("Unknown warehouse topic: ...")`，进入 catch 后 `markFailed`（可重试直到耗尽） | 同上；`markFailed` | **无** Publisher 单测 |
| logistics | `LogisticsOutboxPublisher.publishPending` | `fixed-delay-ms:5000`；`batchSize` 默认 **50**，yml 50 | 显式 `switch`：`shipping-dispatched`、`order-delivered`、`shipping-exception` | 抛 `IllegalStateException("Unknown logistics topic: ...")`，进入 catch 后 `markFailed` | 同上；`markFailed` | **无** Publisher 单测 |
| merchant | `MerchantOutboxPublisher.publishPendingMessages` | `fixed-delay-ms:5000`；`batchSize` 默认 **20**，yml 20 | 显式 `switch`：`merchant-approved`、`merchant-closed` | `default -> null`，随后 **`if (type == null || !markSending(message)) continue;`**：不标记 SENDING，也不标记 FAILED，直接跳过 | 已知 topic 的异常同上；未知 topic 永远留在 PENDING 并被每轮按 id 顺序优先取出 | **无** Publisher 单测 |
| product（第七份，范围外） | `ProductOutboxPublisher.publishPendingMessages` | `fixed-delay-ms:5000`；`batchSize` 默认 **20**，yml 20 | 显式 `switch`：`product-search-sync`、`review-created`、`product-created` | 抛 `IllegalStateException("Unknown product outbox topic ...")`，进入 catch 后 `markFailed` | 同上；`markFailed` | **无** Publisher 单测 |

### 1.2 七份实现的共同点

- 都是 `@Slf4j @Component`，注入 `OutboxService`、`RocketMQTemplate`、`JsonMapper`、`batchSize`。
- 都调用同一套 `OutboxService`：
  - `loadPendingBatch(batchSize)`：查询 `status IN (PENDING, FAILED, SENDING) AND next_retry_at <= now AND retry_count < max_retry_count`，按 id 升序；
  - `markSending(message)`：以 `id + status + retry_count + next_retry_at` 做 CAS，写入 SENDING 并把 `next_retry_at` 设为 120 秒租约；
  - `markSent(message)` / `markFailed(message, error)`：都以当前租约（status=SENDING + next_retry_at）作为更新条件；
  - `markFailed` 递增 `retry_count`，按 `5s * 2^(n-1)` 设置下次重试时间，最多 300s 间隔；达到 `max_retry_count`（默认 20）后不再被 `loadPendingBatch` 拉到。
- 都是逐个消息顺序处理；单条失败不会中断当前批次（因为 `try/catch` 包在循环体内）。
- 都通过 `rocketMQTemplate.syncSend(topic, payload)` 发送已经反序列化后的对象（不是发送原始 `payloadJson`；RocketMQ 模板会再次序列化）。
- 所有 7 个启用 Outbox 的服务都有 `@EnableScheduling`、RocketMQ starter 和 `outbox.enabled: true`；`ecommerce-common` 自身**没有** RocketMQ 依赖。

### 1.3 各模块 topic 清单（迁移时必须显式注册，不能依赖兜底）

| 服务 | topic | payload 类型 | 生产位置（主要） |
|---|---|---|---|
| order | `order-created` | `OrderInventoryMessage` | `OrderServiceImpl:220`、`SeckillOrderCreationService:76` |
| order | `order-cancelled` | `OrderInventoryMessage` | `OrderServiceImpl:464` |
| order | `order-stock-consumed` | `OrderInventoryMessage` | `OrderFulfillmentService:56` |
| order | `after-sale-stock-release` | `OrderInventoryMessage` | `AfterSaleService:294` |
| order | `seckill-stock-release` | `SeckillStockReleaseMessage` | `OrderServiceImpl:467` |
| order | `coupon-release` | `CouponReleaseMessage` | `OrderServiceImpl:471`、`CouponReleaseOutboxService:20` |
| order | `recommendation-signal` | `RecommendationSignal` | `OrderServiceImpl:610` |
| order | `order-refund-required` | `CompensationRefundRequest` | `OrderServiceImpl:648, 661` |
| order | `after-sale-refund-requested` | `AfterSaleRefundRequest` | `AfterSaleService:132, 173` |
| payment | `order-paid` | `OrderPaidMessage` | `PaymentServiceImpl:109` |
| payment | `order-refunded` | `OrderRefundedMessage` | `PaymentServiceImpl:249, 277, 284` |
| inventory | `order-stock-reserved` | `OrderInventoryMessage` | `InventoryMessageServiceImpl:62` |
| inventory | `order-paid` | `OrderPaidMessage` | `InventoryMessageServiceImpl:138`（库存不足补偿消息） |
| warehouse | `outbound-shipped` | `OutboundShippedMessage` | `OutboundServiceImpl:172` |
| warehouse | `warehouse-stock-changed` | `WarehouseStockChangedMessage` | `warehouse/StockServiceImpl:210` |
| logistics | `shipping-dispatched` | `ShippingDispatchedMessage` | `ShippingServiceImpl:190`、`OutboundShippedConsumer:77` |
| logistics | `order-delivered` | `OrderDeliveredMessage` | `ShippingServiceImpl:814` |
| logistics | `shipping-exception` | `ShippingExceptionMessage` | `ShippingServiceImpl:838`、`StuckShipmentChecker:49` |
| merchant | `merchant-approved` | `MerchantApprovedMessage` | `MerchantServiceImpl:171` |
| merchant | `merchant-closed` | `MerchantClosedMessage` | `MerchantServiceImpl:174` |
| product（可选） | `product-created` | `ProductCreatedMessage` | `ProductServiceImpl:348, 406` |
| product（可选） | `product-search-sync` | `ProductSearchSyncMessage` | `ProductServiceImpl:586` |
| product（可选） | `review-created` | `ReviewCreatedMessage` | `ReviewController:85` |

> 注：`OutboxMessage` 表中可能还存在 `recordCompleted` 写入的 SENT 行（如 `manual-refund-rejected`），它们不会被 `loadPendingBatch` 加载，不需要注册到 Relay；迁移时不要把它们误判成未知 topic。

**Topic 清单核对方法（不依赖人工清单）：**

- 对全仓 `src/main` 执行 `grep -rn "\.enqueue(\|\.recordCompleted("` 并逐条回溯 payload 构造类型，得到 7 个服务 23 个发布 topic 注册项（order 9、payment 2、inventory 2、warehouse 2、logistics 3、merchant 2、product 3）；没有发现动态拼接 topic 的调用点，也没有发现未被上表覆盖的 `enqueue`。
- `AfterSaleService.requestManualRefund` 的 `outbox.recordCompleted("manual-refund", key, "manual-refund-rejected", ...)` 直接插入 `status=SENT` 行，不会被 `loadPendingBatch` 读取，因此不属于 Relay 发布 topic，不应注册到 `TopicRegistry`。
- `ecommerce-cart` 的 `CartRecommendationPublisher`（`recommendation-signal`）与 `ecommerce-seckill` 的 `SeckillServiceImpl`（`seckill-order`）通过 `RocketMQTemplate` 直接发送，不经过 Outbox，也不在本候选方案范围；不要把这两个 topic 加入某个服务的 Outbox `TopicRegistry`。
- 各服务独立 DB 中的 `message_outbox` 表已有历史数据；Phase 0 必须按附录 SQL 逐库核对是否存在上表之外的 topic，若有遗留数据，先确认归属再决定补注册表或人工处理。

### 1.4 现有 OutboxService 中与 Relay 直接相关的既有问题

1. **`retryMessage` / `retryBatch` 不会真正重置重试计数和错误信息。**\
   `OutboxServiceImpl.retryResetUpdate()` 用 `OutboxMessage` 实体设置 `status=PENDING`、`lastError=null`、`nextRetryAt=now`，没有设置 `retryCount`。已核对项目使用的 MyBatis-Plus 3.5.18.1：`GlobalConfig.DbConfig.updateStrategy` 默认是 `FieldStrategy.NOT_NULL`，实体值为 null 的字段不会进入 UPDATE 的 SET 子句；因此 `retry_count` 保持原值、`last_error` 保持旧值（`LambdaUpdateWrapper.set(column, null)` 则是显式 SET，见下文 `markSent`）。`OutboxServiceImplTest` 只断言传入的实体字段为 null，没有验证实际 SQL。结果是：已耗尽的 FAILED 消息被人工重置为 PENDING 后，`retry_count` 仍是 `max_retry_count`，下次 `loadPendingBatch` 的 `retry_count < max_retry_count` 会把它过滤掉，永远不再发送。Relay 必须把这里修好。
2. **`markFailed` 没有区分“永久失败的毒消息”和“可重试的 MQ 故障”。**\
   未知 topic/坏 JSON 会走普通重试，占用 20 次退避；merchant 则直接跳过且永不处理。Relay 需要增加永久失败标记路径。
3. **`markSent` / `markFailed` 返回 `void` 并忽略更新影响行数。**\
   `OutboxServiceImpl.java:101-117` 调用 `outboxMapper.update(...)` 后不检查返回值；如果租约已被其他实例抢占，数据库更新 0 行，旧实例仍会认为完成成功。Relay 必须把这两个方法（以及新增的永久失败方法）改为返回 `boolean`，仅在 `update(...) == 1` 时推进对应计数；0 行计入 `leaseLost`，数据库异常计入 `stateUpdateErrors`，不增加成功或失败计数。
4. **`markSent` 抛异常时可能被旧 Publisher 外层 `catch` 误标为 `markFailed`。**\
   现有 Publisher 把 `syncSend`、`markSent` 都放在同一个 `try` 里；如果消息已经发出但更新数据库失败，catch 会调用 `markFailed`。Relay 必须把发送和状态更新分开处理：发送成功后 `markSent` 的 DB 异常只记录 `stateUpdateErrors`，不调用 `markFailed`，等租约到期重发（至少一次）。
5. **`retryBatch` 可以把 SENT 消息复活为 PENDING。**\
   `OutboxServiceImpl.java:142-159` 中，`query.status == SENT` 时不会进入任何状态限制分支，`applyQueryFilters` 只加 `.eq(status, 2)`，随后统一更新为 `PENDING`、`next_retry_at=now`；`AdminOrderController`/`AdminPaymentController` 也未限制 `status` 值。修订：`retryBatch` 只允许 `status` 为 null（限定 PENDING/FAILED）、PENDING、FAILED、过期 SENDING；SENT 或未知值直接拒绝（抛 `IllegalArgumentException`，`retryMessage` 继续保持只允许 PENDING/FAILED）。
6. **`markSending` 的 CAS 与租约行为本身可靠，但异常语义需在 Relay 中明确。**\
   `markSending` 已返回 `update(...) == 1`，更新条件覆盖 `id/status/retry_count/next_retry_at<=now/retry_count<max`；如果数据库异常则向上抛。Relay 对 `markSending` 异常不吞掉、不计数，交由调度器捕获并下一轮重试；`markSending` 返回 false 说明其他实例已抢占或状态变化，计入 `skipped`。
7. **状态更新字段的 null 清理方式需要统一。**\
   实体更新受 `NOT_NULL` 限制，而 `LambdaUpdateWrapper.set(..., null)` 可以显式写入 NULL（`markSent` 已使用该方式清空 `last_error`）。修订后 `markFailed`、`markPermanentlyFailed`、`retryMessage`、`retryBatch` 统一使用显式 wrapper SET（或至少对可空字段使用 wrapper），并通过真实 SQL 集成测试验证 `retry_count=0`、`last_error=NULL` 实际生效。

---

## 2. 哪些代码可以抽象，哪些必须留在业务模块

### 2.1 抽象进公共层（Relay 深模块）

| 职责 | 说明 | 归属 |
|---|---|---|
| 调度驱动 | 按 `outbox.publisher.fixed-delay-ms` 周期调用 `OutboxRelay.runOnce()`，捕获异常防止调度线程终止 | `ecommerce-common`（`OutboxRelayScheduler`） |
| 批次加载 | 调用本地 `OutboxService.loadPendingBatch(batchSize)` | `DefaultOutboxRelay` |
| 租约抢占 | 调用 `OutboxService.markSending(message)`，失败则跳过，不发送 | `DefaultOutboxRelay` |
| topic 查找 | 通过 `TopicRegistry` 查 `TopicDescriptor`；查不到按永久失败处理 | `DefaultOutboxRelay` + 公共 `TopicRegistry` |
| JSON 反序列化 | 按描述符中的 payload 类型读取 `payloadJson`，失败按永久失败处理 | `OutboxPayloadReader` 实现 |
| 失败分类 | 未知 topic / 坏 JSON / 显式永久发送异常 → 永久失败；其他运行时异常 → 可重试失败 | `DefaultOutboxRelay` + `OutboxPermanentSendException` |
| 发送与状态流转 | 调 `OutboxTransport.send`；成功后 `markSent`，可重试失败 `markFailed`，永久失败 `markPermanentlyFailed` | `DefaultOutboxRelay` |
| RocketMQ 发送细节 | `rocketMQTemplate.syncSend(topic, payload)`，不暴露 RocketMQ 类型给 common | 新模块 `ecommerce-outbox-rocketmq` |
| 运行结果与日志 | 返回计数结果；日志只带 messageId/topic/aggregate，不打印 payload 内容（避免收货人、金额等敏感信息） | `DefaultOutboxRelay` / `RelayRunResult` |
| 管理端重试修复 | 重置 `retry_count=0`、`last_error=NULL`，使耗尽消息可再次投递 | `OutboxServiceImpl` |
| Outbox 持久化/租约 SQL | 仍由 `OutboxService` + `OutboxMapper` 操作本地数据库 | `ecommerce-common`（现有） |

### 2.2 必须留在业务模块

| 职责 | 为什么不能抽象 | 形态 |
|---|---|---|
| 本服务发布哪些 topic、每个 topic 的 payload 类型 | 这是业务契约知识；写错类型会静默改变消息结构，必须由业务代码显式声明并可审查 | 服务内 `TopicRegistry` bean（`OutboxTopicsConfiguration`） |
| 消息 DTO 的字段与序列化语义 | 字段属于发布方契约；后续候选 08 会按发布方拆分契约模块 | 现有各消息类 / 未来 `-api` 模块 |
| `aggregateType`、`aggregateId`、topic 在业务动作中的选择 | 表示业务语义（如 `order` / 订单号 / `order-cancelled`），Relay 无法推断 | 现有 `OutboxService.enqueue(...)` 调用点 |
| 发送消息的触发条件与事务边界 | 必须和业务数据写入处于同一本地事务；不同业务有不同事务 | 现有各服务业务方法 |
| 消费者幂等与补偿逻辑 | 至少一次投递下由消费者保证重复安全；每个域的业务幂等规则不同 | 各服务消费者（库存事件日志、订单条件迁移、会员业务键等） |
| RocketMQ 生产者配置（name-server、producer group、超时） | 属于部署环境配置 | 各服务 `application.yml` |
| 每个服务的批量大小与调度周期 | 现有值不同（20 / 50），保持服务级可配置 | 各服务 `application.yml` 的 `outbox.publisher.*` |
| Outbox 管理端 HTTP 路径和响应字段 | 当前订单/支付已有对外接口；本轮保持兼容，不破坏前端和监控 | 各服务现有 controller |
| 业务层对 Outbox 的查询（如手工退款状态） | 属于候选 04 的清理范围，不混入本次 Relay 改造 | 保持现有 `OutboxService.queryMessages` 等 |

### 2.3 明确不做的事

- 不把 Outbox 表集中到公共数据库；不引入独立的 Relay 微服务；不跨服务读取/写入他人的 Outbox。
- 不把 topic 映射做成全仓统一常量表（不同服务可以有同名 topic，例如 `order-paid` 被 payment 生产、被 inventory 用于补偿；服务本地注册表保持隔离）。
- 不在本次顺手重构 Outbox 管理端接口重复（订单/支付/监控），只保留兼容；如需要可另开小任务。
- 不改变 `OutboxService.enqueue(...)`、`queryMessages(...)`、`recordCompleted(...)` 的调用约定。
- 不引入 exactly-once 或新的分布式事务协议。

---

## 3. 接口定义

### 3.1 包结构

```text
ecommerce-common/src/main/java/com/ecommerce/common/outbox/
├── OutboxMessage.java                 (现有)
├── OutboxMapper.java                  (现有)
├── OutboxService.java                 (现有，增加 markPermanentlyFailed；修复 retry)
├── OutboxServiceImpl.java             (现有，增加实现与修复)
├── OutboxStatus.java                  (现有)
├── OutboxQuery.java                   (现有)
├── OutboxSummary.java                 (现有)
├── OutboxPayloadSerializer.java       (现有)
├── OutboxAutoConfiguration.java       (现有，保持)
├── TopicDescriptor.java               (新增，leaf value object)
├── TopicRegistry.java                 (新增，接口 + DefaultTopicRegistry)
├── OutboxPayloadReader.java           (新增，接口)
├── OutboxTransport.java               (新增，接口)
├── OutboxLease.java                   (新增，租约值对象)
├── OutboxPersistenceException.java    (新增，数据库持久化异常边界)
├── OutboxSendException.java           (新增，MQ 可重试发送异常)
├── OutboxPermanentSendException.java  (新增，MQ 永久发送异常，继承 OutboxSendException)
├── InvalidOutboxPayloadException.java (新增，JSON 反序列化异常)
├── OutboxFailureKind.java             (新增，稳定错误码枚举)
├── OutboxRelay.java                   (新增，接口)
├── DefaultOutboxRelay.java            (新增，核心实现，纯 Java)
├── RelayRunResult.java                (新增，record)
├── OutboxPublisherProperties.java     (新增，绑定 outbox.publisher.*)
├── OutboxRelayAutoConfiguration.java  (新增，注册 reader/relay/scheduler)
└── OutboxRelayScheduler.java          (新增，Spring 调度适配器)
```

```text
ecommerce-outbox-rocketmq/src/main/java/com/ecommerce/outbox/rocketmq/
├── RocketMQOutboxTransport.java
└── RocketMQOutboxAutoConfiguration.java
```

### 3.2 `TopicDescriptor`

```java
package com.ecommerce.common.outbox;

/**
 * 声明本服务某个 Outbox topic 对应的 payload 类型。
 * 一个服务内 topic 必须唯一；payloadType 可以复用（例如多个 topic 都发 OrderInventoryMessage）。
 */
public record TopicDescriptor(String topic, Class<?> payloadType) {
    public TopicDescriptor {
        if (topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("outbox topic must not be blank");
        }
        if (topic.codePointCount(0, topic.length()) > 128) {
            throw new IllegalArgumentException("outbox topic exceeds 128 characters: " + topic);
        }
        if (payloadType == null) {
            throw new IllegalArgumentException("outbox payloadType must not be null for topic " + topic);
        }
    }

    public static TopicDescriptor of(String topic, Class<?> payloadType) {
        return new TopicDescriptor(topic, payloadType);
    }
}
```

设计说明：

- 只包含 topic 与 payload 类型；`aggregateType` 不放进描述符，因为它属于每条消息，且同一个 topic 在不同业务调用点可以有不同的 aggregateType（当前均按模块约定，但 Relay 无需关心）。
- 128 个 Unicode 码点对应 `message_outbox.topic VARCHAR(128)` 的字符容量。注册和查找使用原字符串。RocketMQ Client 5.3.2 的 127 字符及字符集检查属于发送约束，公共 Registry 只校验存储范围。当前 23 个注册项最长 27 个 ASCII 字符。
- 不做基于常量反射查找的“魔法自动注册”，避免类加载副作用和不确定的映射；业务配置中显式列出。

### 3.3 `TopicRegistry`

```java
package com.ecommerce.common.outbox;

import java.util.Optional;
import java.util.Set;

public interface TopicRegistry {
    Optional<TopicDescriptor> find(String topic);

    Set<String> topics();

    static TopicRegistry of(Iterable<TopicDescriptor> descriptors) {
        return DefaultTopicRegistry.of(descriptors);
    }
}
```

```java
package com.ecommerce.common.outbox;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

final class DefaultTopicRegistry implements TopicRegistry {

    private final Map<String, TopicDescriptor> byTopic;

    private DefaultTopicRegistry(Map<String, TopicDescriptor> byTopic) {
        this.byTopic = byTopic;
    }

    static DefaultTopicRegistry of(Iterable<TopicDescriptor> descriptors) {
        Map<String, TopicDescriptor> map = new LinkedHashMap<>();
        for (TopicDescriptor descriptor : descriptors) {
            TopicDescriptor previous = map.putIfAbsent(descriptor.topic(), descriptor);
            if (previous != null) {
                throw new IllegalStateException("Duplicate outbox topic registration: "
                        + descriptor.topic());
            }
        }
        return new DefaultTopicRegistry(Collections.unmodifiableMap(map));
    }

    @Override
    public Optional<TopicDescriptor> find(String topic) {
        return Optional.ofNullable(byTopic.get(topic));
    }

    @Override
    public Set<String> topics() {
        return byTopic.keySet();
    }
}
```

设计说明：

- 启动期重复 topic 直接失败，避免某条消息随机按两个类型之一解析。
- 允许构造空注册表。启用 Relay 时，独立启动校验要求 `TopicRegistry` Bean 存在且 `topics()` 非空，即使服务覆盖默认 Relay 或启用全局懒加载也要在启动阶段校验。关闭时不要求 Registry。
- `DefaultTopicRegistry` 可以包内可见；业务模块只使用 `TopicRegistry.of(...)` 工厂，不需要知道实现类。

### 3.4 `OutboxTransport` 与异常语义

```java
package com.ecommerce.common.outbox;

/**
 * Outbox 发送端口的唯一职责：把已经按契约类型反序列化的 payload 发送到指定 topic。
 * 实现不得依赖 Outbox 数据库，也不得修改 Outbox 状态。
 *
 * 异常契约：
 * - MQ 的临时/可重试失败（broker 不可用、超时、连接失败）抛 OutboxSendException；
 * - 实现可确定的永久发送失败抛 OutboxPermanentSendException；
 * - 参数/代码错误（例如 null payload 导致的 IllegalArgumentException、内部 NPE）直接原样抛出，
 *   不得包装成 OutboxSendException，避免把程序 Bug 误判为 MQ 故障并进入重试/毒消息流程。
 */
public interface OutboxTransport {
    void send(String topic, Object payload);
}
```

```java
package com.ecommerce.common.outbox;

/** MQ 可重试发送异常（基础设施/传输层）。 */
public class OutboxSendException extends RuntimeException {
    public OutboxSendException(String message) {
        super(message);
    }

    public OutboxSendException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

```java
package com.ecommerce.common.outbox;

/** MQ 确定性永久发送异常；Relay 不安排指数退避重试。 */
public class OutboxPermanentSendException extends OutboxSendException {
    public OutboxPermanentSendException(String message) {
        super(message);
    }

    public OutboxPermanentSendException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

设计说明：

- 保持 `OutboxTransport` 只有一个方法、两个参数；不把 `OutboxMessage`/`OutboxLease` 传进去，避免 Transport 依赖 DB 实体或替 Relay 做状态判断。
- RocketMQ Spring `2.3.6` 的 `syncSend(String, Object)` 构建 Spring Message 后，调用同步重载。重载在同一个 try 内执行消息转换与 `producer.send`，原样返回 `SendResult`，并将内部 `Exception` 包进 `MessagingException`。客户端 `5.3.2` 的 `MQClientAPIImpl.processSendResponse` 将刷盘超时、从节点超时或不可用映射为普通返回值；`DefaultMQProducerImpl.sendDefaultImpl` 可返回这些值，`retryAnotherBrokerWhenNotStoreOK` 的默认值为 false，开启后也仍可能返回非 OK。
- 只有非空 `SendResult` 且 `getSendStatus() == SEND_OK` 才允许调用 `markSent`，并以完成 CAS 结果作为数据库成功依据。`FLUSH_DISK_TIMEOUT`、`FLUSH_SLAVE_TIMEOUT`、`SLAVE_NOT_AVAILABLE`、防御性的 null 结果/null 状态都视为未确认，抛 `OutboxSendException`，按至少一次语义退避重发；Broker 可能已经收件。
- 适配器把模板包装的客户端检查型发送异常映射为 `OutboxSendException`。模板直接抛出的程序异常原样传播，模板包装的运行时 cause 解包后传播；中断恢复线程标记并传播原包装异常，由调度器结束本轮。第一版不按 Broker 错误码判永久发送失败。

- 不传递 RocketMQ 专有参数（tag/key/delay level），沿用七份 Publisher 的 `syncSend(topic, payload)` 参数。

### 3.5 `OutboxPayloadReader`

```java
package com.ecommerce.common.outbox;

/**
 * 将 Outbox 中保存的 JSON 还原为 TopicDescriptor 声明的 payload 类型。
 *
 * 对空输入、JSON null、非法 JSON 或输入类型不匹配抛出 InvalidOutboxPayloadException；
 * 其他 RuntimeException（例如实现 bug 导致的 NPE）必须原样抛出，由 Relay 当作程序内部异常处理，
 * 不得归类为 INVALID_PAYLOAD 毒消息。
 */
public interface OutboxPayloadReader {
    Object read(String payloadJson, Class<?> payloadType);
}
```

```java
package com.ecommerce.common.outbox;

public class InvalidOutboxPayloadException extends RuntimeException {
    private final String payloadType;

    public InvalidOutboxPayloadException(String payloadType, Throwable cause) {
        super("Cannot deserialize outbox payload to " + payloadType, cause);
        this.payloadType = payloadType;
    }

    public String getPayloadType() {
        return payloadType;
    }
}
```

> 接口使用非泛型方法 `Object read(String, Class<?>)`：本项目的 `DefaultOutboxRelay` 需要通过 Spring Bean 注入并用 lambda 实现该接口；Java 的 lambda 无法可靠实现“方法级泛型”的函数式接口（`<T> T read(...)`），非泛型签名同时让 fake reader 与测试更简单，类型安全由 `TopicDescriptor.payloadType()` 和序列化往返测试保证。

默认 reader 使用现有 `JsonMapper`，按以下规则处理：

| 输入或异常 | 分类与处理 |
|---|---|
| Java null、空内容、仅空白 | 在调用 Jackson 前抛 `InvalidOutboxPayloadException` |
| JSON 字面量 `null`（含前后空白） | Jackson 绑定结果为 null，转为 `InvalidOutboxPayloadException` |
| JSON 字符串 `""`、其他错误的根或字段类型 | 对当前 DTO 的绑定不匹配按 `MismatchedInputException`（含 `InvalidFormatException`）处理。如果绑定得到 null，同样按永久失败处理 |
| 损坏 JSON、尾随 token | 解析抛 `StreamReadException`，或在尾随 token 校验时抛输入不匹配，均为 `InvalidOutboxPayloadException` |
| 数字越界、日期及枚举无法绑定 | 数字 token 溢出可抛 `InputCoercionException`（属于 `StreamReadException`），字符串、日期或枚举输入不匹配通常抛 `InvalidFormatException`（属于 `MismatchedInputException`） |
| 超出 Jackson 读入约束 | 超长数字 token 或过深嵌套触发 `StreamConstraintsException`，该类型直接继承 `JacksonException`。读取阶段转换为 `InvalidOutboxPayloadException` |
| 映射定义错误、构造器实现故障、其他程序异常 | 保留异常，由调度器中止本轮并记录；仅在识别为输入问题时记毒消息 |

以上输入失败走 `INVALID_PAYLOAD` 永久失败，达到耗尽状态后同批继续处理，无发送调用。读取边界仅转换 `StreamReadException`、`StreamConstraintsException` 和 `MismatchedInputException`。捕获共同父类 `JacksonException` 会吞掉映射定义、构造器和自定义反序列化器的程序错误。若异常因果链含 `InterruptedException`，Relay 恢复中断标记并终止批次，保留原租约且不写失败状态。Jackson 3.1.8 默认启用 `FAIL_ON_TRAILING_TOKENS`，现有 mapper 允许的日期解析和 coercion 继续适用。第 3.9 节给出示例，实际探针和回归结果见 [Phase 2 提交前核查](phase-2-outbox-relay-report.md#11-phase-2-提交前最终核查)。

保持使用 `JsonMapper` 而不是新建 mapper，确保与 `OutboxPayloadSerializer`/`JacksonConfig` 的日期格式、Long-as-String 等规则一致。还要保持现有发送链路行为：先反序列化为对象，再由 RocketMQ 模板发送对象。

### 3.6 `OutboxRelay` 与 `RelayRunResult`

```java
package com.ecommerce.common.outbox;

/**
 * Outbox Relay 的唯一公开入口（深模块接口）。
 * 一次调用处理一个本地批次；无状态、可并发调用（每个消息由 OutboxService 租约 CAS 保护）。
 * 数据库加载异常或 markSending 数据库异常会直接抛出，由调度器捕获；不在结果中伪造成功/失败计数。
 */
public interface OutboxRelay {
    RelayRunResult runOnce();
}
```

```java
package com.ecommerce.common.outbox;

/**
 * 一次完整 Relay 批次的执行统计，便于测试断言和日志/指标观察。
 *
 * 计数不变量（runOnce 正常返回时）：
 *   loaded == claimed + skipped
 *   claimed == sent + retryableFailed + permanentlyFailed + leaseLost + stateUpdateErrors
 *
 * 语义：
 * - loaded：loadPendingBatch 返回的候选行数
 * - skipped：markSending CAS 失败（其他实例抢占或状态已变化），未发送
 * - claimed：markSending 返回非空 Optional，本实例成功拿到租约
 * - sent：transport.send 成功且 markSent 返回 true
 * - retryableFailed：transport 可重试失败且 markFailed 返回 true
 * - permanentlyFailed：永久失败（未知 topic / 坏 payload / 永久发送异常）且 markPermanentlyFailed 返回 true
 * - leaseLost：完成状态更新返回 false（影响 0 行，租约已被抢占/状态已变化）
 * - stateUpdateErrors：完成状态更新抛数据库异常（不计入 sent/失败分类）
 */
public record RelayRunResult(
        int loaded,
        int claimed,
        int sent,
        int retryableFailed,
        int permanentlyFailed,
        int skipped,
        int leaseLost,
        int stateUpdateErrors) {

    public boolean hasActivity() {
        return sent > 0 || retryableFailed > 0 || permanentlyFailed > 0
                || leaseLost > 0 || stateUpdateErrors > 0;
    }
}
```

### 3.7 租约值对象与 `OutboxService` 状态更新语义（Phase 1 修复）

#### 3.7.1 `OutboxLease` 值对象

当前 `markSending` 成功后会把新的 `next_retry_at` 写回调用方提供的 `OutboxMessage`。完成更新使用的是该新值。Phase 1 将该隐式传递改为显式返回值，并携带领取 CAS 已校验的重试次数。

引入不可变租约值对象，把“本次领取实际获得的租约身份”作为唯一凭据在领取、发送、标记成功/失败之间传递：

```java
package com.ecommerce.common.outbox;

import java.time.LocalDateTime;

/**
 * 当前实例通过 markSending CAS 实际获得的租约。
 * - messageId：被领取的消息主键
 * - leaseUntil：写入 next_retry_at 的租约到期时间（与数据库值精确一致，截断到秒）
 * - retryCount：领取时由 CAS 校验的非负重试计数，用于完成 CAS 和 Java 退避计算
 *
 * 租约时间仅在 7.1 的时钟与写入约束下可用作领取凭据。
 */
public record OutboxLease(Long messageId, LocalDateTime leaseUntil, int retryCount) {
    public OutboxLease {
        if (messageId == null) {
            throw new IllegalArgumentException("messageId must not be null");
        }
        if (leaseUntil == null || leaseUntil.getNano() != 0) {
            throw new IllegalArgumentException("leaseUntil must have second precision");
        }
        if (retryCount < 0) {
            throw new IllegalArgumentException("retryCount must not be negative");
        }
    }
}
```

**租约身份闭环：**

1. `loadPendingBatch` 返回候选 `OutboxMessage` 快照（只用于读取 id/旧 status/旧 retry_count/旧 next_retry_at，以及构造发送前 topic/payload）。
2. `markSending(message)` 用旧快照做 CAS，成功时把 `next_retry_at` 设为新的 `leaseUntil`，并且**只在 `update == 1` 时返回 `Optional.of(new OutboxLease(message.id, leaseUntil, message.retryCount))`**；失败返回 `Optional.empty()`；不依赖修改入参 `message` 的字段。
3. Relay 保存返回的 `OutboxLease lease`；后续 `markSent(lease)`、`markFailed(lease, error)`、`markPermanentlyFailed(lease, error)` 全部只使用该 `lease` 拼 WHERE。
4. 完成 WHERE 同时校验 `id`、`status=SENDING`、`next_retry_at=lease.leaseUntil()`、`retry_count=lease.retryCount()`。满足第 7.1 节约束时，重新领取使旧完成更新影响 0 行；单纯超过截止时间且同一租约仍在行上，允许该领取者完成。

#### 3.7.2 `OutboxService` 接口修订

```java
package com.ecommerce.common.outbox;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import java.util.List;
import java.util.Optional;

public interface OutboxService {
    void enqueue(String aggregateType, String aggregateId, String topic, Object payload);

    void recordCompleted(String aggregateType, String aggregateId, String topic, Object payload);

    List<OutboxMessage> loadPendingBatch(int limit);

    /**
     * CAS 领取消息并写入新租约。
     * 成功返回本次实际写入的 OutboxLease；CAS 失败（其他实例抢占/状态变化/过期条件不满足）返回 Optional.empty()。
     * 数据库持久化异常抛 OutboxPersistenceException；程序内部错误原样抛出。
     * 不修改入参 message 的字段。
     */
    Optional<OutboxLease> markSending(OutboxMessage message);

    /** 使用租约 CAS：WHERE id=lease.messageId AND status=SENDING AND next_retry_at=lease.leaseUntil AND retry_count=lease.retryCount。 */
    boolean markSent(OutboxLease lease);

    /** 使用租约 CAS；在 Java 用领取时 retryCount + 1 计算退避，一次写入新计数及时间。 */
    boolean markFailed(OutboxLease lease, String error);

    /** 使用租约 CAS；retry_count=max_retry_count，last_error 带永久失败错误码。 */
    boolean markPermanentlyFailed(OutboxLease lease, String error);

    Page<OutboxMessage> queryMessages(OutboxQuery query, int page, int size);

    OutboxSummary summarize(OutboxQuery query);

    boolean retryMessage(Long id);

    int retryBatch(OutboxQuery query, int limit);
}
```

#### 3.7.3 每个状态更新的精确语义

| 方法 | WHERE（CAS 条件） | SET 字段 | 返回/CAS 语义 | 数据库异常 |
|---|---|---|---|---|
| `markSending(OutboxMessage message)` | `id` + 加载时 `status` + `retry_count` + `next_retry_at` + `status IN (0,1,3)` + `next_retry_at <= now` + `retry_count < max_retry_count` | `status=1 (SENDING)`，`next_retry_at=leaseUntil`（`now+120s` 截断秒） | 成功：`Optional.of(new OutboxLease(id, leaseUntil, retryCount))`；CAS 0 行：`Optional.empty()` | `OutboxPersistenceException` 向上抛；Relay 中止本轮，不计数 |
| `markSent(OutboxLease lease)` | `id=lease.messageId` + `status=SENDING` + `next_retry_at=lease.leaseUntil` + `retry_count=lease.retryCount` | `status=2 (SENT)`，`last_error=null`（显式 wrapper `set`） | `update == 1` 返回 true；否则 false（租约失效/被抢占） | `OutboxPersistenceException` 向上抛给 Relay；Relay 计 `stateUpdateErrors++`，不判失败 |
| `markFailed(OutboxLease lease, String error)` | 同上租约 WHERE | `status=3 (FAILED)`，`retry_count=retry_count+1`，`last_error=trimError(error)`，`next_retry_at` 按领取时 retryCount 在 Java 计算退避 | `update == 1` 返回 true；否则 false | 同上；不计入 `retryableFailed`，计 `stateUpdateErrors` |
| `markPermanentlyFailed(OutboxLease lease, String error)` | 同上租约 WHERE | `status=3 (FAILED)`，`retry_count=max_retry_count`，`last_error=trimError(error)`，`next_retry_at=now`（应用时钟） | `update == 1` 返回 true；否则 false | 同上；不计入 `permanentlyFailed`，计 `stateUpdateErrors` |
| `retryMessage(Long id)` | `id` + `status IN (PENDING,FAILED)` | 显式 `status=PENDING, retry_count=0, last_error=NULL, next_retry_at=now` | `update == 1` 返回 true；否则 false（不存在/状态不允许） | `OutboxPersistenceException` 向上抛 |
| `retryBatch(OutboxQuery query, int limit)` | 过滤条件 + 状态白名单（见 3.7.4）；`limit` 1..100 | 与 `retryMessage` 相同显式 set | 返回影响行数；0 表示无可重试行；非法状态抛 `IllegalArgumentException` | 向上抛 `OutboxPersistenceException` |

**租约 WHERE 辅助方法（`OutboxServiceImpl`）：**

```java
private LambdaUpdateWrapper<OutboxMessage> leaseGuard(OutboxLease lease) {
    return new LambdaUpdateWrapper<OutboxMessage>()
            .eq(OutboxMessage::getId, lease.messageId())
            .eq(OutboxMessage::getStatus, OutboxStatus.SENDING.getCode())
            .eq(OutboxMessage::getNextRetryAt, lease.leaseUntil())
            .eq(OutboxMessage::getRetryCount, lease.retryCount());
}
```

**`markSending` 实现要点（返回实际租约，不修改入参）：**

```java
@Override
public Optional<OutboxLease> markSending(OutboxMessage message) {
    LocalDateTime now = LocalDateTime.now();
    LocalDateTime leaseUntil = now.plusSeconds(SEND_LEASE_SECONDS).truncatedTo(ChronoUnit.SECONDS);
    OutboxLease lease = new OutboxLease(message.getId(), leaseUntil, message.getRetryCount());
    LambdaUpdateWrapper<OutboxMessage> wrapper = new LambdaUpdateWrapper<OutboxMessage>()
            .set(OutboxMessage::getStatus, OutboxStatus.SENDING.getCode())
            .set(OutboxMessage::getNextRetryAt, leaseUntil)
            .eq(OutboxMessage::getId, message.getId())
            .eq(OutboxMessage::getStatus, message.getStatus())
            .in(OutboxMessage::getStatus, OutboxStatus.PENDING.getCode(),
                    OutboxStatus.FAILED.getCode(), OutboxStatus.SENDING.getCode())
            .eq(OutboxMessage::getRetryCount, message.getRetryCount())
            .eq(OutboxMessage::getNextRetryAt, message.getNextRetryAt())
            .le(OutboxMessage::getNextRetryAt, now)
            .apply("retry_count < max_retry_count");
    boolean claimed = persist("markSending", () -> outboxMapper.update(null, wrapper)) == 1;
    return claimed ? Optional.of(lease) : Optional.empty();
}
```

**`markFailed` 的重试计数与退避：**

采用领取快照 + Java 计算，保留 `retryDelaySeconds`。领取 CAS 已比较 `retry_count`，完成 CAS 再比较同一计数；所以 Java 计算与落库使用同一版本，仍是一条原子 UPDATE，无额外 SELECT。MySQL `TIMESTAMPADD` / `POW` 方案也能做条件更新，但引入 SET 求值顺序和方言函数，并重复维护 Java 公式。旧计数 0/1/8/19 的新计数为 1/2/9/20，退避为 5/10/300/300 秒。

```java
@Override
public boolean markFailed(OutboxLease lease, String error) {
    int nextRetryCount = lease.retryCount() + 1;
    LocalDateTime nextRetryAt = LocalDateTime.now().plusSeconds(retryDelaySeconds(nextRetryCount));
    LambdaUpdateWrapper<OutboxMessage> wrapper = leaseGuard(lease)
            .set(OutboxMessage::getStatus, OutboxStatus.FAILED.getCode())
            .set(OutboxMessage::getRetryCount, nextRetryCount)
            .set(OutboxMessage::getLastError, trimError(error))
            .set(OutboxMessage::getNextRetryAt, nextRetryAt);
    return persist("markFailed", () -> outboxMapper.update(null, wrapper)) == 1;
}

@Override
public boolean markSent(OutboxLease lease) {
    LambdaUpdateWrapper<OutboxMessage> wrapper = leaseGuard(lease)
            .set(OutboxMessage::getStatus, OutboxStatus.SENT.getCode())
            .set(OutboxMessage::getLastError, null);
    return persist("markSent", () -> outboxMapper.update(null, wrapper)) == 1;
}

@Override
public boolean markPermanentlyFailed(OutboxLease lease, String error) {
    LambdaUpdateWrapper<OutboxMessage> wrapper = leaseGuard(lease)
            .set(OutboxMessage::getStatus, OutboxStatus.FAILED.getCode())
            .set(OutboxMessage::getLastError, trimError(error))
            .set(OutboxMessage::getNextRetryAt, LocalDateTime.now())
            .setSql("retry_count = max_retry_count");
    return persist("markPermanentlyFailed", () -> outboxMapper.update(null, wrapper)) == 1;
}
```

Phase 1 以真实 MySQL 验证 CAS 和退避结果。永久失败通过 `retry_count=max_retry_count` 耗尽，使用当前行的配置上限。

**MyBatis-Plus 更新策略说明（已核对 3.5.18.1 源码）：**

- `GlobalConfig.DbConfig.updateStrategy = FieldStrategy.NOT_NULL`：通过实体更新时 null 字段不会进入 SET；`LambdaUpdateWrapper.set(column, null)` 可显式 SET NULL。
- 修订后所有状态更新统一使用显式 `LambdaUpdateWrapper`（`outboxMapper.update(null, wrapper)`），在一条 UPDATE 中写入 `status/retry_count/last_error/next_retry_at`；`updated_at` 由 DDL 的 `ON UPDATE CURRENT_TIMESTAMP` 维护。
- 三种完成更新和 `retryMessage` 对影响 1 行返回 true，对 0 行返回 false；`markSending` 返回 Optional；`retryBatch` 返回影响行数。

**数据库持久化异常边界：**

```java
package com.ecommerce.common.outbox;

/** 数据库持久化异常边界；由 OutboxServiceImpl 包装 Spring DataAccessException / MyBatis PersistenceException。 */
public class OutboxPersistenceException extends RuntimeException {
    private final String operation;

    public OutboxPersistenceException(String operation, Throwable cause) {
        super("Outbox persistence operation failed: " + operation, cause);
        this.operation = operation;
    }

    public String getOperation() {
        return operation;
    }
}
```

`OutboxServiceImpl` 的数据库访问统一通过一个小助手包装，**只捕获持久化异常，不捕获所有 RuntimeException**：

```java
private <T> T persist(String operation, Supplier<T> mapperCall) {
    try {
        return mapperCall.get();
    } catch (DataAccessException | PersistenceException ex) {
        throw new OutboxPersistenceException(operation, ex);
    }
}
```

- `DataAccessException`：`org.springframework.dao.DataAccessException`；`PersistenceException`：`org.apache.ibatis.exceptions.PersistenceException`。
- 程序 Bug（如 `NullPointerException`、`IllegalArgumentException`、wrapper 构造错误）不包装，原样抛出，由调度器归类为 unexpected failure。
- `OutboxServiceImpl` 所有 mapper 调用（`insert/selectPage/selectList/update` 等）统一走该边界或等价方法；`loadPendingBatch` 失败抛出 `OutboxPersistenceException`，由调度器捕获。

#### 3.7.4 人工重试与状态白名单

```java
private LambdaUpdateWrapper<OutboxMessage> retryResetWrapper() {
    return new LambdaUpdateWrapper<OutboxMessage>()
            .set(OutboxMessage::getStatus, OutboxStatus.PENDING.getCode())
            .set(OutboxMessage::getRetryCount, 0)
            .set(OutboxMessage::getLastError, null)
            .set(OutboxMessage::getNextRetryAt, LocalDateTime.now());
}

@Override
public boolean retryMessage(Long id) {
    LambdaUpdateWrapper<OutboxMessage> wrapper = retryResetWrapper()
            .eq(OutboxMessage::getId, id)
            .in(OutboxMessage::getStatus, OutboxStatus.PENDING.getCode(),
                    OutboxStatus.FAILED.getCode());
    return persist("retryMessage", () -> outboxMapper.update(null, wrapper)) == 1;
}

@Override
public int retryBatch(OutboxQuery query, int limit) {
    validateRetryBatch(query, limit);
    if (query.getStatus() != null
            && query.getStatus() != OutboxStatus.PENDING.getCode()
            && query.getStatus() != OutboxStatus.FAILED.getCode()
            && query.getStatus() != OutboxStatus.SENDING.getCode()) {
        throw new IllegalArgumentException("retry batch supports only PENDING, FAILED or expired SENDING");
    }
    LambdaUpdateWrapper<OutboxMessage> wrapper = retryResetWrapper();
    applyQueryFilters(wrapper, query);
    if (query.getStatus() == null) {
        wrapper.in(OutboxMessage::getStatus, OutboxStatus.PENDING.getCode(),
                OutboxStatus.FAILED.getCode());
    } else if (query.getStatus() == OutboxStatus.SENDING.getCode()) {
        wrapper.le(OutboxMessage::getNextRetryAt, LocalDateTime.now());
    }
    wrapper.last("limit " + limit);
    return persist("retryBatch", () -> outboxMapper.update(null, wrapper));
}
```

**参数校验规则（`validateRetryBatch` + 状态白名单）：**

| 输入 | 行为 |
|---|---|
| `query == null` 或四个过滤字段全为 null | `IllegalArgumentException("retry batch requires a filter")` |
| `limit < 1 || limit > 100` | `IllegalArgumentException("retry batch limit must be between 1 and 100")` |
| `status == null` | 更新 `status IN (PENDING, FAILED)`，重置为 PENDING |
| `status == 0 (PENDING)` | 只更新 PENDING 行（可重置 retry_count/last_error） |
| `status == 3 (FAILED)` | 只更新 FAILED 行 |
| `status == 1 (SENDING)` | 只更新 `next_retry_at <=` 应用时钟的过期 SENDING 行 |
| `status == 2 (SENT)` 或其他非法值 | **抛 `IllegalArgumentException("retry batch supports only PENDING, FAILED or expired SENDING")`，不执行 UPDATE** |
| 无匹配行 | 返回 `0`（正常结果，不是异常） |

**Controller 错误处理契约（订单、支付管理端 `retry-batch`）：**

- 当前 `AdminOrderController` / `AdminPaymentController` 已有 `limit` 非空和“至少一个过滤条件”校验，但**未校验 `status`**；Phase 1 在公共服务增加状态白名单，现有控制器让异常交给全局处理器。此 HTTP 契约适用于订单/支付的直接端点；monitor 经 Feign 转发的非 2xx 映射需独立核对。
- `GlobalExceptionHandler` 已将 `IllegalArgumentException` 映射为 HTTP 400，响应体 `Result.fail(400, message)`；因此：
  - 缺过滤条件 / `limit` 越界 / `status=SENT(2)` / 其他非法状态 → HTTP 400，`code=400`，不修改任何行；
  - 请求合法且存在可重试行 → HTTP 200，`data=影响行数`（>0）；
  - 请求合法但无可重试行 → HTTP 200，`data=0`（不是错误）；
  - `OutboxPersistenceException`（数据库异常）→ 由 `GlobalExceptionHandler` 的通用 `Exception` 分支返回 HTTP 500，`code=500`，不暴露 SQL 细节；单条 UPDATE 原子执行，无部分更新；
  - `retryMessage(id)` 保持现有契约：存在且可重试返回 `data=1`，不存在或状态不允许返回 `data=0`（不报错）。
- 新增/补充控制器测试：`status=2`、`status=99`、缺过滤、`limit=0/101` 返回 400 且不执行 UPDATE；服务层测试保证 `outboxMapper.update` 从未被调用；合法请求 `status=null/0/1/3` 返回 200 且计数正确；持久化异常返回 500。

#### 3.7.5 失败分类、异常类型与错误码

新增一个很小的错误码枚举（不新增数据库列、不新增状态值）：

```java
package com.ecommerce.common.outbox;

public enum OutboxFailureKind {
    UNKNOWN_TOPIC,
    INVALID_PAYLOAD,
    PERMANENT_SEND_FAILURE,
    RETRYABLE_SEND_FAILURE;

    public String format(String detail) {
        return name() + ": " + (detail == null ? "" : detail);
    }
}
```

| 场景 | 异常/判定类型 | 处理路径 | 是否计数 | 备注 |
|---|---|---|---|---|
| `TopicRegistry.find(topic)` 为空 | 无异常，业务判定 | `markPermanentlyFailed(lease, UNKNOWN_TOPIC: topic)` | 仅 update=true：`permanentlyFailed++`；false：`leaseLost++` | 不占 20 次退避；修复注册表后人工重试 |
| `OutboxPayloadReader.read` 输入失败 | `InvalidOutboxPayloadException`（空输入、JSON null、解析或类型绑定） | `markPermanentlyFailed(lease, INVALID_PAYLOAD: ...)` | 同上 | JSON 损坏/字段类型不兼容；不尝试发送 |
| `OutboxTransport.send` 抛 `OutboxPermanentSendException` | 永久发送异常 | `markPermanentlyFailed(lease, PERMANENT_SEND_FAILURE: ...)` | 同上 | 仅适配器可确定的永久发送错误 |
| `OutboxTransport.send` 抛 `OutboxSendException` | MQ 未确认结果或可重试发送异常 | `markFailed(lease, RETRYABLE_SEND_FAILURE: ...)` | 仅 update=true：`retryableFailed++`；false：`leaseLost++` | 指数退避重试；至少一次可能重复 |
| `OutboxTransport.send` / `OutboxPayloadReader.read` 抛其他 `RuntimeException` | 程序内部异常（NPE、IllegalArgument、实现 Bug） | 向上抛出并中止本轮，本轮不写失败状态 | 本轮无返回汇总 | 调度器记录 unexpected failure；已领取消息到期后可回收 |
| `markSent`/`markFailed`/`markPermanentlyFailed` 返回 false | CAS 0 行 | 不改其他状态 | `leaseLost++` | 租约失效/被抢占，由新持有者决定状态 |
| 状态更新抛 `OutboxPersistenceException` | 数据库持久化异常 | 记录上下文日志；不调用 `markFailed` | `stateUpdateErrors++`；不加成功/分类计数 | 租约到期后可重发（至少一次） |
| 状态更新抛其他 `RuntimeException` | 程序内部异常 | 向上抛出，调度器记录 unexpected failure | 不计数 | 典型如 wrapper 构造 Bug/NPE；不能归为数据库异常 |
| `markSending` 抛 `OutboxPersistenceException` 或其他 RuntimeException | 数据库/程序异常 | 向上抛出，调度器捕获并记录 | 不计数 | 本轮中止，下一轮重新加载；不伪造成功/失败 |
| `loadPendingBatch` 抛 `OutboxPersistenceException` | 数据库异常 | 向上抛出，调度器捕获并记录 | 无结果返回 | 调度线程不退出 |

**异常层次最小化**：`OutboxSendException`（MQ 可重试）→ `OutboxPermanentSendException`（MQ 永久）；`InvalidOutboxPayloadException`（JSON 解析/类型绑定）；`OutboxPersistenceException`（数据库持久化）；其他 RuntimeException 保持原样作为程序内部异常。`OutboxFailureKind` 只用于统一 `last_error` 前缀与测试断言，不改变表结构。RocketMQ 适配器按第 3.4 节区分结果、发送异常、程序异常和中断。

### 3.8 `DefaultOutboxRelay` 核心实现（租约闭环 + 精确异常分类）

```java
package com.ecommerce.common.outbox;

import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Optional;

@Slf4j
public class DefaultOutboxRelay implements OutboxRelay {

    private enum UpdateOutcome { UPDATED, LEASE_LOST, PERSISTENCE_ERROR }

    private final OutboxService outboxService;
    private final TopicRegistry topicRegistry;
    private final OutboxPayloadReader payloadReader;
    private final OutboxTransport transport;
    private final int batchSize;

    public DefaultOutboxRelay(OutboxService outboxService,
                              TopicRegistry topicRegistry,
                              OutboxPayloadReader payloadReader,
                              OutboxTransport transport,
                              int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("outbox batch size must be >= 1");
        }
        this.outboxService = outboxService;
        this.topicRegistry = topicRegistry;
        this.payloadReader = payloadReader;
        this.transport = transport;
        this.batchSize = batchSize;
    }

    @Override
    public RelayRunResult runOnce() {
        // loadPendingBatch 的 OutboxPersistenceException / 程序 Bug 直接向上抛，由调度器区分记录。
        List<OutboxMessage> batch = outboxService.loadPendingBatch(batchSize);
        int loaded = batch.size();
        int claimed = 0;
        int sent = 0;
        int retryableFailed = 0;
        int permanentlyFailed = 0;
        int skipped = 0;
        int leaseLost = 0;
        int stateUpdateErrors = 0;

        for (OutboxMessage message : batch) {
            // markSending 的 OutboxPersistenceException / 程序 Bug 直接向上抛（本轮中止），不伪造计数。
            Optional<OutboxLease> leaseOpt = outboxService.markSending(message);
            if (leaseOpt.isEmpty()) {
                skipped++;
                continue;
            }
            OutboxLease lease = leaseOpt.get();
            claimed++;

            TopicDescriptor descriptor = topicRegistry.find(message.getTopic()).orElse(null);
            if (descriptor == null) {
                switch (markPermanent(lease,
                        OutboxFailureKind.UNKNOWN_TOPIC.format(message.getTopic()))) {
                    case UPDATED -> permanentlyFailed++;
                    case LEASE_LOST -> leaseLost++;
                    case PERSISTENCE_ERROR -> stateUpdateErrors++;
                }
                continue;
            }

            Object payload;
            try {
                payload = payloadReader.read(message.getPayloadJson(), descriptor.payloadType());
                if (payload == null) {
                    throw new InvalidOutboxPayloadException(descriptor.payloadType().getName(), null);
                }
            } catch (InvalidOutboxPayloadException ex) {
                switch (markPermanent(lease,
                        OutboxFailureKind.INVALID_PAYLOAD.format(message.getTopic()))) {
                    case UPDATED -> permanentlyFailed++;
                    case LEASE_LOST -> leaseLost++;
                    case PERSISTENCE_ERROR -> stateUpdateErrors++;
                }
                continue;
            }
            // 其他 RuntimeException 不捕获：属于 reader 实现 Bug，向上抛中止本轮；
            // lease 到期后可重新领取，不得把程序 Bug 当作 INVALID_PAYLOAD 永久失败。

            try {
                transport.send(message.getTopic(), payload);
            } catch (OutboxPermanentSendException permanent) {
                switch (markPermanent(lease,
                        OutboxFailureKind.PERMANENT_SEND_FAILURE.format(permanent.getMessage()))) {
                    case UPDATED -> permanentlyFailed++;
                    case LEASE_LOST -> leaseLost++;
                    case PERSISTENCE_ERROR -> stateUpdateErrors++;
                }
                continue;
            } catch (OutboxSendException retryable) {
                switch (markRetryableFailure(lease,
                        OutboxFailureKind.RETRYABLE_SEND_FAILURE.format(retryable.getMessage()))) {
                    case UPDATED -> retryableFailed++;
                    case LEASE_LOST -> leaseLost++;
                    case PERSISTENCE_ERROR -> stateUpdateErrors++;
                }
                continue;
            }
            // 其他 RuntimeException 不捕获：属于 transport/序列化实现 Bug，向上抛中止本轮。

            // 发送成功后用同一 lease 标记 SENT；只有 true（影响 1 行）才算 sent。
            try {
                if (outboxService.markSent(lease)) {
                    sent++;
                } else {
                    leaseLost++;
                    log.warn("Outbox message sent but lease was lost before markSent: "
                                    + "id={}, topic={}, leaseUntil={}",
                            lease.messageId(), message.getTopic(), lease.leaseUntil());
                }
            } catch (OutboxPersistenceException dbError) {
                stateUpdateErrors++;
                log.error("Outbox message sent but markSent persistence failed; "
                                + "lease expiry will allow redelivery: id={}, topic={}, leaseUntil={}",
                        lease.messageId(), message.getTopic(), lease.leaseUntil(), dbError);
            }
            // 非持久化异常（程序 Bug）不捕获，向上抛；不调用 markFailed。
        }

        RelayRunResult result = new RelayRunResult(loaded, claimed, sent, retryableFailed,
                permanentlyFailed, skipped, leaseLost, stateUpdateErrors);
        if (result.hasActivity()) {
            log.info("Outbox relay batch finished: loaded={}, claimed={}, sent={}, "
                            + "retryableFailed={}, permanentlyFailed={}, skipped={}, "
                            + "leaseLost={}, stateUpdateErrors={}",
                    result.loaded(), result.claimed(), result.sent(), result.retryableFailed(),
                    result.permanentlyFailed(), result.skipped(), result.leaseLost(),
                    result.stateUpdateErrors());
        }
        return result;
    }

    private UpdateOutcome markPermanent(OutboxLease lease, String error) {
        try {
            return outboxService.markPermanentlyFailed(lease, error)
                    ? UpdateOutcome.UPDATED : UpdateOutcome.LEASE_LOST;
        } catch (OutboxPersistenceException dbError) {
            log.error("Failed to persist permanent failure: id={}, leaseUntil={}",
                    lease.messageId(), lease.leaseUntil(), dbError);
            return UpdateOutcome.PERSISTENCE_ERROR;
        }
        // 非持久化 RuntimeException（程序 Bug）不捕获，向上抛。
    }

    private UpdateOutcome markRetryableFailure(OutboxLease lease, String error) {
        try {
            return outboxService.markFailed(lease, error)
                    ? UpdateOutcome.UPDATED : UpdateOutcome.LEASE_LOST;
        } catch (OutboxPersistenceException dbError) {
            log.error("Failed to persist retryable failure: id={}, leaseUntil={}",
                    lease.messageId(), lease.leaseUntil(), dbError);
            return UpdateOutcome.PERSISTENCE_ERROR;
        }
        // 非持久化 RuntimeException（程序 Bug）不捕获，向上抛。
    }
}
```

要点说明：

- **租约闭环**：`markSending` 返回 `Optional<OutboxLease>`；Relay 保存该 lease，后续所有完成更新只传 `lease`，不再依赖旧 `OutboxMessage` 的 `nextRetryAt` 或副作用修改；`markSent`/`markFailed`/`markPermanentlyFailed` 的 WHERE 严谨校验 `id + status=SENDING + next_retry_at=leaseUntil + retry_count=lease.retryCount`。
- **CAS 失败语义**：`markSending` 空 → `skipped`；完成更新返回 false → `leaseLost`（不当作成功/失败，不调用 `markFailed`）；所有状态更新返回值都被检查。
- **异常分类**：只捕获 `InvalidOutboxPayloadException`（→ 永久失败）、`OutboxPermanentSendException` / `OutboxSendException`（→ 永久/可重试失败）、`OutboxPersistenceException`（→ `stateUpdateErrors` / markSending/load 向上抛）；其他 RuntimeException（程序 Bug）原样抛出，由调度器记录为 unexpected failure，不误判为数据库异常或毒消息。
- **`markSent` 与 `send` 分开 catch**：已发出的消息不会因为持久化失败立即改判失败；等租约到期后重发，由消费者幂等吸收。
- **计数不变量**：正常返回时 `claimed == sent + retryableFailed + permanentlyFailed + leaseLost + stateUpdateErrors`；程序 Bug 抛出时不返回结果，不伪造计数。
- **日志不含 payload 内容**，只含 id/topic/leaseUntil 等；避免泄露收件人、金额等字段。
- **纯 Java 核心**：`DefaultOutboxRelay` 不依赖 Spring/RocketMQ/MyBatis 类型，单元测试无需 Spring 容器。

### 3.9 Spring 配置与自动装配

#### `OutboxPublisherProperties`

```java
package com.ecommerce.common.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "outbox.publisher")
public class OutboxPublisherProperties {
    private int batchSize = 20;
    private long fixedDelayMs = 5000;

    public int getBatchSize() { return batchSize; }
    public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
    public long getFixedDelayMs() { return fixedDelayMs; }
    public void setFixedDelayMs(long fixedDelayMs) { this.fixedDelayMs = fixedDelayMs; }
}
```

保留现有 `outbox.publisher.batch-size` / `outbox.publisher.fixed-delay-ms` 配置键，不要求各服务改 yml；每个服务维持自己的批量大小（order/logistics/warehouse 50，payment/inventory/merchant/product 20）。新增切换开关：

```yaml
outbox:
  enabled: true
  relay:
    enabled: false        # 迁移期默认 false；切换后 true
  publisher:
    fixed-delay-ms: 5000
    batch-size: 50
```

#### `OutboxRelayAutoConfiguration`（Spring Boot 4.2.0 包路径已核对）

```java
package com.ecommerce.common.outbox;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.json.JsonMapper;

@AutoConfiguration
@AutoConfigureAfter(OutboxAutoConfiguration.class)
@ConditionalOnExpression("${outbox.enabled:false} && ${outbox.relay.enabled:false}")
@EnableConfigurationProperties(OutboxPublisherProperties.class)
public class OutboxRelayAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public OutboxPayloadReader outboxPayloadReader(JsonMapper jsonMapper) {
        return (json, type) -> {
            if (json == null || json.isBlank()) {
                throw new InvalidOutboxPayloadException(type.getName(), null);
            }
            try {
                Object payload = jsonMapper.readValue(json, type);
                if (payload == null) {
                    throw new InvalidOutboxPayloadException(type.getName(), null);
                }
                return payload;
            } catch (StreamReadException | StreamConstraintsException | MismatchedInputException ex) {
                throw new InvalidOutboxPayloadException(type.getName(), ex);
            }
        };
    }

    @Bean
    @Lazy(false)
    public SmartInitializingSingleton outboxRelayStartupValidation(TopicRegistry registry, OutboxTransport transport) {
        return () -> {
            if (registry.topics().isEmpty()) {
                throw new IllegalStateException("Enabled Outbox Relay requires a non-empty TopicRegistry");
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean
    public OutboxRelay outboxRelay(OutboxService outboxService,
                                   TopicRegistry topicRegistry,
                                   OutboxPayloadReader payloadReader,
                                   OutboxTransport transport,
                                   OutboxPublisherProperties properties) {
        return new DefaultOutboxRelay(outboxService, topicRegistry, payloadReader,
                transport, properties.getBatchSize());
    }

    @Bean
    @ConditionalOnMissingBean
    public OutboxRelayScheduler outboxRelayScheduler(OutboxRelay relay) {
        return new OutboxRelayScheduler(relay);
    }
}
```

注意：

- 项目父 POM 为 Spring Boot `4.2.0`；已核对本地 jar：`@AutoConfiguration`、`@AutoConfigureAfter`、`@ConditionalOnExpression`、`@ConditionalOnMissingBean`、`@EnableConfigurationProperties` 都在 `org.springframework.boot.autoconfigure*` / `org.springframework.boot.context.properties` 对应包中；`JsonMapper` 为 Jackson 3 的 `tools.jackson.databind.json.JsonMapper`，输入解析、读取约束及绑定失败使用 `tools.jackson.core.exc.StreamReadException`、`tools.jackson.core.exc.StreamConstraintsException` 和 `tools.jackson.databind.exc.MismatchedInputException`。已删除无用的 `ConditionalOnProperty` import（本类使用 `@ConditionalOnExpression`）。
- 启用条件为：**`outbox.enabled=true` 且 `outbox.relay.enabled=true` 才启用 Relay**；两个属性任一缺失都默认 false，保证迁移期默认关闭。
- `OutboxPayloadReader` 使用非泛型签名，lambda 可正常实现；`TopicRegistry` 和 `OutboxTransport` 是独立启动校验 Bean 的必需参数；缺 Bean 或空注册表时启动失败；`OutboxTransport` 由 adapter 模块自动配置提供（见下），不做 `@ConditionalOnBean` 预处理，Bean 注入在容器创建阶段解析。
- `OutboxAutoConfiguration` 继续负责 `OutboxService`/`OutboxMapper`/`OutboxPayloadSerializer`；`OutboxRelayAutoConfiguration` 通过 `@AutoConfigureAfter(OutboxAutoConfiguration.class)` 保证在其之后处理。
- 两个自动配置类都注册到 `ecommerce-common/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`。
- 调度器 `OutboxRelayScheduler` 依赖服务已有 `@EnableScheduling`；现有 7 个 Outbox 服务均已开启。新服务若启用 Relay 但未开启调度，需要文档明确提示（不要由库自动打开调度）。

#### `OutboxRelayScheduler`

```java
package com.ecommerce.common.outbox;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;

@Slf4j
public class OutboxRelayScheduler {

    private final OutboxRelay relay;

    public OutboxRelayScheduler(OutboxRelay relay) {
        this.relay = relay;
    }

    @Scheduled(fixedDelayString = "${outbox.publisher.fixed-delay-ms:5000}")
    public void poll() {
        try {
            relay.runOnce();
        } catch (OutboxPersistenceException ex) {
            // 批次加载 / markSending 的数据库持久化失败：批次中止，下轮重试
            log.error("Outbox relay persistence failure; batch aborted", ex);
        } catch (RuntimeException ex) {
            // 程序内部异常或未预期错误：批次中止，记录堆栈，不伪装为成功/失败
            log.error("Unexpected outbox relay failure; batch aborted (possible program bug)", ex);
        }
    }
}
```

#### `ecommerce-outbox-rocketmq`

```java
package com.ecommerce.outbox.rocketmq;

import com.ecommerce.common.outbox.OutboxSendException;
import com.ecommerce.common.outbox.OutboxTransport;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.messaging.MessagingException;

public class RocketMQOutboxTransport implements OutboxTransport {

    private final RocketMQTemplate rocketMQTemplate;

    public RocketMQOutboxTransport(RocketMQTemplate rocketMQTemplate) {
        this.rocketMQTemplate = rocketMQTemplate;
    }

    @Override
    public void send(String topic, Object payload) {
        SendResult result;
        try {
            result = rocketMQTemplate.syncSend(topic, payload);
        } catch (MessagingException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                throw ex;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new OutboxSendException("RocketMQ send failed for topic " + topic, ex);
        }
        SendStatus status = result == null ? null : result.getSendStatus();
        if (status != SendStatus.SEND_OK) {
            throw new OutboxSendException("RocketMQ send unconfirmed for topic " + topic + ": " + status);
        }
    }
}
```

```java
package com.ecommerce.outbox.rocketmq;

import com.ecommerce.common.outbox.OutboxTransport;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnClass(RocketMQTemplate.class)
@ConditionalOnExpression("${outbox.enabled:false} && ${outbox.relay.enabled:false}")
public class RocketMQOutboxAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(OutboxTransport.class)
    public OutboxTransport rocketMQOutboxTransport(RocketMQTemplate rocketMQTemplate) {
        return new RocketMQOutboxTransport(rocketMQTemplate);
    }
}
```

`ecommerce-outbox-rocketmq` 的 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 注册该自动配置。已核对 Spring Boot 4.2.0：`AutoConfiguration`、`ConditionalOnClass`、`ConditionalOnExpression`、`ConditionalOnMissingBean`、`Bean` 均在 `org.springframework.boot.autoconfigure*` / `org.springframework.context.annotation`；已删除无用的 `ConditionalOnProperty` import。`@ConditionalOnMissingBean(OutboxTransport.class)` 允许服务在测试或特殊环境替换传输实现。

### 3.10 业务模块配置示例

`ecommerce-order` 中新增服务内配置（不放公共模块，因为 topic 属于订单业务契约）：

```java
package com.ecommerce.order.outbox;

import com.ecommerce.common.dto.*;
import com.ecommerce.common.outbox.TopicDescriptor;
import com.ecommerce.common.outbox.TopicRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@Configuration
public class OrderOutboxTopicsConfiguration {

    @Bean
    public TopicRegistry orderOutboxTopics() {
        return TopicRegistry.of(List.of(
                TopicDescriptor.of("order-created", OrderInventoryMessage.class),
                TopicDescriptor.of("order-cancelled", OrderInventoryMessage.class),
                TopicDescriptor.of("order-stock-consumed", OrderInventoryMessage.class),
                TopicDescriptor.of("after-sale-stock-release", OrderInventoryMessage.class),
                TopicDescriptor.of("seckill-stock-release", SeckillStockReleaseMessage.class),
                TopicDescriptor.of("coupon-release", CouponReleaseMessage.class),
                TopicDescriptor.of("recommendation-signal", RecommendationSignal.class),
                TopicDescriptor.of("order-refund-required", CompensationRefundRequest.class),
                TopicDescriptor.of("after-sale-refund-requested", AfterSaleRefundRequest.class)
        ));
    }
}
```

`ecommerce-merchant` 示例：

```java
@Bean
public TopicRegistry merchantOutboxTopics() {
    return TopicRegistry.of(List.of(
            TopicDescriptor.of("merchant-approved", MerchantApprovedMessage.class),
            TopicDescriptor.of("merchant-closed", MerchantClosedMessage.class)
    ));
}
```

其余服务同理（payment 2 个、inventory 2 个、warehouse 2 个、logistics 3 个、product 3 个）。这些 topic 列表应在服务内完成一次迁移核对：用上文字节清单与 `grep` 的 `outbox*.enqueue` 结果对照，确保没有遗漏；如果存在历史遗留 topic，优先级是先查数据库和日志确认，再决定加入注册表或清理。

---

## 4. 类图与执行流程

### 4.1 类图

```mermaid
classDiagram
    direction LR

    class OutboxLease {
        <<record>>
        +Long messageId
        +LocalDateTime leaseUntil
        +int retryCount
    }

    class OutboxRelay {
        <<interface>>
        +runOnce() RelayRunResult
    }

    class DefaultOutboxRelay {
        -OutboxService outboxService
        -TopicRegistry topicRegistry
        -OutboxPayloadReader payloadReader
        -OutboxTransport transport
        -int batchSize
        +runOnce() RelayRunResult
        -markPermanent(OutboxLease, String) UpdateOutcome
        -markRetryableFailure(OutboxLease, String) UpdateOutcome
    }

    class OutboxRelayScheduler {
        -OutboxRelay relay
        +poll()
    }

    class RelayRunResult {
        <<record>>
        +int loaded
        +int claimed
        +int sent
        +int retryableFailed
        +int permanentlyFailed
        +int skipped
        +int leaseLost
        +int stateUpdateErrors
        +hasActivity() boolean
    }

    class OutboxFailureKind {
        <<enumeration>>
        UNKNOWN_TOPIC
        INVALID_PAYLOAD
        PERMANENT_SEND_FAILURE
        RETRYABLE_SEND_FAILURE
        +format(String) String
    }

    class TopicDescriptor {
        <<record>>
        +String topic
        +Class~Object~ payloadType
        +of(String, Class) TopicDescriptor
    }

    class TopicRegistry {
        <<interface>>
        +find(String) Optional~TopicDescriptor~
        +topics() Set~String~
        +of(Iterable~TopicDescriptor~) TopicRegistry
    }

    class DefaultTopicRegistry {
        -Map~String,TopicDescriptor~ byTopic
        +find(String) Optional~TopicDescriptor~
        +topics() Set~String~
    }

    class OutboxTransport {
        <<interface>>
        +send(String, Object)
    }

    class OutboxPayloadReader {
        <<interface>>
        +read(String, Class) Object
    }

    class OutboxPersistenceException {
        -String operation
        +getOperation() String
    }

    class OutboxSendException {
        +OutboxSendException(String)
        +OutboxSendException(String, Throwable)
    }

    class OutboxPermanentSendException {
        +OutboxPermanentSendException(String)
        +OutboxPermanentSendException(String, Throwable)
    }

    class InvalidOutboxPayloadException {
        -String payloadType
        +getPayloadType() String
    }

    class OutboxService {
        <<interface>>
        +enqueue(...)
        +recordCompleted(...)
        +loadPendingBatch(int) List~OutboxMessage~
        +markSending(OutboxMessage) Optional~OutboxLease~
        +markSent(OutboxLease) boolean
        +markFailed(OutboxLease, String) boolean
        +markPermanentlyFailed(OutboxLease, String) boolean
        +queryMessages(...)
        +summarize(...)
        +retryMessage(Long) boolean
        +retryBatch(...) int
    }

    class OutboxServiceImpl {
        -OutboxMapper outboxMapper
        -OutboxPayloadSerializer serializer
        +markSending(OutboxMessage) Optional~OutboxLease~
        +markSent(OutboxLease) boolean
        +markFailed(OutboxLease, String) boolean
        +markPermanentlyFailed(OutboxLease, String) boolean
        -leaseGuard(OutboxLease) LambdaUpdateWrapper
        -persist(String, Supplier) T
    }

    class OutboxMessage {
        +Long id
        +String aggregateType
        +String aggregateId
        +String topic
        +String payloadJson
        +Integer status
        +Integer retryCount
        +Integer maxRetryCount
        +LocalDateTime nextRetryAt
        +String lastError
    }

    class RocketMQOutboxTransport {
        -RocketMQTemplate rocketMQTemplate
        +send(String, Object)
    }

    class OutboxRelayAutoConfiguration {
        +outboxPayloadReader(JsonMapper) OutboxPayloadReader
        +outboxRelay(...) OutboxRelay
        +outboxRelayScheduler(OutboxRelay) OutboxRelayScheduler
    }

    class RocketMQOutboxAutoConfiguration {
        +rocketMQOutboxTransport(RocketMQTemplate) OutboxTransport
    }

    OutboxRelayScheduler --> OutboxRelay
    DefaultOutboxRelay ..|> OutboxRelay
    DefaultOutboxRelay --> OutboxService
    DefaultOutboxRelay --> TopicRegistry
    DefaultOutboxRelay --> OutboxPayloadReader
    DefaultOutboxRelay --> OutboxTransport
    DefaultOutboxRelay ..> RelayRunResult
    DefaultOutboxRelay ..> OutboxLease
    DefaultOutboxRelay ..> OutboxFailureKind
    OutboxService ..> OutboxLease
    OutboxService ..> OutboxMessage
    OutboxServiceImpl ..|> OutboxService
    OutboxServiceImpl --> OutboxMapper
    OutboxServiceImpl --> OutboxMessage
    OutboxServiceImpl ..> OutboxLease
    OutboxServiceImpl ..> OutboxPersistenceException
    RocketMQOutboxTransport ..|> OutboxTransport
    RocketMQOutboxTransport --> RocketMQTemplate
    RocketMQOutboxTransport ..> OutboxSendException
    OutboxPermanentSendException --|> OutboxSendException
    OutboxRelayAutoConfiguration ..> DefaultOutboxRelay
    OutboxRelayAutoConfiguration ..> OutboxPayloadReader
    OutboxRelayAutoConfiguration ..> OutboxRelayScheduler
    RocketMQOutboxAutoConfiguration ..> RocketMQOutboxTransport
    DefaultOutboxRelay ..> InvalidOutboxPayloadException
    DefaultOutboxRelay ..> OutboxSendException
    DefaultOutboxRelay ..> OutboxPermanentSendException
    DefaultOutboxRelay ..> OutboxPersistenceException
    TopicRegistry ..> TopicDescriptor
    DefaultTopicRegistry ..|> TopicRegistry
```

> 生产代码中 `OutboxMapper`、`OutboxServiceImpl` 与 `OutboxAutoConfiguration` 目前已存在；图中把它们和新增租约/异常类型一起画出，便于看清租约身份与异常边界。

### 4.2 一次 `runOnce()` 的流程（租约闭环）

```mermaid
sequenceDiagram
    participant Sch as OutboxRelayScheduler
    participant Relay as DefaultOutboxRelay
    participant Svc as OutboxService
    participant Reg as TopicRegistry
    participant Reader as OutboxPayloadReader
    participant Tr as OutboxTransport(RocketMQ)
    participant MQ as RocketMQ

    Sch->>Relay: runOnce()
    Relay->>Svc: loadPendingBatch(batchSize)
    Svc-->>Relay: List<OutboxMessage>（候选快照）
    loop each message
        Relay->>Svc: markSending(message)
        alt Optional.empty（CAS 失败/其他实例抢占）
            Svc-->>Relay: Optional.empty()
            Note over Relay: skipped++，不发送
        else 成功获得租约
            Svc-->>Relay: Optional.of(OutboxLease(messageId, leaseUntil, retryCount))
            Note over Relay: 后续所有完成更新只使用该 lease
            Relay->>Reg: find(topic)
            alt topic 未注册
                Relay->>Svc: markPermanentlyFailed(lease, UNKNOWN_TOPIC: ...)
                Svc-->>Relay: boolean（true 计 permanentlyFailed；false 计 leaseLost；OutboxPersistenceException 计 stateUpdateErrors）
            else topic 已注册
                Relay->>Reader: read(payloadJson, payloadType)
                alt InvalidOutboxPayloadException
                    Relay->>Svc: markPermanentlyFailed(lease, INVALID_PAYLOAD: ...)
                    Svc-->>Relay: boolean（同上）
                else 其他 RuntimeException（程序 Bug）
                    Note over Relay: 不捕获，向上抛；中止本轮，不标记毒消息
                else 成功
                    Relay->>Tr: send(topic, payload)
                    alt OutboxPermanentSendException
                        Relay->>Svc: markPermanentlyFailed(lease, PERMANENT_SEND_FAILURE: ...)
                    else OutboxSendException（可重试 MQ）
                        Relay->>Svc: markFailed(lease, RETRYABLE_SEND_FAILURE: ...)
                        Svc-->>Relay: boolean（true 计 retryableFailed；false 计 leaseLost；OutboxPersistenceException 计 stateUpdateErrors）
                    else 其他 RuntimeException（程序 Bug）
                        Note over Relay: 不捕获，向上抛；中止本轮，不伪造分类
                    else 发送成功
                        Relay->>Svc: markSent(lease)
                        Svc-->>Relay: boolean（true 计 sent；false 计 leaseLost；OutboxPersistenceException 计 stateUpdateErrors）
                    end
                end
            end
        end
    end
    Relay-->>Sch: RelayRunResult
```

## 5. Maven 模块依赖关系与循环依赖评估

### 5.1 推荐模块结构

```mermaid
graph TD
    subgraph Libs[公共库]
        common["ecommerce-common<br/>Outbox 核心：OutboxService / OutboxRelay /<br/>TopicDescriptor / TopicRegistry / OutboxTransport 接口<br/>(不依赖 RocketMQ)"]
        adapter["ecommerce-outbox-rocketmq（新增）<br/>RocketMQOutboxTransport + 自动配置<br/>依赖 common + rocketmq-spring-boot-starter"]
    end

    subgraph Biz[启用 Outbox 的业务服务]
        order["ecommerce-order"]
        payment["ecommerce-payment"]
        inventory["ecommerce-inventory"]
        warehouse["ecommerce-warehouse"]
        logistics["ecommerce-logistics"]
        merchant["ecommerce-merchant"]
        product["ecommerce-product"]
    end

    monitor["ecommerce-monitor（现有）<br/>只经 Feign 查询 order/payment 的管理接口<br/>不依赖 adapter"]

    order --> common
    payment --> common
    inventory --> common
    warehouse --> common
    logistics --> common
    merchant --> common
    product --> common
    monitor --> common

    order --> adapter
    payment --> adapter
    inventory --> adapter
    warehouse --> adapter
    logistics --> adapter
    merchant --> adapter
    product --> adapter

    adapter --> common
```

### 5.2 具体 Maven 变更

1. 根 `pom.xml`：
   - 在 `<modules>` 中增加 `<module>ecommerce-outbox-rocketmq</module>`（放在 `ecommerce-common` 之后）。
   - 在 `<dependencyManagement>` 中登记 `com.ecommerce:ecommerce-outbox-rocketmq:${project.version}`，与 `ecommerce-common` 的现有管理方式一致。
2. `ecommerce-common`：
   - 只增加 Java 类与自动配置注册；**不**添加 `rocketmq-spring-boot-starter` 依赖。
   - 现有 `spring-boot-starter-web` 已提供 `@Scheduled`、`@ConfigurationProperties`、`@ConditionalOnProperty` 等所需上下文（以项目现有依赖为准；如某注解缺失，只补 `spring-boot` 的最小依赖，不引入 MQ）。
3. 新模块 `ecommerce-outbox-rocketmq`：
   - 依赖 `ecommerce-common`、`org.apache.rocketmq:rocketmq-spring-boot-starter`、`lombok`（如需）。
   - 提供 `RocketMQOutboxTransport` 与 `RocketMQOutboxAutoConfiguration`。
   - 不依赖任何业务模块，不引入数据库/MyBatis 依赖。
4. 七个业务服务模块：
   - 增加对 `ecommerce-outbox-rocketmq` 的依赖（仅用于 Outbox 的服务；`monitor` 等不需要）。
   - 已有 `rocketmq-spring-boot-starter` 可以保留给消费者/`RocketMQTemplate` 使用；不要求删除。
   - 各服务新增一个 `TopicRegistry` 配置类；原先的 `*OutboxPublisher` 类在迁移完成后删除。
5. `ecommerce-monitor` 与无 Outbox 的模块（`gateway`、`auth`、`file`、`user`、`knowledge` 等）：
   - 不需要任何新依赖，也不会加载 Relay 自动配置（缺少 `outbox.relay.enabled=true` / `OutboxTransport`）。

### 5.3 循环依赖评估

| 检查维度 | 结论 | 说明 |
|---|---|---|
| Maven 模块依赖 | 无环 | `business → common`、`business → adapter`、`adapter → common`；`common` 不反向依赖 adapter 或任何业务模块。禁止让 common 引入 adapter 或 RocketMQ starter（除了会导致反向依赖，也会污染不需要 MQ 的服务）。 |
| Maven reactor / test-scope | 无新增环 | 现有 `ecommerce-order` 对 inventory/payment 的 test-scope 依赖不变；新模块只依赖 common，不涉及业务模块。 |
| Spring Bean 依赖 | 无环 | `OutboxRelayScheduler → OutboxRelay → {OutboxService, TopicRegistry, OutboxPayloadReader, OutboxTransport}`；`TopicRegistry` 由业务配置提供，不依赖 Relay；`OutboxService` 只依赖 Mapper/Serializer。 |
| Spring 自动配置顺序 | 无环但需注意顺序 | `OutboxRelayAutoConfiguration` 使用 `@AutoConfigureAfter(OutboxAutoConfiguration.class)` 确保 `OutboxService` 已注册；`OutboxTransport` 由启动类路径上的用户配置或 adapter 自动配置提供，作为 Bean 注入，不要求配置类之间有编译期依赖。 |
| 包内分层 | 无环 | `DefaultOutboxRelay` 不依赖 Spring/RocketMQ；`OutboxRelayScheduler` 是 Spring 适配层；`RocketMQOutboxTransport` 实现接口。common 内不出现 `com.ecommerce.outbox.rocketmq` 或业务包 import。 |
| 如果后续做候选 08（契约拆分） | 需保持约束 | 如果新建 `order-api` 等契约模块，它们只依赖 common（或纯 Java），不能依赖 implementation；`ecommerce-outbox-rocketmq` 仍只依赖 common，保持 DAG。 |

### 5.4 为什么不在 `ecommerce-common` 直接依赖 RocketMQ

对比两个方案：

| 方案 | 优点 | 问题 |
|---|---|---|
| A. 在 common 增加 optional RocketMQ 依赖并放 `RocketMQOutboxTransport` | 少一个模块 | common 源码 import RocketMQ；所有服务编译期都需要能解析该可选依赖；版本升级、依赖冲突和自动配置条件耦合在公共模块中 |
| B. 新增 `ecommerce-outbox-rocketmq`（推荐） | common 保持纯抽象；不启用 Outbox 的服务完全无感；适配器可独立版本和测试 | 多一个很小的 Maven 模块，需要在七个服务 pom 各加一条依赖 |

推荐 B。若团队坚持不新增模块，退路是每个服务放一个 15 行的 `RocketMQOutboxTransport` 类；但这样会重新引入七份适配器实现，与本次去重目标相悖。

---

## 6. 每个服务拥有自己的 Outbox 数据库：约束与实现方式

当前事实（已核对 `application.yml`）：

- `ecommerce-order` → `jdbc:mysql://localhost:3306/ecommerce_order`
- `ecommerce-payment` → `ecommerce_payment`
- `ecommerce-inventory` → `ecommerce_inventory`
- `ecommerce-warehouse` → `ecommerce_warehouse`
- `ecommerce-logistics` → `ecommerce_logistics`
- `ecommerce-merchant` → `ecommerce_merchant`
- `ecommerce-product` → 各自独立库（product 模块同样启用 Outbox）

设计保证：

1. `OutboxService`、`OutboxMapper`、`message_outbox` 表继续留在每个服务自己的模块/数据库中；`@MapperScan(basePackageClasses = OutboxMapper.class)` 使用当前服务的 `DataSource`，不新增数据源、不引入跨服务 Mapper。
2. `OutboxRelay` 是普通 Java 类，不持有数据库连接池或 JDBC URL；它在每个服务的 Spring 容器内运行，调用本地 `OutboxService`。`ecommerce-outbox-rocketmq` 只是发送适配库，不包含数据库访问。
3. 不提供“统一 Outbox 查询远程服务”或“中心 Outbox 数据库”；`ecommerce-monitor` 仍通过既有 Feign 接口查询订单/支付各自的 Outbox。
4. 不需要为 Relay 设计新的数据库表或列；沿用现有 `message_outbox` DDL 和索引 `idx_outbox_status_retry(status, next_retry_at)`。`markPermanentlyFailed` 使用已有列 `status`、`retry_count`、`last_error`。
5. 各服务的事务边界不变：`enqueue` 在业务本地事务中执行；Relay 的 `markSending/markSent/markFailed/markPermanentlyFailed` 是独立的短更新，**Relay 批次方法不能加 `@Transactional`**，否则网络发送期间会长时间持有数据库事务/行锁，并导致租约语义失真。

---

## 7. 多实例部署、租约竞争、重复发送与毒消息

### 7.1 多实例部署与租约竞争

Relay 运行在每个服务的每个副本中，同服务的多个副本共享该服务自己的数据库和 `message_outbox` 表。租约的领取、发送与完成更新使用明确的 `OutboxLease` 身份闭环：

1. **发现候选**：每个实例按固定延迟调用 `loadPendingBatch(batchSize)`，SQL 查询 `status IN (PENDING, FAILED, SENDING) AND next_retry_at <= now AND retry_count < max_retry_count ORDER BY id LIMIT batchSize`（MyBatis-Plus 分页实现，不 count）。索引 `idx_outbox_status_retry` 支持该扫描。多实例可能读到相同的候选行，这是设计允许的，最终由下一步 CAS 决定归属。
2. **抢占并获取租约**：对每条消息调用 `Optional<OutboxLease> markSending(message)`，CAS 条件包含：
   - `id = message.id`
   - `status = message.status`（候选为 PENDING/FAILED/SENDING）
   - `retry_count = message.retryCount`
   - `next_retry_at = message.nextRetryAt`（加载时的旧值）
   - `status IN (0, 3, 1)` 且 `next_retry_at <= now` 且 `retry_count < max_retry_count`
   - SET `status = SENDING`，`next_retry_at = leaseUntil`（`now + 120s` 截断到秒）
   只有一个实例 `update == 1`，返回 `Optional.of(new OutboxLease(message.id, leaseUntil, message.retryCount))`；其他实例返回 `Optional.empty()`，Relay 计入 `skipped` 并不发送。`markSending` 不修改入参 `message`；如果数据库持久化失败抛 `OutboxPersistenceException`，Relay 向上抛并中止本轮，不伪造计数。
3. **使用同一租约完成更新**：Relay 将返回的 `OutboxLease lease` 传入 `markSent(lease)`、`markFailed(lease, error)`、`markPermanentlyFailed(lease, error)`。三个方法的 WHERE 都校验 `id = lease.messageId` + `status = SENDING` + `next_retry_at = lease.leaseUntil` + `retry_count = lease.retryCount`，并返回 `update == 1`。如果租约过期并被新实例重领，新实例写入不同的 `leaseUntil`；旧实例使用旧 `OutboxLease` 的更新命中 0 行，返回 `false`，计入 `leaseLost`，不会覆盖新状态，也不能误认为成功。
4. **租约过期回收**：现有 `loadPendingBatch` 会包含 `status=SENDING AND next_retry_at <= now` 的过期行；新实例重新执行 `markSending` 时 CAS 条件包含旧 `next_retry_at`/`retry_count`/`status`，成功后获得新的 `leaseUntil`。同一秒两个实例竞争时，数据库条件更新只有一个成功。
5. **租约期限与 RocketMQ 发送超时（已核对依赖源码与配置）**：
   - 当前 `SEND_LEASE_SECONDS = 120`；
   - 项目 `pom.xml` 使用 `rocketmq-spring-boot-starter 2.3.6`，其父 POM 指定 `rocketmq-client 5.3.2`；
   - `RocketMQProperties.Producer.sendMessageTimeout` 默认 `3000` 毫秒，`org.apache.rocketmq.client.producer.DefaultMQProducer.sendMsgTimeout` 默认也是 `3000` 毫秒；`RocketMQTemplate.syncSend(String destination, Object payload)` 使用 `producer.getSendMsgTimeout()`；
   - 7 个服务的 `application.yml` 均未设置 `rocketmq.producer.send-message-timeout`，因此单次 `syncSend` 默认超时为 3 秒，远小于 120 秒租约；
   - 后续若调整 `rocketmq.producer.send-message-timeout`，必须保证发送超时显著小于租约（建议 <= 租约的一半）；批次内逐条发送，每条消息的租约从各自 `markSending` 开始计算，不随批次总耗时累加。
6. **适用条件**：同库所有应用实例使用同一固定偏移时区及一致的 JDBC DATETIME 映射，不采用会回拨的本地墙钟时区。部署需验证时钟同步并避免运行期间钟表跳变。若单实例相对基准时钟的最大误差为 S，领取到完成的正常耗时预算为 D（含转换、发送、线程停顿和 DB 更新），保守条件为 `D + 2*S + 1s < 120s`，其中 1 秒是精度余量。生产配置要以实际偏差和端到端耗时核验；3 秒 producer 默认值仅覆盖发送预算的一部分。
7. **秒级凭据的限制**：同一快照争抢由 CAS 保证单一赢家，直接从过期 SENDING 重领时新截止值至少比旧值晚 120 秒。快速时钟可能提前回收，慢钟或回拨可能延迟回收。如果时钟大幅回拨，且消息经人工重置回到 PENDING 并重用原重试计数，下一次领取可能复用同一截止秒（ABA）。完成 CAS 比对计数可挡住部分旧快照，但人工重试会清零，仍需满足时钟条件。所有写入必须经过现有状态接口，禁止对仍有效的 SENDING 强制重置，也禁止在完成后重放旧租约。若无法约束目标时钟，暂停多实例启用并重新评审时间源或独立租约代际标识；该时间戳仅用于条件更新，无法撤回先前已经发生的 MQ 发送。
8. **迁移期约束**：同一张表只保留一种轮询入口。切换发布按 Phase 4/5/6 的 Recreate 或 stop-old/deploy-new/start-new 执行。消费者继续处理至少一次投递可能产生的重复。


### 7.2 重复发送场景与消费者要求

| 场景 | 行为 | 说明 |
|---|---|---|
| 两个实例同时加载到 PENDING 消息 | 只有一个 `markSending` 返回非空 `OutboxLease` | 另一个返回 `Optional.empty()`，`skipped`，不发消息 |
| 实例 A 发送成功，但 `markSent(lease)` 前崩溃 | 租约 120s 后实例 B 重新领取并重发 | 至少一次；消费者必须幂等 |
| 实例 A `syncSend` 已到 broker，但 `markSent(lease)` 抛 `OutboxPersistenceException` | Relay 计入 `stateUpdateErrors`，不调用 `markFailed`；租约到期后重发 | 避免误判为发送失败；会重复一次，消费者幂等 |
| 实例 A 发送耗时超过租约，实例 B 重新领取并发送 | 两个实例都可能发送成功；A 的 `markSent(oldLease)` 更新 0 行返回 false | 旧实例计入 `leaseLost` 而不计 `sent`；因为新实例的 `leaseUntil` 不同，旧租约无法覆盖新状态 |
| 实例 A 发送成功后 `markSent(oldLease)` 返回 false | A 计入 `leaseLost`，不记成功、不改状态；新租约持有者决定后续 | 防止旧实例误报成功/覆盖新实例状态 |
| 实例 A 发送超时/失败，调用 `markFailed(lease, error)` | 按指数退避下一次重试 | 可能 broker 已收到但客户端没收到 ack，重试产生重复 |
| 管理员对 FAILED 消息调用重试 | 重置为 PENDING 并清零重试计数/错误，重新投递 | 若失败前已部分发出，也可能重复；`retryBatch` 不得复活 SENT |
| RocketMQ 自身重试/重复投递 | 消费端可能多次收到同一条消息 | 消费者幂等必须覆盖 |

**消费者必须承担的幂等责任：**

- 同一条 `OrderInventoryMessage` 等消息可能被重复投递，消费者必须按业务键/事件日志做幂等；
- 现有消费者已有多数幂等基础：inventory 的 `inventory_event_log` 唯一键 `(topic, order_no)` + `inventory_order_lock` 行锁；order 的条件状态迁移 `transitionStatus`、发货占用租约、会员/物流事件按状态处理；payment 的 Outbox 查询去重、退款流水与支付状态校验；member 的业务锁（`finance.lockOrder`）、业务唯一键（`bizKey`）；logistics 的 `OutboundShippedConsumer` 检查状态，重复 `outbound-shipped` 不会重复推进到 DISPATCHED。
- 注意：`warehouse` 的 `warehouse-stock-changed` 目前没有消费者（候选 06 会处理）；Relay 仍按现有行为发送，不改变这一点。本次不修改消费者实现。

### 7.3 毒消息处理与异常处理矩阵

| 类型 | 识别方式 | Relay 行为 | 错误码/`last_error` 前缀 | 后续处理 |
|---|---|---|---|---|
| **未知 topic** | `TopicRegistry.find(topic)` 为空 | `markPermanentlyFailed(lease, ...)`，`status=FAILED`、`retry_count=max_retry_count`；继续处理下一条；仅当更新返回 true 时 `permanentlyFailed++` | `UNKNOWN_TOPIC: <topic>` | 不自动重试；管理端可见；修复注册表后人工 retry |
| **空输入 / JSON null / 坏 JSON / 类型不匹配** | `OutboxPayloadReader.read` 抛 `InvalidOutboxPayloadException`（见第 3.5 节的输入异常白名单） | `markPermanentlyFailed(lease, INVALID_PAYLOAD: ...)`，继续下一条 | `INVALID_PAYLOAD: <topic>` | 修复代码部署后人工 retry；需先修复 `retry_count` 重置 bug 才能重投 |
| **Payload Reader 程序 Bug** | `read` 抛非 `InvalidOutboxPayloadException` 的 `RuntimeException` | **不捕获、不标记毒消息**；向上抛中止本轮 | 无 | 调度器记录 unexpected failure；租约到期后重试；需修代码 |
| **Transport 明确永久失败** | `send` 抛 `OutboxPermanentSendException` | `markPermanentlyFailed(lease, PERMANENT_SEND_FAILURE: ...)`，继续下一条 | `PERMANENT_SEND_FAILURE: <detail>` | 人工修复/清理后 retry |
| **MQ 临时故障**（broker 不可用、超时、连接失败） | 适配器对未确认结果或检查型发送异常抛 `OutboxSendException` | `markFailed(lease, RETRYABLE_SEND_FAILURE: ...)`：`retry_count+1`、指数退避（5s 起，最大 300s，最多 20 次）；继续下一条 | `RETRYABLE_SEND_FAILURE: <detail>` | 达到上限后不再自动拉取，管理端人工重试；至少一次可能重复 |
| **Transport 程序 Bug** | `send` 抛非 `OutboxSendException` 的 `RuntimeException`（如 `IllegalArgumentException`、NPE） | **不捕获、不标记失败**；向上抛中止本轮 | 无 | 调度器记录 unexpected failure；租约到期后重试；需修代码 |
| **状态更新持久化异常** | `markSent`/`markFailed`/`markPermanentlyFailed` 抛 `OutboxPersistenceException` | 记录日志；`stateUpdateErrors++`；不把已发送消息立即改判失败；不增加成功/失败分类计数 | 原有 `last_error` 保持 | 租约到期后自动重投（至少一次）；若持续 DB 故障由调度器下轮继续 |
| **状态更新程序 Bug** | 状态更新抛非 `OutboxPersistenceException` 的 `RuntimeException` | **不捕获**；向上抛中止本轮，不归类为 DB 异常 | 无 | 调度器记录 unexpected failure；需修代码 |
| **CAS 更新返回 false** | 上述状态更新影响 0 行 | 不重试、不覆盖；`leaseLost++` | 原有行状态由新租约持有者管理 | 观察日志/指标即可 |
| **`markSending` 持久化异常/程序异常** | 调用 `markSending` 抛异常 | 向上抛出，Relay 中止本轮，不计数；不伪造成功/失败 | 无 | 调度器区分持久化/未预期错误并记录 |

关键的队头阻塞修复：

- 旧 `MerchantOutboxPublisher` 对未知 topic 直接 `continue`，既不改变状态也不推进重试，导致该行每次都被 `loadPendingBatch` 按 id 优先取出，占用批次容量；若毒消息多到超过 batchSize，会饿死后续正常消息。
- Relay 对未知 topic 先取得 `OutboxLease` 再标记永久失败（`status=FAILED + retry_count=max`）；下一轮 `loadPendingBatch` 的 `retry_count < max_retry_count` 过滤掉它，最多占用一轮批次名额，不会永久阻塞。
- 对永久失败日志应包含 messageId/topic/aggregateType/aggregateId 和简短 error，便于告警；不打印完整 payload，避免敏感数据泄漏。可选的后续增强是增加计数器指标（`outbox_relay_permanently_failed_total`），但本次不强制引入监控依赖。

### 7.4 现有 `retryMessage` / `retryBatch` 修复对毒消息闭环的影响

旧逻辑缺陷（见 1.4）：`retryResetUpdate` 使用实体设置 `status=PENDING`、`lastError=null`、`nextRetryAt=now`；按 MyBatis-Plus 3.5.18.1 默认 `NOT_NULL` 更新策略，null 字段和未赋值的 `retry_count` 都不进入 SET。对已经 `retry_count == max_retry_count` 的耗尽/永久失败消息，重置后仍被 `retry_count < max_retry_count` 排除，管理端“重试”实际无效。此外 `retryBatch` 对 `status=SENT` 没有拦截，会把已发送记录重置成 PENDING 再次发送。

修复后：

- `retryMessage(id)` 与 `retryBatch(...)` 显式 `SET retry_count = 0, last_error = NULL, status = PENDING, next_retry_at = NOW()`；
- 管理员修复注册表/代码后可以对永久失败消息重投；
- `retryMessage` 只允许 PENDING/FAILED（与现状一致）；`retryBatch` 只允许 `status` 为 null（PENDING/FAILED）、PENDING、FAILED、过期 SENDING；`status=SENT` 或其他非法值抛 `IllegalArgumentException`，不执行任何更新；
- `limit` 上限 100、必须有至少一个过滤条件保持不变；
- 测试必须用真实 MySQL（或可验证 SQL 参数的测试）断言 `retry_count` 与 `last_error` 实际被清零，并用真实执行验证 `retry_count < max_retry_count` 条件恢复可拉取；不能只断言实体字段为 null。

### 7.5 本次不改变的顺序语义

- 同一服务的消息仍按 `id` 升序逐条处理；多实例下不同实例可能并行处理相邻行，因此**全局严格顺序本来就不存在**。
- Relay 不增加批量重排、优先级队列或按 aggregate 分组排序；保持现有行为，避免引入新的一致性假设。
- 同一聚合（如同一订单）依赖消费者幂等与状态条件迁移，不依赖 Outbox 消费的全局顺序。

---

## 8. 分阶段迁移方案

> 原则：一次只让一个服务从旧 Publisher 切换到 Relay；Phase 1-3 不改变任何旧 Publisher 的运行行为；Phase 4-5 每个服务切换时使用服务级开关，并确保**旧 Publisher 与新 Relay 不会同时轮询同一张 `message_outbox` 表**；全程保留回滚路径。不修改任何业务事务边界、topic 名称、payload 结构或消费者。

### Phase 0：现状核对和基线（无代码变更）

1. **基于真实代码建立 topic 基线**：
   - 在第 1.3 节 23 个 topic 注册项基础上，逐服务再次执行：
     ```bash
     grep -rn "\.enqueue(\|\.recordCompleted(" <module>/src/main/java
     ```
   - 确认每个服务没有动态 topic、没有遗漏 payload 类型；核对 `recordCompleted("manual-refund-rejected")` 和 cart/seckill 直接发送不进入 Outbox 注册表。
2. **数据库只读盘点**（对 7 个服务的独立库分别执行附录 SQL）：
   - 各 topic/status 分布；是否存在未在当前代码中出现的 topic（历史数据/已废弃 topic）；
   - 是否存在 `retry_count >= max_retry_count` 的耗尽消息、长期 PENDING/SENDING 消息；
   - 记录基线数量，便于切换后对比。
3. **运行配置核对**：
   - 核对每个服务 `outbox.enabled`、`outbox.publisher.batch-size`、`outbox.publisher.fixed-delay-ms`、RocketMQ producer `send-message-timeout`；
   - 已核对当前 yml：batch-size 为 order/logistics/warehouse 50，payment/inventory/merchant/product 20；fixed-delay 均为 5000；均未配置自定义 `send-message-timeout`（默认 3000ms）。
4. **测试与构建基线**：
   - 运行现有全部模块测试并记录通过情况；确认 3 个已有 Publisher 测试与 `OutboxServiceImplTest` 的当前断言；
   - 记录当前 `OutboxServiceImplTest` 中关于 null 字段的断言，将其标记为 Phase 1 需替换为 SQL 级验证。
5. **产出**：每个服务的 topic 清单确认表、基线 SQL 报表、服务切换顺序与负责人清单；如发现未知/耗尽历史消息，先单独制定处理方案，不带着脏数据切换。

### Phase 1：修复 OutboxService（引入 OutboxLease，不引入 Relay）

目标：先让本地状态更新语义和租约身份可靠、可观测，同时让旧 Publisher 能继续编译运行。

1. **修改 `OutboxService` 与 `OutboxServiceImpl`**：
   - 新增 `OutboxLease(Long messageId, LocalDateTime leaseUntil, int retryCount)` 与 `OutboxPersistenceException`；
   - `markSending(OutboxMessage)` 改为返回 `Optional<OutboxLease>`：CAS 成功返回实际写入的 `OutboxLease`，失败返回 `Optional.empty()`；不修改入参 `message`；
   - `markSent(OutboxLease lease)`、`markFailed(OutboxLease lease, String error)`、`markPermanentlyFailed(OutboxLease lease, String error)` 返回 `boolean`；WHERE 统一校验 `id + status=SENDING + next_retry_at=lease.leaseUntil + retry_count=lease.retryCount`；
   - `markSent` 显式 wrapper 写入 `status=SENT, last_error=null`；
   - `markFailed` 显式 wrapper 写入 `status=FAILED, last_error`，用 `lease.retryCount()` 在 Java 计算新计数与退避时间，在一次 CAS UPDATE 中写入两者，见 3.7.3；
   - `markPermanentlyFailed` 显式 wrapper 写入 `status=FAILED, retry_count=max_retry_count, last_error, next_retry_at=now`（应用时钟）；
   - 所有 mapper 调用通过 `persist(...)` 包装：只将 `DataAccessException`/`PersistenceException` 转为 `OutboxPersistenceException`，程序 Bug 原样抛出；
   - `retryMessage` / `retryBatch` 显式 wrapper 重置 `status=PENDING, retry_count=0, last_error=NULL, next_retry_at=now`；
   - `retryBatch` 增加状态白名单校验：`status=null` 仅 PENDING/FAILED；`status=0/3` 对应状态；`status=1` 仅过期 SENDING；`status=2 (SENT)` 或非法值抛 `IllegalArgumentException`；
   - 保留领取 CAS、120 秒租约与退避参数；验收时模拟同秒竞争、时钟偏差与回拨、过期重领和人工重试，使用第 7.1 节的边界。
2. **兼容性处理（旧 Publisher 最小适配）**：
   - 因为 `markSending` 返回类型与 `markSent`/`markFailed` 参数变化，旧 7 个 `*OutboxPublisher` 需在 Phase 1 做最小调用点适配：`Optional<OutboxLease> lease = outboxService.markSending(message); if (lease.isEmpty()) continue; ... outboxService.markSent(lease.get()); ... outboxService.markFailed(lease.get(), ex.getMessage())`；保留 topic 映射、payload、轮询配置及旧版 MQ 返回值判定；发送 try 和完成 UPDATE 分开，`markSent` 抛异常时不能调用 `markFailed`；
   - 更新 `OutboxServiceImplTest`、`OrderOutboxPublisherTest`、`PaymentOutboxPublisherTest`、`InventoryOutboxPublisherTest`：mock `markSending` 返回 `Optional.of(lease)`/`Optional.empty()`，verify 使用 `lease` 调用完成方法；增加 `OutboxLease` 校验与 CAS 0 行/持久化异常/程序异常测试；
   - `retryBatch(status=SENT)` 被拒绝测试；`retryMessage` 重置耗尽行真实 SQL 测试；`markFailed` 退避 Java 边界与 MySQL 落库测试；
   - 建议新增 MySQL 集成测试（Testcontainers 或测试库）验证实际 UPDATE SQL 与租约 WHERE。
3. **验收标准**：
   - 现有业务测试全部通过；旧 Publisher 已在 Phase 1 适配并继续运行；
   - 真实数据库测试证明 `retryMessage`/`retryBatch` 对耗尽行生效，`markFailed` 退避与 Java 公式一致；
   - `retryBatch(status=SENT)` 不修改任何行；
   - `markSent`/`markFailed`/`markPermanentlyFailed` 在 0 行更新时返回 false；使用错误/过期 lease 无法覆盖新租约状态。
4. **不在此阶段做**：不引入 Relay、不修改 topic/payload/消费者、不改表结构。Phase 1 可单独部署；先按报告验收。RocketMQ 状态判定及空注册表、毒消息处理分别在 Phase 3 及 Phase 2 验收。

### Phase 2：实现通用 Relay（`ecommerce-common`，默认关闭）

实际实现保留第 3 节契约。结果按每条候选的单一结局汇总，并在构造时验证两个守恒等式。中断则恢复标记、终止本轮并抛出，未完成的已领取行由原租约回收。装配使用两个属性必须均为 true 的 `@ConditionalOnProperty`，以及 `@AutoConfiguration(after = OutboxAutoConfiguration.class)`。独立的非懒启动检查要求 Registry、Transport 和有效的正数批量及调度配置，覆盖自定义 Relay 与全局懒加载情形。默认 reader 使用项目 `JsonMapper`，只转换 Jackson 输入异常。调度日志及失败日志使用计数、上下文或异常类型及栈帧，避免异常原文本泄漏 payload。

1. 新增公共类型（详见第 3 节）：
   - `TopicDescriptor`、`TopicRegistry`、`DefaultTopicRegistry`；
   - `OutboxSendException`、`OutboxPermanentSendException`、`InvalidOutboxPayloadException`、`OutboxFailureKind`；
   - `OutboxTransport`、`OutboxPayloadReader`（非泛型签名）、`OutboxRelay`、`DefaultOutboxRelay`、`RelayRunResult`；
   - `OutboxPublisherProperties`、`OutboxRelayAutoConfiguration`、`OutboxRelayScheduler`；
   - 自动配置注册到 `ecommerce-common/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`。
2. 保持默认关闭：`outbox.relay.enabled` 缺省为 false；`OutboxRelayAutoConfiguration` 仅在 `outbox.enabled=true && outbox.relay.enabled=true` 时生效。旧 Publisher 在 Relay 未开启时仍运行。
3. 保持依赖边界：`ecommerce-common` 不增加 RocketMQ 依赖；`DefaultOutboxRelay` 不依赖 Spring/RocketMQ/MyBatis；`OutboxPayloadReader` 使用现有 `JsonMapper` bean，按第 3.5 节拒绝空值及输入异常，保留定义或程序异常。
4. 单元测试（见第 9 节）：使用 fake `OutboxService`/`TopicRegistry`/`OutboxPayloadReader`/`OutboxTransport` 覆盖：
   - `markSending` 返回 `Optional<OutboxLease>` / `Optional.empty()` 与入参不修改；
   - 所有完成更新使用同一 `OutboxLease`，CAS false 计 `leaseLost`，持久化异常计 `stateUpdateErrors`；
   - `InvalidOutboxPayloadException` → 永久失败；其他 reader/transport RuntimeException → 透传不归类；`OutboxSendException` → 重试失败；
   - `OutboxPersistenceException` 与程序 Bug 的区分；调度器顶层捕获。
5. 验收标准：公共模块测试通过；旧服务不因新增自动配置产生任何 Bean（默认关闭）；启用时缺 `TopicRegistry` 或 `OutboxTransport`，或 Registry 为空时启动失败；编译通过（Spring Boot 4.2.0 import 完整、无未使用 import）。

### Phase 3：实现 RocketMQ 适配器（新模块 `ecommerce-outbox-rocketmq`）

1. 新建 `ecommerce-outbox-rocketmq` 模块：
   - `RocketMQOutboxTransport implements OutboxTransport`：检查 `SendResult` 状态和模板异常 cause，按第 3.4 节分类；
   - `RocketMQOutboxAutoConfiguration`：条件为 `RocketMQTemplate` 类存在且 `outbox.enabled=true && outbox.relay.enabled=true`，`@ConditionalOnMissingBean(OutboxTransport.class)`；使用 Spring Boot 4.2.0 正确 import（`AutoConfiguration`、`ConditionalOnClass`、`ConditionalOnExpression`、`ConditionalOnMissingBean`、`Bean`）；
   - 注册自动配置文件；根 `pom.xml` 加入 module 与 dependencyManagement。
2. 保持 `ecommerce-common` 不依赖 RocketMQ；服务按需依赖 adapter（Phase 4/5 才逐个加入）。
3. 测试：
   - `RocketMQOutboxTransportTest`：覆盖 `SEND_OK`、三个非 OK 状态、null 结果及状态、检查型发送异常、包装/未包装的程序异常和线程中断；
   - `RocketMQOutboxAutoConfigurationTest`：条件装配、开关关闭、自定义 Transport 覆盖；
   - 不启动真实 RocketMQ。
4. 验收标准：模块独立构建通过；不改变现有任何服务启动行为；Maven 依赖图为 `business → adapter → common`，无环；公共接口/异常语义与 Phase 2 测试一致。

### Phase 4：merchant 试点迁移

选择 `ecommerce-merchant` 作为首个试点（2 个显式 topic、无现有 Publisher 单测、当前存在未知 topic 静默 `continue` 队头缺陷）。

1. **代码准备（同一发布版本）**：
   - 在 `ecommerce-merchant` 增加 `MerchantOutboxTopicsConfiguration`，用 `TopicRegistry.of(...)` 显式注册 `merchant-approved` → `MerchantApprovedMessage`、`merchant-closed` → `MerchantClosedMessage`；
   - `ecommerce-merchant/pom.xml` 增加 `ecommerce-outbox-rocketmq` 依赖；
   - 给旧 `MerchantOutboxPublisher` 添加 `@ConditionalOnProperty(prefix="outbox.relay", name="enabled", havingValue="false", matchIfMissing=true)`，确保 Relay 开启时旧 Publisher Bean 不创建；
   - `application.yml` 保留 `outbox.publisher.*`，增加 `outbox.relay.enabled: true`。
2. **严格单轮询切换流程（关键）**：
   - 先验证旧 Publisher 条件注解在 `outbox.relay.enabled=false` 时仍注册、为 true 时不注册（Spring 上下文测试）；
   - **切流发布使用 Recreate 或 stop-old → deploy-new → start-new**：先停止/缩容旧版本所有 Pod，确认不再有旧 Publisher 在轮询（或直接使用 Recreate 策略，旧 Pod 全部停止后才启动新 Pod），再启动启用 Relay 的新版本；**不得使用 RollingUpdate 让旧 Publisher 与 Relay 混部同时轮询**；
   - 若服务有多副本，先以单副本启动验证一个调度周期，再扩大到正常副本数（同一新版本内部多实例由 CAS 协调）。
3. **验证**：
   - 启动日志确认无旧 Publisher 调度、Relay 调度正常；`TopicRegistry` 包含且仅包含 2 个 topic；
   - 触发商家审核通过/关停，验证消息按原 topic、原 payload 类型发送并被下游消费者处理（auth/notification/product/seckill）；
   - 人工在测试库造未知 topic 消息，验证 `UNKNOWN_TOPIC:` 永久失败、后续消息不被阻塞；
   - 双副本验证同一消息只被一个实例 `markSending` 成功；检查 `message_outbox` 无异常积压。
4. **回滚**：
   - 同样使用 stop-new → deploy-old(`outbox.relay.enabled=false`) → start-old 的方式；旧 Publisher 仍在旧版本中，或保留的旧类条件自动生效；禁止新旧混部轮询；回滚后可用修复后的管理端重试处理已被新 Relay 标记的永久失败消息（新 Relay 标记的 `FAILED + retry_count=max` 旧版本可识别为 exhausted；旧版本本身含 retry bug，需要人工直接修库或先部署 Phase 1 的 `OutboxService` 修复；建议试点回滚版本也包含 Phase 1 修复）。

### Phase 5：其他业务服务逐个迁移

按以下顺序逐个服务完成 Phase 4 同样的动作，**每个服务独立发布、独立开关、独立回滚**：

| 顺序 | 服务 | TopicRegistry 必须显式注册的 topic → payload | 特别注意 |
|---|---|---|---|
| 1（已完成示例） | merchant | `merchant-approved` → `MerchantApprovedMessage`；`merchant-closed` → `MerchantClosedMessage` | 修复未知 topic 队头阻塞；补 Publisher 迁移前缺失的测试 |
| 2 | inventory | `order-stock-reserved` → `OrderInventoryMessage`；`order-paid` → `OrderPaidMessage` | `order-paid` 是库存不足补偿消息，必须显式映射为 `OrderPaidMessage`；保留已有 2 个 Publisher 测试的等价覆盖 |
| 3 | payment | `order-paid` → `OrderPaidMessage`；`order-refunded` → `OrderRefundedMessage` | 删除对包级 3 参数测试构造器的依赖；保留 3 个现有测试的等价覆盖 |
| 4 | logistics | `shipping-dispatched` → `ShippingDispatchedMessage`；`order-delivered` → `OrderDeliveredMessage`；`shipping-exception` → `ShippingExceptionMessage` | 补缺失的 Publisher 契约测试；`OutboundShippedConsumer` 与 `ShippingServiceImpl` 共用 `shipping-dispatched` 映射 |
| 5 | warehouse | `outbound-shipped` → `OutboundShippedMessage`；`warehouse-stock-changed` → `WarehouseStockChangedMessage` | 后者无消费者，仍按原契约发送；补测试 |
| 6 | order | `order-created`、`order-cancelled`、`order-stock-consumed`、`after-sale-stock-release` → `OrderInventoryMessage`；`seckill-stock-release` → `SeckillStockReleaseMessage`；`coupon-release` → `CouponReleaseMessage`；`recommendation-signal` → `RecommendationSignal`；`order-refund-required` → `CompensationRefundRequest`；`after-sale-refund-requested` → `AfterSaleRefundRequest`（共 9 个 topic，不能有默认分支） | 最多 topic；确认 `recordCompleted("manual-refund-rejected")` 不注册；确认 `SeckillOrderCreationService` 与 `OrderServiceImpl` 同 topic 同 payload |
| 7（可选，第七份） | product | `product-created` → `ProductCreatedMessage`；`product-search-sync` → `ProductSearchSyncMessage`；`review-created` → `ReviewCreatedMessage` | 若本轮只做六个目标域，记录其为遗留并在后续按同流程迁移 |

每个服务的固定步骤：

1. 新增本服务 `*OutboxTopicsConfiguration`（注册表精确等于上表；启动测试断言集合相等且无重复）；
2. 服务 pom 添加 `ecommerce-outbox-rocketmq` 依赖；
3. 旧 `*OutboxPublisher` 添加 `outbox.relay.enabled=false` 条件（matchIfMissing=true）；
4. `application.yml` 保留原有 `outbox.publisher.batch-size/fixed-delay-ms`，设置 `outbox.relay.enabled=true`；
5. 运行该模块全部现有测试 + 新增契约/上下文测试（断言 relay=true 时旧 Publisher Bean 不存在，relay=false 时旧 Publisher 存在且 Relay 不存在）；
6. 按 Phase 4 的 stop-old/deploy-new/start-new 单活流程发布；先单副本观察一个固定延迟周期，再扩副本；
7. 验证：TopicRegistry 与真实 topic 集合一致、消息发送类型/JSON 与旧行为一致、无未知 topic 永久失败（除非历史已知）、无积压、消费者正常；
8. 回滚：stop-new → deploy-old 或设置 `outbox.relay.enabled=false`（需保证旧版本可用；同样不能混部双轮询）。

### Phase 6：清理旧 Publisher

1. 所有目标服务（含可选 product）稳定运行且无回滚需求后，删除旧 `*OutboxPublisher` 类及其旧测试（或将其断言迁移到 Relay/注册表测试）；移除仅用于迁移的 `@ConditionalOnProperty` 条件。
2. 保留每个服务的 `TopicRegistry` 配置类作为该域发布契约的显式清单；更新开发文档：新增 topic 必须同时加 descriptor 和契约测试，否则 Relay 会按 `UNKNOWN_TOPIC` 永久失败并告警。
3. 保留 `outbox.relay.enabled` 开关（默认值可根据发布习惯在 Phase 6 决定，建议保留显式配置，避免意外启用）；不改变 `outbox.publisher.*` 配置键。
4. 可选后续（非本候选强制）：为 Relay 增加 Micrometer 指标；统一订单/支付的管理端 Outbox VO/接口；处理 `warehouse-stock-changed` 无消费者（候选 06）。不在本次顺手改动消费者。

### 8.7 回滚策略（跨阶段）

- **Phase 1 回滚**：Phase 1 是状态更新正确性修复，回滚需恢复旧 `OutboxService` 实现；由于未改表结构、未改 topic/payload，回滚安全，但已重置的耗尽消息仍可被旧版本读取（旧版本 retry 仍有 bug，需人工关注）。
- **Phase 2/3 回滚**：公共模块/适配器模块默认关闭；直接回退依赖版本即可，不影响运行中的旧 Publisher。
- **Phase 4/5 单服务回滚**：
  1. 停止该服务新版本全部副本（保证 Relay 不再轮询）；
  2. 部署/启动旧版本（旧 Publisher；旧版本若无 Phase 1 修复，注意重试字段 bug）；
  3. 确认只有旧 Publisher 存在、无 Relay Bean/调度；检查期间被新 Relay 标记为永久失败的行（如 `UNKNOWN_TOPIC`）——修复后人工重试或按基线 SQL 识别；
  4. 回滚全程禁止新旧版本混部轮询同一服务数据库。
- **数据影响**：Relay 只写 `message_outbox` 既有列（`status`、`retry_count`、`last_error`、`next_retry_at`），不新增表/列；回滚无需数据库迁移。`retryBatch` 修复后不能再复活 SENT 消息，回滚前后均安全。

---

## 9. 完整测试方案

### 9.1 本轮新增/变更测试清单（租约闭环、异常分类、自动配置、管理端重试）

| # | 场景 | 测试方法 | 预期结果 |
|---|---|---|---|
| 1 | `OutboxLease` 构造校验 | 传入 null messageId / null leaseUntil、非整秒 leaseUntil 或负 retryCount | 抛 `IllegalArgumentException`；合法值正常持有 |
| 2 | `markSending` 返回实际租约 | 真实 MySQL 或可验证 wrapper 的 mock：PENDING 行调用 `markSending(message)` | 返回 `Optional.of(lease)`；`lease.messageId == message.id`；`lease.leaseUntil` 等于数据库写入的 `next_retry_at`（截断到秒）；入参 `message` 字段**不被修改** |
| 3 | `markSending` CAS 失败 | 预置状态/retry_count/next_retry_at 任一不匹配，或另一实例已抢占 | 返回 `Optional.empty()`；不修改行；Relay `skipped++`，不调用 reader/transport |
| 4 | `markSending` 持久化异常 / 程序异常 | ① mapper 抛 `DataAccessException`/`PersistenceException`；② mapper 抛 `IllegalStateException`/NPE | ① 包装为 `OutboxPersistenceException` 向上抛；② 原样抛出（不包装为持久化异常）；`runOnce` 中止本轮、不返回伪造结果、不增加任何计数 |
| 5 | 完成更新 WHERE 使用租约与计数 | mock 捕获 `LambdaUpdateWrapper` 的 SQL 片段/参数；真实 MySQL 执行 `markSent(lease)`、`markFailed(lease, ...)`、`markPermanentlyFailed(lease, ...)` | WHERE 必须包含 `id`、`status=SENDING`、`next_retry_at=lease.leaseUntil`、`retry_count=lease.retryCount` 四个条件；正确的 lease 影响 1 行返回 true |
| 6 | 旧实例使用过期租约不能覆盖新实例状态 | MySQL：实例 B 重新 `markSending` 得到新 `leaseUntil`；实例 A 用旧 `OutboxLease` 调 `markSent`/`markFailed`/`markPermanentlyFailed` | A 的调用影响 0 行返回 false；B 写入的新状态/新租约保持不变；不要出现旧实例把 SENT/FAILED 覆盖新状态 |
| 7 | `markSent` 结果与计数 | 当前 lease / 已被替换的 lease / mapper 抛持久化异常 | 正常：true、`status=SENT`、`last_error=NULL`、`sent++`；已被替换：false、`leaseLost++`、不增加 `sent`、不调用 `markFailed`；持久化异常：`stateUpdateErrors++`、不增加 `sent`、不调用 `markFailed` |
| 8 | `markFailed` 使用租约且原子退避 | MySQL：对 `retry_count=0/1/8/19` 的 SENDING 行用正确 lease 调用 `markFailed(lease, "RETRYABLE_SEND_FAILURE: mq down")` | 返回 true；`status=FAILED`、`retry_count` 变为 1/2/9/20、`last_error` 含错误码、`next_retry_at` 延迟与现有 Java `retryDelaySeconds(nextCount)` 完全一致；旧 lease 返回 false 且不改行 |
| 9 | `markPermanentlyFailed` 使用租约 | MySQL：持有 lease 调用，另测旧 lease | 正确 lease：`status=FAILED`、`retry_count=max_retry_count`、`last_error` 带 `UNKNOWN_TOPIC:`/`INVALID_PAYLOAD:` 等前缀；`loadPendingBatch` 不再返回；旧 lease 返回 false 不覆盖新状态 |
| 10 | `OutboxServiceImpl` 持久化异常边界 | mock mapper 抛 `DataAccessException`、`PersistenceException`、`IllegalArgumentException`、`NullPointerException` | 前两者包装为 `OutboxPersistenceException`（保留 operation 与 cause）；后两者原样抛出，不归类为数据库异常 |
| 11 | `OutboxPayloadReader` 异常分类 | ① Java null、空白、JSON null、JSON 空字符串、非法 JSON、尾随 token、类型不匹配；② fake reader 抛 `NullPointerException` 或 mapper 报定义错误 | ① 抛 `InvalidOutboxPayloadException`，Relay 标记 `INVALID_PAYLOAD` 永久失败；② 非该异常向上抛中止本轮，不调用 `markPermanentlyFailed`，不计任何分类计数 |
| 12 | `RocketMQOutboxTransport` 异常分类 | mock `syncSend` 返回四种状态、null 结果、null 状态，或抛检查型发送异常的包装、程序异常、中断的包装 | 只有 `SEND_OK` 正常返回；其他结果或检查型发送故障走 `OutboxSendException`；程序异常传播，中断恢复标记并传播 |
| 13 | Relay 发送异常分类 | fake transport 分别抛 `OutboxPermanentSendException`、`OutboxSendException`、`RuntimeException`（程序 Bug） | 永久：使用 lease 调 `markPermanentlyFailed`；可重试：使用 lease 调 `markFailed`；程序 Bug：异常向上抛，**不**调用任何完成更新，不增加成功/失败分类计数 |
| 14 | Relay 正常路径与计数不变量 | fake `OutboxService`/`TopicRegistry`/`OutboxPayloadReader`/`OutboxTransport` 构造混合批次（成功、临时失败、永久失败、lease 丢失、持久化异常、skipped） | 所有完成更新调用都传入 `markSending` 返回的同一个 `OutboxLease`；正常返回时 `claimed == sent + retryableFailed + permanentlyFailed + leaseLost + stateUpdateErrors`；`loaded == claimed + skipped` |
| 15 | 未知 topic 不阻塞后续消息 | 批次含 id 较小的未知 topic + 正常消息；fake `markSending` 返回各自 lease | 未知 topic 用其 lease 标记永久失败一次；同批下一条正常发送；下一轮不再拉取毒消息 |
| 16 | 调度器顶层异常隔离 | fake `OutboxRelay.runOnce` 抛 `OutboxPersistenceException`；另一个场景抛 `IllegalStateException` | 两种情况都被捕获并记录日志（日志文案区分 persistence failure 与 unexpected/program bug）；调度线程不退出；下一轮仍执行 |
| 17 | `retryMessage` 重置耗尽消息 | MySQL：插入 `status=FAILED, retry_count=20, last_error='x'` 调用 `retryMessage` | 返回 true；行变为 `status=PENDING, retry_count=0, last_error=NULL, next_retry_at<=now`；随后 `loadPendingBatch` 可拉取 |
| 18 | `retryBatch` 状态白名单与重置 | MySQL：构造 PENDING/FAILED/过期 SENDING/SENT 行，分别调用 `retryBatch(status=null/0/1/3/2/99)` | null/0/1/3 按语义更新并清零 retry_count/last_error；`status=2 (SENT)` 与 99 抛 `IllegalArgumentException`，`outboxMapper.update` 未被调用，SENT 行保持 SENT；非法 filter/limit 抛参数异常 |
| 19 | `retryBatch` 批量重试失败返回行为 | 服务层：合法请求无可重试行；持久化异常 | 无可重试行：返回 0、不抛异常；持久化异常：抛 `OutboxPersistenceException`，单条 UPDATE 不部分更新 |
| 20 | 管理端 Controller 契约（订单/支付） | MockMvc：`POST /outbox/retry-batch` 分别传 `status=2`、`status=99`、缺过滤、`limit=0/101`、合法 `status=null/0/1/3`、合法但无匹配行、service 抛持久化异常 | 非法参数/状态：HTTP 400，`code=400`，service 不执行更新（控制器校验或服务校验经 GlobalExceptionHandler 映射）；合法有行：HTTP 200，`data=影响行数`；合法无行：HTTP 200，`data=0`；持久化异常：HTTP 500，`code=500`（不泄露 SQL）；`retryMessage` 200 data=1/0 |
| 21 | 自动配置与互斥 Bean | `ApplicationContextRunner`：relay=false/true；缺 `TopicRegistry`、空注册表、缺 `OutboxTransport`，包括覆盖默认 Relay 和全局懒加载；旧 Publisher 条件；adapter 模块开启/关闭；自定义 Transport Bean | relay=false 仅旧 Publisher；relay=true 仅 Relay/Scheduler 与 adapter transport，旧 Publisher Bean 不存在；缺依赖或空注册表启动失败；自定义 Transport 不被覆盖；Spring Boot 4.2 注解 import 全部可编译 |
| 22 | 多实例并发与租约回收 | MySQL + 两个 Relay 实例（fake transport） | 每条消息只被一个实例拿到 `OutboxLease`；无崩溃/租约过期时发送总次数为 N；预置过期 SENDING 行可被重新领取；旧 `OutboxLease` 完成更新 0 行 |
| 23 | 发送成功但状态更新失败/租约过期重发 | MySQL + fake transport：发送后不标记、等待/预置过期租约 | 另一实例重发；总发送次数 >=1 且最终 SENT；验证对应消费者幂等（重复消息只生效一次） |
| 24 | TopicRegistry 完整性（每服务） | 断言 `TopicRegistry.topics()` 精确等于该服务真实发布 topic 集合：order 9、payment 2、inventory 2、warehouse 2、logistics 3、merchant 2、product 3 | 精确相等、无重复；重复注册启动失败；`recordCompleted("manual-refund-rejected")` 不需注册且不会被 Relay 拉取 |
| 25 | Payload 序列化兼容 | 23 个 topic 全量样本经 `OutboxPayloadSerializer` 序列化，再用 `OutboxPayloadReader` 按 descriptor 类型反序列化 | 字段值逐一相等；Long-as-String 与 `yyyy-MM-dd HH:mm:ss` 与 `JacksonConfigTest` 一致；DTO 字段变更会打断黄金测试 |
| 26 | 新旧发送行为一致 | 用旧 Publisher 测试用例对比新 Relay 捕获的 `(topic, payload对象)` | topic、payload 类型、字段值完全一致；不改 JSON 结构 |
| 27 | 每服务独立数据库 / 无循环依赖 | 配置断言 + 模块依赖检查 + ArchUnit/源码扫描 | 7 个服务各连自身 `ecommerce_*` 库；common 无 RocketMQ 引用；DefaultOutboxRelay 无 Spring/MQ/MyBatis 引用；Maven DAG 无环 |
| 28 | 迁移切换无双轮询 | 每服务上下文测试 + 发布检查清单 | relay=true 时旧 Publisher Bean 不存在；stop-old/deploy-new/start-new 过程中任一时点只有一个轮询入口；回滚同样 |
| 29 | 消费者重复投递幂等回归 | 对每个 topic 将同一消息投递两次给对应消费者（复用现有单测，补齐缺失模块） | 业务状态只变化一次；无重复扣库存/重复退款/重复积分等 |
| 30 | 构建与静态检查 | `mvn -pl ecommerce-common,ecommerce-outbox-rocketmq test`；各服务模块测试；全仓 `mvn -DskipTests package` | 全部通过；无循环依赖；自动配置 import 无缺失/无未使用；旧 Publisher 在 Phase 1 适配后编译通过 |

### 9.2 公共核心单元测试（`ecommerce-common`，纯 JUnit + Mockito）

- `OutboxLeaseTest`：null 校验与字段语义。
- `TopicRegistryTest`：注册/查找/重复注册抛异常/非法 topic 或 payloadType/同类型多 topic 合法。
- `DefaultOutboxRelayTest`：覆盖上表 #3、#5-#16 的核心纯逻辑；使用 fake `OutboxService` 精确控制 `markSending` 返回 `Optional.of(lease)`/`Optional.empty()`，以及 `markSent`/`markFailed`/`markPermanentlyFailed` 的 true/false/`OutboxPersistenceException`/其他 RuntimeException；断言所有完成更新收到的 lease 就是 `markSending` 返回的 lease；断言调用次数、顺序和 `RelayRunResult` 计数不变量。
- `OutboxServiceImplTest`（扩展）：覆盖 #2-#10 的 mock 行为与 wrapper SET/WHERE 断言；将原 `retryMessage` 测试改为验证显式 SET 字段，而非实体 null；增加 `retryBatch(status=SENT)` 拒绝测试；增加 mapper 抛 `DataAccessException`/`PersistenceException` 与程序异常的不同处理测试。
- `OutboxRelayAutoConfigurationTest`、`RocketMQOutboxAutoConfigurationTest`：覆盖 #21；验证默认关闭、fail-fast、自定义 Transport 覆盖、import 无缺失。

### 9.3 真实数据库测试（MySQL / Testcontainers）

必须覆盖仅靠 mock 无法验证的 SQL 语义：

1. 加载 `docs/sql/migrations/2026-05-28-transactional-outbox.sql` 的 `message_outbox` DDL 到 MySQL（8.0+，与生产一致 collation/索引）。
2. 用真实 `OutboxMapper`/`OutboxServiceImpl` 执行：
   - `markSending` 返回的 `leaseUntil` 与数据库 `next_retry_at` 精确相等（秒级截断）；
   - 用正确租约、错误 ID、错误截止秒和错误重试计数调用完成方法，验证 WHERE 与影响行数；
   - `markSent` 清空 `last_error`；`markFailed` 的 `retry_count + 1` 与 `next_retry_at` Java 退避计算在 `retry_count=0/1/8/19` 时与现有 Java 公式完全一致；`markPermanentlyFailed` 设置耗尽状态；
   - `retryMessage`/`retryBatch` 清零字段并恢复耗尽行；`retryBatch(status=SENT)` 被拒绝且 SENT 行不变；
   - `loadPendingBatch` 的 status/时间/retry_count 过滤与索引；
   - 两实例并发 relay（上表 #22、#23）。
3. 若 CI 没有 Testcontainers，可用独立 MySQL 测试库并在 CI 配置中明确该测试组；不能以“mock 已覆盖”替代这些验收项。

### 9.4 各业务模块契约与装配测试

- 每个服务新增 `TopicRegistry` 后补充：
  - `topics()` 精确集合断言（#24）；
  - 每个 topic 的 payload 样本序列化/反序列化往返与黄金 JSON（#25）；
  - 旧/新发送 payload 等价测试（#26；已有 order/payment/inventory Publisher 测试迁移为等价断言，warehouse/logistics/merchant/product 新增）；
  - Spring `ApplicationContextRunner` 测试 relay=false/true 时旧 Publisher 与 Relay/Scheduler 的 Bean 互斥（#21、#28）。
- 增加架构约束测试（ArchUnit 或源码扫描）：`ecommerce-common/src/main` 不引用 `org.apache.rocketmq`；`DefaultOutboxRelay` 不引用 Spring/RocketMQ/MyBatis；`ecommerce-outbox-rocketmq` 不依赖业务模块；模块依赖 DAG 无环。

### 9.5 迁移验证与端到端回归

- 使用第 7.2 节与第 9.1 节的场景进行端到端验证；重点：
  - 每服务切换前后对比 `message_outbox` 中已发送的 topic、payload 数量与消费者日志；
  - 在测试环境造未知 topic、坏 payload、耗尽消息，验证管理端可见/可重试且不阻塞；
  - 对关键消费者（inventory 扣减、order 支付确认、payment 退款、member 积分）做重复投递回归（#29）；
  - 不启动真实 RocketMQ 的 CI 单测与启动真实/嵌入式 MQ 的少量集成验收分开报告，明确哪些已自动执行、哪些需人工/集成环境验证。

### 9.6 构建与静态检查

- 全量 `mvn -pl ecommerce-common,ecommerce-outbox-rocketmq test`；
- 各服务模块 `mvn -pl <module> test`；
- 全仓 `mvn -DskipTests package` 验证 Maven 依赖无环、无缺失；
- 检查 `OutboxService` 调用点：旧 Publisher 在 Phase 1 完成 lease 适配后编译通过，在 Phase 6 删除；所有 `retryBatch` 调用方接受非法 status 的 400 契约（订单/支付直接端点测试覆盖）。

---

## 10. 待确认决策与风险

1. **是否把第七个 `ecommerce-product` 纳入同一轮迁移**：本设计支持，建议在六个目标域完成后紧接着迁移；若本轮只做六个，需明确记录 product 仍保留旧 Publisher 的行为（它有显式 switch，未知 topic 会重试耗尽，不像 merchant 那样永久卡住）。
2. **旧 Publisher 是删除还是保留开关**：为便于逐步回滚，本设计建议迁移期保留旧类并加互斥条件注解；稳定后在 Phase 6 删除。若团队采用“同版本直接删除、回滚靠重新部署”，需在发布流程中同样保证单轮询。
3. **`outbox.relay.enabled` 默认值**：迁移期间默认 false；全部切换完成后是否改为默认 true、减少配置项，可在 Phase 6 决定（建议保留显式开关以降低误启用风险）。
4. **是否将 `OutboxService` 的 `SEND_LEASE_SECONDS` 暴露为配置**：当前固定 120s；已核对 RocketMQ 默认单次发送超时 3000ms，发送超时配置低于租约；实际有效余量仍按第 7.1 节核对，可在后续暴露属性并加启动校验，本次保持常量以缩小变更面。
5. **是否把 `warehouse-stock-changed` 的无消费者问题纳入本次**：不属于 Relay 范围（候选 06 处理）；Relay 只保证按其现有 payload 类型可靠投递。
6. **管理端 Outbox VO/接口统一**：不属于本次；本设计只修复 `OutboxServiceImpl` 的重试重置/状态更新缺陷与 `retryBatch` SENT 风险，保证现有接口语义正确。`retryBatch` 对非法 status 抛 `IllegalArgumentException` 会影响控制器错误码（当前 `AdminOrderController`/`AdminPaymentController` 未做 status 校验），Phase 1 须覆盖两处直接 HTTP 端点的错误测试，保持对调用方的明确失败语义。
7. **线上是否已有耗尽/未知 topic 记录**：需在 Phase 0 用只读 SQL 核实；若有，先人工确认归属再决定迁移时保留为永久失败还是补注册表。
8. **切换发布策略**：为严格满足“旧 Publisher 与新 Relay 不能同时轮询”，本设计假设每个服务可接受切换发布使用 Recreate 或短暂停服/缩容到 0；如果业务要求零停机且不允许任何单活窗口，需要另行设计共享轮询锁（如数据库选主表/分布式锁）并修改旧 Publisher 使其也检查该锁——这属于额外范围，需单独评审，不纳入本次候选 01 的默认方案。
9. **错误码前缀是否被外部监控使用**：`last_error` 将带 `UNKNOWN_TOPIC:` 等前缀，需确认现有运维告警/前端是否按原始文本匹配；目前仅管理端展示，未发现依赖。
10. **`OutboxLease` 接口变更的发布协调**：Phase 1 将 `markSending` 返回类型改为 `Optional<OutboxLease>`、完成方法参数改为 `OutboxLease`，旧 7 个 Publisher 必须在同一 Phase 1 版本中做最小调用点适配（保存返回的 lease 并传给 `markSent`/`markFailed`），否则无法编译。该变更不改变 topic/payload/轮询语义，但要在发布说明中明确列出。
11. **退避实现**：使用领取快照的重试次数和 Java 公式，持久化继续使用单条条件 UPDATE。Phase 1 在隔离 MySQL 验证落库时间、计数和旧租约 0 行。

---

## 11. 实施前评审

Phase 0 已完成代码、依赖、构建和本地只读核对。进入 Phase 1 须取得人工 Review 和实施授权，确认秒级租约的部署约束，并安排隔离 MySQL 验收。生产数据库基线、实际时钟偏差、Broker 故障和切换窗口的核验进度见 [Phase 0 执行报告](phase-0-outbox-relay-report.md)。上线前应按目标环境重复核验。

---

## 12. 附录：Phase 0 只读诊断 SQL

在**各服务自己的数据库**执行（不要跨库）：

```sql
-- 1. 各 topic/状态分布
SELECT topic, status, COUNT(*) AS cnt
FROM message_outbox
GROUP BY topic, status
ORDER BY topic, status;

-- 2. 可能被旧逻辑默认兜底或卡住的行
SELECT id, aggregate_type, aggregate_id, topic, status,
       retry_count, max_retry_count, next_retry_at, last_error, created_at
FROM message_outbox
WHERE status IN (0, 1, 3)
  AND (retry_count >= max_retry_count OR next_retry_at <= NOW())
ORDER BY id
LIMIT 200;

-- 3. 已耗尽消息数量（对应 OutboxSummary.exhaustedCount）
SELECT COUNT(*) AS exhausted
FROM message_outbox
WHERE status = 3 AND retry_count >= max_retry_count;

-- 4. 检查查询计划是否使用索引
EXPLAIN SELECT id, topic, status, retry_count, max_retry_count, next_retry_at
FROM message_outbox
WHERE status IN (0, 1, 3)
  AND next_retry_at <= NOW()
  AND retry_count < max_retry_count
ORDER BY id
LIMIT 50;

-- 5. 核对实际表结构、时间精度及索引（只读元数据）
SHOW CREATE TABLE message_outbox;

-- 6. 记录诊断使用的数据库时钟和时区，便于与应用时钟比较
SELECT VERSION() AS mysql_version, @@session.time_zone AS session_time_zone,
       @@system_time_zone AS system_time_zone, NOW() AS db_now,
       UTC_TIMESTAMP() AS utc_now;
```
