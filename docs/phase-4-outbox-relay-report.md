# 候选方案 01 · Phase 4 Merchant Outbox Relay 试点实施报告

## 1. 结论与 Git 基线

**Merchant 代码接入完成，仓库默认仍使用旧 Publisher。** 本地隔离环境已验证真实 RocketMQ 投递、网络超时后重试、发送后状态更新故障、双 Relay 领取竞争以及旧→新→旧切换。生产开关保持关闭。SDK 故障日志和通知重复处理存在发布门槛，目标环境的时钟、Topic、消费者装配和部署切换仍需核验。Phase 5 未实施。

| 核查项 | 实际结果 |
| --- | --- |
| 分支与 Phase 4 起点 | `master`，`8db97713eb3f35d98883a53d607b145efed8ee28`。实施前索引、工作区及未跟踪清单均为空 |
| Phase 3 独立提交 | `8db97713eb3f35d98883a53d607b145efed8ee28`，父提交与本地 `origin/master` 均为 `31d9a2c45eecd4bb4eae527d51cee7a3ff22f6a5`。未改变跟踪引用，未查询实时远端状态 |
| Phase 3 差异 | 10 文件。根 POM、Adapter POM、两个生产类型、`AutoConfiguration.imports`、四个测试类、Phase 3 报告。common、七个 Publisher 与业务服务 POM 无差异。完整提交补丁为 `phase3-committed.diff` |
| Phase 3 复核 | Adapter 调用 SDK 对象式 `syncSend`，只接受 `SEND_OK`，已知 MQ 异常可重试，未分类程序异常继续传播，中断恢复线程标志。Bean 定义在公共 Relay 解析前提供，并允许自定义 Transport 回退。修改前重跑 Adapter 46 项及全仓 1382 项 |
| 候选 07 归档 | `ea7805fde32a10704ea90f37b7f8aa4bc1c2fbe2` 为 Phase 4.1 独立提交。试点未修改订单、网关、候选 07 资产与订单隔离 MySQL 脚本 |

实施依据 [最新设计](design-01-outbox-relay.md)、[Phase 0](phase-0-outbox-relay-report.md)、[Phase 1](phase-1-outbox-relay-report.md)、[Phase 2](phase-2-outbox-relay-report.md) 及 [Phase 3](phase-3-outbox-relay-report.md)，并核对 [候选 07 总结](order-deep-modules-final-report.md)、[Phase 4.1](phase-4.1-order-deep-modules-closure-report.md) 和 [CONTRIBUTING.md](../CONTRIBUTING.md)。设计原计划将 Merchant 的默认 Relay 开关设为 true。本轮授权要求仓库默认旧路径，因而保持应用配置原样，仅在隔离配置显式开启。

## 2. 原生产路径、Topic 和冻结样本

`MerchantServiceImpl.audit` 在既有 REQUIRED 事务中先 CAS 更新商家状态，再写 `merchant_audit`，然后在审核通过或关停分支通过公共 `OutboxService.enqueue` 写入商家数据库的 `message_outbox`。拒绝审核不发布，已经关停的重复请求提前返回。真实 MySQL 测试从代理外控制回滚，随后从独立连接读取，确认商家状态、审核记录和 Outbox 同时回滚。正常提交三项均可见。[MerchantServiceImpl.audit](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/service/impl/MerchantServiceImpl.java#L129) · [商家及审核 DDL](init.sql#L234) · [Outbox DDL](sql/migrations/2026-05-28-transactional-outbox.sql)

| Topic 与目标 | 实际 DTO / 生产时机 | 下游及组 | 实际样本 |
| --- | --- | --- | --- |
| `merchant-approved`，无 tag | `MerchantApprovedMessage(Long merchantId, String merchantName)`；审核 action=1 | Auth `${spring.application.name}-consumer`；Notification `${rocketmq.consumer.group}-merchant-approved` | [存储与 wire](../ecommerce-merchant/src/test/resources/merchant-outbox-golden/merchant-approved.json) |
| `merchant-closed`，无 tag | `MerchantClosedMessage(Long merchantId)`；状态允许的关停 action=3 | Product `product-merchant-closed`；Seckill `seckill-merchant-closed` | [存储与 wire](../ecommerce-merchant/src/test/resources/merchant-outbox-golden/merchant-closed.json) |

两份样本由**生产代码修改前**的旧 Publisher 真实发送采集，见 `legacy-it.log` 中的 `LEGACY_FROZEN`。旧链路两项实库测试及原 Publisher 九项单测通过，补充未知 topic 与非法 JSON 后旧链路单测共 11 项通过。合成编号 `9007199254740993` 在存储 JSON 中为字符串，在 Broker 收到的 wire JSON 中为精确整数。审核通过样本包含原商家名称，关停无商家名称字段。两个 DTO 不含日期或枚举，本次冻结的是商家名称非空的正常审核样本。对象仍直接交给 SDK 原转换器，无额外 JSON 包装。[旧 Publisher](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/outbox/MerchantOutboxPublisher.java#L42) · [冻结测试](../ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantOutboxBaselineIT.java)

原应用默认启用 Outbox、批次 20、固定延迟 5000 ms，Producer Group 为 `ecommerce-merchant-producer`，SDK 默认发送超时 3000 ms、同步重试次数 2。仓库无 Merchant 发送超时覆盖，试点保持应用 YAML 与 Producer 配置。隔离测试使用临时 Producer Group 和消费组，沿用原 SDK 超时及转换链。原仓库初始化 topic 列表包含 `merchant-approved`，未发现显式预创建 `merchant-closed`。隔离 Broker 禁用 topic 自动创建，两个 topic 均显式创建；目标 Broker 的主题、ACL 及队列配置仍需核对。[应用配置](../ecommerce-merchant/src/main/resources/application.yml#L39) · [部署配置](../docker-compose.yml#L46) · [Topic 初始化](../docker/rocketmq/init-topics.sh)

## 3. 接入范围与装配契约

```mermaid
flowchart LR
    A["MerchantServiceImpl.audit"] -->|"原 REQUIRED 事务"| DB["Merchant / audit / message_outbox"]
    F["outbox=true, relay 缺省或 false"] --> L["旧 MerchantOutboxPublisher"]
    E["两个开关都为 true"] --> N["公共 OutboxRelayScheduler / DefaultOutboxRelay"]
    N --> R["Merchant TopicRegistry: 两个 DTO"]
    N --> DB
    N --> T["Phase 3 RocketMQOutboxTransport"]
    L --> DB
    L --> MQ["RocketMQ SDK / Broker"]
    T --> MQ
```

只有 `ecommerce-merchant/pom.xml` 新增对已受根 POM 管理的 `ecommerce-outbox-rocketmq` 依赖。Adapter 继续依赖 common，common 不依赖 Adapter 或 RocketMQ。旧 Publisher 唯一生产变化为条件装配及其 import。Merchant 配置在两个开关都为 true 时提供 Registry，仅注册两个明确 Topic 和 DTO。显式配置值必须为 true/false，非法值启动失败，避免两个条件均不匹配时静默停发。无动态类型、其他业务 Topic 或 SENT 凭证。未修改 DDL、业务事务、业务算法、公共 Relay、Adapter、消费者或应用配置。[Merchant POM](../ecommerce-merchant/pom.xml) · [注册配置](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/outbox/MerchantOutboxTopicsConfiguration.java) · [原调度开关](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/outbox/MerchantOutboxPublisher.java#L20)

| `outbox.enabled` ＼ `outbox.relay.enabled` | 缺省 | false | true | 非法 |
| --- | --- | --- | --- | --- |
| 缺省 | 0 任务 | 0 任务 | 0 任务 | 启动失败 |
| false | 0 任务 | 0 任务 | 0 任务 | 启动失败 |
| true | 旧任务 1 | 旧任务 1 | Relay 任务 1 | 启动失败 |
| 非法 | 启动失败 | 启动失败 | 启动失败 | 启动失败 |

18 项装配测试使用真实 Spring 上下文和 `ScheduledAnnotationBeanPostProcessor`，检查实际注册数、固定延迟，并运行注册的任务验证取批大小 20。启用 Relay 但缺少 Template 或 Registry 时启动失败，无旧任务回退。关闭场景验证发布任务装配；测试为隔离任务核验提供了 OutboxService 替身，不据此推断关闭 Outbox 后完整 Merchant 应用的其他 Bean 装配。仓库默认是 `true / 缺省`。隔离试点由测试上下文显式提供两个 true，不写入业务部署文件。[Merchant 主类](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/MerchantApplication.java) · [装配测试](../ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantOutboxSchedulingTest.java)

| 行为 | 旧 Publisher | 显式启用的 Relay |
| --- | --- | --- |
| 领取、批次、固定延迟 | 公共 CAS、20、5000 ms | 一致 |
| Topic / DTO / SDK 调用 / tag | 两条原映射 / 对象 / 无额外 tag | 一致 |
| MQ 确认及返回空或非 OK | 仅 `SEND_OK`；其余走原延迟重试 | 确认语义一致，使用公共故障分类 |
| CAS 未领取 / 完成 CAS 失败 | 不发送 / 记录租约丢失 | 不发送并计 `skipped` / 计 `leaseLost` |
| 发送成功后完成持久化故障 | 传播，未调用 `markFailed` | 计 `stateUpdateErrors`，租约保留且未调用 `markFailed` |
| 未知 topic | 领取前跳过，可长期占据候选 | 领取后永久失败为 `UNKNOWN_TOPIC`，同批继续 |
| 非法 JSON | 原可重试失败 | 永久失败为 `INVALID_PAYLOAD`，同批继续 |
| 程序异常 / 中断 | 原处理未改动 | 公共边界抛出，调度中止，保留线程中断与租约 |
| 运维 | 原 Common 重试保护 | 一致，SENT 不被此重试路径复活 |

毒消息变化是 Phase 2 已批准的可靠性语义。各路径的消息契约和业务算法保持原边界。

## 4. 隔离基础设施与真实 Broker 证据

环境为 OpenJDK 21.0.13.1、Maven 4.0.0-rc-7、Docker 29.1.3、MySQL 镜像 `mysql:26.10.0.1`（运行时 26.10.0），RocketMQ 项目镜像 `ecommerce-local/rocketmq:5.5.1`（Broker 报告 V5_5_1，镜像 ID `sha256:8f0fa0fddc9233eee5a49d1a30603163eb49625f97fb81d6dc8ef4964cbe7fd0`）。客户端沿用 RocketMQ Spring 2.3.6 / Client 5.3.2。脚本建立临时 Docker 网络、独立容器、随机回环端口、临时存储和权限受限账号。Merchant 连接由回环地址及隔离数据库令牌验证。使用项目 DDL，启动时轮询就绪条件，接收使用有界 SDK poll。Broker 暂停故障命令额外核对隔离容器标签。退出删除容器、网络和临时数据。[脚本](../scripts/test-merchant-outbox-pilot.sh) · [实际夹具](../ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantPilot.java)

```bash
scripts/test-merchant-outbox-pilot.sh -- mvn -B -ntp -pl ecommerce-merchant -am \
  -Dtest=MerchantOutboxBaselineIT,MerchantOutboxRelayIT,MerchantOutboxSchedulingTest,MerchantOutboxPublisherTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

专项 37 项，含 8 项实库/真实 Broker（原链路 2 项、Relay 6 项）及 29 项定向测试，0 失败、0 错误、0 跳过，退出码 0。两个事件由真实 Merchant 事务生成，经 MyBatis、公共 Registry/Reader/Relay、Adapter、SDK 和 Broker 被独立测试 Consumer 接收。例证见 `pilot-final.log:272–277`。

| Topic | SDK 确认 / 收到的 msgId 尾部 | 实际 wire | 数据库 |
| --- | --- | --- | --- |
| `merchant-approved` | SEND_OK，`1D60F000C` / 同 ID，offset 5 | `{"merchantId":9007199254740993,"merchantName":"phase4-synthetic-shop"}` | SENT，retry=0，last_error=NULL |
| `merchant-closed` | SEND_OK，`1D628000D` / 同 ID，offset 7 | `{"merchantId":9007199254740993}` | SENT，retry=0，last_error=NULL |

| 真实场景 | 证据 |
| --- | --- |
| Broker 暂停与恢复 | Docker 暂停实际 Broker；SDK 抛 Remoting 超时，没有 SEND_OK。行变为 FAILED、retry=1、`next_retry_at=10:00:05`。可控时间 +4 秒未拉取，+5 秒恢复，真实 SDK 返回 SEND_OK，测试 Consumer 收到原 wire，最终 SENT、retry=1、错误清空。超时发送与后续 SEND_OK 对应的消息 ID 有别，实际收到的第一条可来自超时尝试，不能认定超时等于 Broker 未收取。 |
| 永久失败和人工重试 | 在真实 TEXT 列制造未知 topic 与非法 JSON，结果 `loaded=3, claimed=3, sent=1, permanentlyFailed=2`。两条各一次失败耗尽（20/20），下一正常关停发送。公共重试 API 将耗尽行恢复 PENDING，错误清空且 retry 归零；仅在隔离夹具修正内容后重放。单条拒绝 SENT，批量拒绝 SENT 状态。 |
| 发送后完成故障 | 第一次真实 SEND_OK 且消费成功；仅在 `markSent` 入口注入 `OutboxPersistenceException`，实测行保持 SENDING、retry=0、错误 NULL、到期=10:02，未调用 `markFailed`。119 秒未重领，人工单条重试也失败。120 秒通过原 CAS 重领并真实发出第二条，最终 SENT。旧租约完成/失败均影响 0 行。状态故障为受控注入，Broker 投递和二次消费为真实结果。 |
| 双 Relay 领取 | 两个真实 Relay 和独立 OutboxService 通过屏障分别完成真实 SQL 读取后同时领取同一候选。一方 `loaded=1,claimed=1,sent=1`，另一方 `loaded=1,claimed=0,skipped=1`，其他计数为零。一条 SEND_OK、一条接收，后续有界 poll 为空，数据库为 SENT。 |
| 租约及计数 | 沿用领取条件中的 ID、旧状态/时间/重试计数、到期及未耗尽。完成按 ID、SENDING、租约截止时间、旧 retry_count 做 CAS。正常批次断言计数守恒。状态故障测试证明同一已发送消息可以再次发送，语义为至少一次。 |

证据定位：`pilot-final.log:117–140`（竞争和切换）、`:146–242`（真实超时）、`:247–253`（状态故障二次投递）、`:260–267`（毒消息）。[核心测试](../ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantOutboxRelayIT.java) · [未改动的 CAS](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxServiceImpl.java#L77)

## 5. 下游重复处理与 SDK 日志

额外的隔离探针以真实 Relay 发布同一商家的两条审批和两条关停消息。四次 SDK 返回 SEND_OK，测试 Consumer 从实际 Broker 取回四条 wire 消息，再调用四个服务的原 `onMessage`。Auth、Notification 和 Product 使用真实 Spring 事务代理及实际 MyBatis/DDL，Seckill 执行实际 Mapper。该探针绕开各服务生产监听容器、消费组及真实第三方通知渠道，其结果不计入 Maven 测试总数。

- Auth 提交 1 个账号和 1 个有效角色绑定。
- Product 下架目标商品，仅写 1 条商品搜索 Outbox。其他商家的商品仍上架。
- Seckill 目标会话最终为 2，其他商家会话保持 1。
- **Notification 在启用合成 `MERCHANT_APPROVED` 模板时，提交 2 条 status=1 通知日志，原 `AppPushChannel.send` 被实际调用 2 次。** 该内置通道以日志表示发送，没有真实第三方投递。本地结果证实重复业务副作用，是生产试点发布阻塞项。目标环境模板启用情况未检查。须独立解决重复处理，或由人工审查证明试点不进入该副作用路径，再复验。

探针源文件、启动脚本和输出保存在日志目录的 `DownstreamProbe.java`、`downstream-probe.sh`、`downstream-probe.log` 与 `downstream-exit-status`，以隔离脚本启动，未修改下游模块。执行命令为 `scripts/test-merchant-outbox-pilot.sh -- bash /tmp/ecommerce-outbox-phase4.RJRyLA/downstream-probe.sh /tmp/ecommerce-outbox-phase4.RJRyLA`。

| 服务 | 既有幂等机制、边界和副作用 |
| --- | --- |
| Auth | `merchantId` 查账号，`m_<merchantId>` 用户名唯一键，账号/角色绑定复合唯一键；发生插入竞争后按原业务键锁读，审批重放保留已撤销绑定。Provisioning 事务包含账号和角色写入，无额外远程提交。仓库已有消费者及 Provisioning 重放测试。 |
| Notification | 模板启用时，原 Service 的每次调用在事务中分别写 `notification_log` 和更新发送结果；找不到模板直接返回。当前无 Merchant 业务幂等键或日志唯一约束，匹配的通知 channel 可执行独立外部副作用。 |
| Product | 顺序查询商品 ID，逐个 `FOR UPDATE`；仅 `status=1` CAS 成功时下架并同事务写一条 `product-search-sync`。检索未发现专门覆盖 Merchant 关停重放的既有命名测试。 |
| Seckill | 以 `merchantId` 单条 SQL 将所属会话设置为状态 2，重复操作写同一目标状态，无额外出站通知。检索未发现专门覆盖该消费者重放的既有命名测试。 |

源码证据：[Auth 消费者](../ecommerce-auth/src/main/java/com/ecommerce/auth/consumer/MerchantApprovedConsumer.java) · [Provisioning](../ecommerce-auth/src/main/java/com/ecommerce/auth/service/impl/MerchantAccountProvisioningService.java) · [Notification 消费者](../ecommerce-notification/src/main/java/com/ecommerce/notification/consumer/MerchantApprovedConsumer.java) · [通知事务](../ecommerce-notification/src/main/java/com/ecommerce/notification/service/impl/NotificationServiceImpl.java#L45) · [Product 消费者](../ecommerce-product/src/main/java/com/ecommerce/product/consumer/MerchantClosedConsumer.java) · [Product CAS](../ecommerce-product/src/main/java/com/ecommerce/product/service/impl/ProductServiceImpl.java#L538) · [Seckill 消费者](../ecommerce-seckill/src/main/java/com/ecommerce/seckill/consumer/MerchantClosedConsumer.java)。

真实 Broker 超时日志中，SDK `RocketMQTemplate` 记录 `GenericMessage`，包含合成商家名称和 ID（`pilot-final.log:146`）。关停 Topic 无名称字段，但包含商家 ID。Adapter 的短错误和本次数据库 `last_error` 不含 payload，公共调度器仅记录安全摘要，保留的旧 Publisher 仍可能按原实现打印完整异常。未发现 Merchant 上针对该 SDK logger 的脱敏配置，目标日志访问授权、保留和转发未验证。生产发布前需在实际日志管道验证合成标记未外泄，评估只对 Merchant 的这一 SDK logger 脱敏或定向抑制，并保留安全的 Relay 故障日志。本轮未更改 SDK 或任何日志配置。[Adapter 异常转换](../ecommerce-outbox-rocketmq/src/main/java/com/ecommerce/outbox/rocketmq/RocketMQOutboxTransport.java#L34) · [公共调度日志](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxRelayScheduler.java#L18)

## 6. 单轮询切换、监控和回滚

隔离演练顺序建立三个真实 Spring 调度上下文。任务由 Spring 后处理器注册，测试用可控 TaskScheduler 驱动已注册的任务，并在上下文关闭时核实定时句柄 cancel。旧任务先发送一条后关闭，新任务处理历史 PENDING、FAILED、到期 SENDING 各一条，活动 SENDING 及到期时间保持。关闭 Relay 后，旧任务再处理一条回滚消息，活动租约仍受保护。共 5 条真实 SEND_OK 和接收，两次切换均只有一条发布路径。该演练验证单上下文互斥和停启顺序；集群中不同版本 Pod 的互斥由部署策略保证。

生产演练使用 Recreate 或 scale to 0 → deploy → scale up。先确认旧实例全部停止，记录在途发送与活动/过期租约；再启动一副本 Relay，确认队列推进和日志安全，达到时钟门槛后方可扩容。反向切换先停光 Relay，再用同一版本关闭 `outbox.relay.enabled` 恢复旧 Publisher，也可回到带 Phase 1 可靠性修复的 Phase 3 版本。无需清表、迁移或重写历史行。活动租约等自然到期，SENT 不能复活。停机时已获 SEND_OK 而尚未完成状态写入的消息仍可能重发。

现有 monitor 仅接入订单与支付 Outbox，本轮未新增 Merchant 运维 API。下面查询用于经批准的 Merchant **只读**连接。比较时间须与 JVM `Clock.systemDefaultZone()` 的本地时区和秒级边界一致，确认后才使用数据库 `CURRENT_TIMESTAMP` 作参照。本轮未连接业务库执行。[现有 monitor 调用](../ecommerce-monitor/src/main/java/com/ecommerce/monitor/service/impl/ReliabilityServiceImpl.java)

```sql
SELECT
    COUNT(CASE WHEN status = 0 THEN 1 END) AS pending,
    COUNT(CASE WHEN status = 3 THEN 1 END) AS failed,
    COUNT(CASE WHEN status = 1 THEN 1 END) AS sending,
    COUNT(CASE WHEN status = 2 THEN 1 END) AS sent_rows,
    COUNT(CASE WHEN status = 3 AND retry_count >= max_retry_count THEN 1 END) AS exhausted,
    MIN(CASE WHEN status IN (0,1,3) AND retry_count < max_retry_count
                  AND next_retry_at <= CURRENT_TIMESTAMP THEN created_at END)
        AS oldest_retryable_created_at,
    COUNT(CASE WHEN status = 1 AND next_retry_at > CURRENT_TIMESTAMP THEN 1 END) AS active_leases,
    COUNT(CASE WHEN status = 1 AND next_retry_at <= CURRENT_TIMESTAMP THEN 1 END) AS expired_leases
FROM ecommerce_merchant.message_outbox
WHERE aggregate_type = 'merchant';
```

采集 `Outbox relay batch finished` 的 `sent`、`retryableFailed`、`permanentlyFailed`、`skipped`、`leaseLost`、`stateUpdateErrors`，并分别统计持久化和程序级批次中止。只有发生有效领取的批次会记录摘要，空批或全 `skipped` 批默认无摘要。联查最早待处理时间和到期租约，避免把空闲误判为卡死。

| 故障 | 处置 |
| --- | --- |
| 未知 topic 或无效载荷 | 用安全日志中的失败类别、ID 和 topic 追溯生产端；根因经审批修正后才按现有重试入口恢复适用的耗尽行。Merchant 未新增 HTTP 重试端点。 |
| Broker 故障 | 查 NameServer 路由、Broker、Producer、ACL，观察 retry 增长及到期后的恢复。超时仍可能被消费，重放前核对下游幂等。 |
| DB 故障 | 恢复 DB 连接、排查锁等待，区分领取/扫描失败与 `stateUpdateErrors`；依据活动租约等待重领，避免人工覆盖。 |
| 程序异常、中断或持续 leaseLost | 查异常类型、调用帧、版本、时钟偏差和用时。冻结扩容，必要时按单活步骤回滚，使用 ID 而非消息体关联。 |

### 秒级租约约束

批量查询不等同于批量领取，每条 120 秒租约由该条 `markSending` 成功开始。单条预算包含反序列化、Producer 发送、调度暂停及 DB 完成 CAS；SDK 同步发送的 3000 ms 默认超时供预算参考，2 次额外重试不直接等同于固定 9 秒。整批 20 条累计耗时影响下次轮询。测试在固定时钟 119/120 秒验证边界。生产需统一 JVM 和数据库时区，监测时钟同步和容器暂停，验证一致的 JDBC DATETIME 映射，测量真实单条最坏用时 `D` 及每实例最大时钟误差 `S`，满足设计的 `D + 2S + 1s < 120s` 并留出余量。秒级字段仍存在时钟回拨、较大偏移及租约 ABA 风险；目标环境的时钟与发送阻塞尚未验证，暂不批准生产多实例切换。[时钟约束](design-01-outbox-relay.md)

## 7. 测试对账与证据归档

修改前按相同隔离入口执行六步（下表去掉 Merchant 定向一行），修改后执行完整七步。

```bash
scripts/test-order-phase1-mysql.sh -- bash -e -c '
  mvn -B -ntp -pl ecommerce-common -am test
  mvn -B -ntp -pl ecommerce-outbox-rocketmq -am test
  mvn -B -ntp -pl ecommerce-merchant -am test
  mvn -B -ntp -pl ecommerce-order -am test
  mvn -B -ntp -pl ecommerce-gateway -am test
  mvn -B -ntp -fae clean test
  mvn -B -ntp -Dmaven.test.skip=true package
'
```

| 命令组 | Phase 3 复跑 | Phase 4 实际 | 退出码 |
| --- | ---: | ---: | --- |
| common reactor | 140 | 140 | 0 / 0 |
| Adapter reactor（Adapter 模块） | 186（46） | 186（46） | 0 / 0 |
| Merchant reactor（Merchant 模块） | 未单跑（全仓中 39） | 245（59） | — / 0 |
| 订单 reactor（订单模块） | 641（338） | 641（338） | 0 / 0 |
| 网关 reactor（网关模块） | 176（36） | 176（36） | 0 / 0 |
| 全仓 clean test | 1382 | 1402 | 0 / 0 |
| 分步 package | 成功 | 成功 | 0 / 0 |

各启用测试命令均为 0 失败、0 错误、0 跳过。全仓净增 20 项，来自旧 Publisher 两条边界测试与新装配测试 18 项。显式运行的 8 项真实 Broker IT 独立统计，`*IT` 不属于默认 Surefire 发现范围，未混入 1402 项，亦未计作跳过。候选 07 的 19 条连接精确匹配业务锁等待和 1 条无关等待负向在两次订单与全仓回归均复现。最终日志中订单和全仓各有 19 行 `LOCK_WAIT observed=1`，负向分别为 `3335→3334 / idle 3336` 和 `6213→6212 / idle 6214`。39 条 HTTP 路由、36 份订单冻结 HTTP 样本、9 个 MQ 契约、SENT 拒绝凭证、三调度、七个能力、生产包图无环及退役 OrderService 检查按原测试通过；订单与网关源码、测试和样本均无 Git 差异。

完整日志及批次载荷、状态、连接对归档于 `/tmp/ecommerce-outbox-phase4.RJRyLA/`。其中 `environment.log`、`baseline-*.log`、`baseline-exit-status`、`legacy-it.log`、`legacy-unit.log`、`pilot-final.log`、`pilot-final-exit-status`、`downstream-probe.log`、`downstream-exit-status`、`final-*.log`、`final-exit-status` 及 `phase4-workspace.diff` 可交叉核对。装配测试开发过程中修正了 Spring 7.1 任务包装类型及测试调度器使用的实际重载，正式验收使用修正后的夹具，保留了此前失败日志。

## 8. 实际文件、回滚边界与发布门槛

| 路径 | 状态与用途 |
| --- | --- |
| `ecommerce-merchant/pom.xml` | 修改，Merchant 独立依赖 Adapter |
| `ecommerce-merchant/src/main/java/com/ecommerce/merchant/outbox/MerchantOutboxPublisher.java` | 修改，仅两条装配条件及 import |
| `ecommerce-merchant/src/main/java/com/ecommerce/merchant/outbox/MerchantOutboxTopicsConfiguration.java` | 新增，显式 Registry 和开关校验 |
| `ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantOutboxPublisherTest.java` | 修改，保留九项并新增两项 |
| `ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantOutboxSchedulingTest.java` | 新增，完整开关矩阵、装配失败和任务证据 |
| `ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantPilot.java` | 新增，实际 MyBatis 与 SDK 隔离 fixture |
| `ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantOutboxBaselineIT.java` | 新增，旧 Publisher 实际消息及业务原子性 |
| `ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantOutboxRelayIT.java` | 新增，真实发送、故障、竞争及切换 |
| `ecommerce-merchant/src/test/resources/merchant-outbox-golden/merchant-approved.json` | 新增，从旧实现实测冻结 |
| `ecommerce-merchant/src/test/resources/merchant-outbox-golden/merchant-closed.json` | 新增，从旧实现实测冻结 |
| `scripts/test-merchant-outbox-pilot.sh` | 新增，隔离 MySQL/NameServer/Broker 脚本 |
| `docs/phase-4-outbox-relay-report.md` | 新增，本报告 |

完整工作区补丁（含未跟踪文件）为 `phase4-workspace.diff`，对应统计为 12 文件，1393 行新增，无删除。其他六个 Publisher 的 SHA-256 与范围核查见 `scope-verification.log`。

其余 Order、Payment、Inventory、Warehouse、Logistics、Product 六个 Publisher 与基线逐字节一致。common、Adapter、根 POM、所有其他业务 POM、旧冻结资源、业务 YAML、SQL 和 CI 均无差异。独立代码回滚仅需撤回上表 12 文件涉及的 Phase 4 增量，数据库和消息无需迁移。实际运行回滚优先使用既有关闭开关及上节单轮询流程。索引保留未暂存状态，未提交、推送或部署。

| 层级 | 当前判定 |
| --- | --- |
| 代码实施 | 完成，候选 01 Phase 4 仅触及 Merchant 接入、试点资产和报告 |
| 本地发布路径验收 | 通过，真实 MySQL、RocketMQ、SDK、切换及全仓回归通过 |
| 下游业务验收 | 见第 5 节；完整消费者应用、原生产消费组、实际第三方通知通道未启动 |
| 生产试点 | 暂缓。通知模板启用时的重放副作用和 SDK 日志风险须独立处理并复验；核对两个 topic、目标 ACL/日志、时钟与单条发送预算，并演练单副本切换和回滚 |
| Phase 5 | 未满足。须待 Phase 4 人工审查、解决或明确处置生产门槛、Merchant 单活试点获得独立批准并完成观察；后续迁移单独授权 |

未执行生产数据库、生产 Broker 或生产部署验证。保留候选 07 的既有 Saga 单次 `clean verify` 类路径问题及独立 CI 隔离测试技术债。未实施 Phase 5、Phase 6 或其他候选方案。
