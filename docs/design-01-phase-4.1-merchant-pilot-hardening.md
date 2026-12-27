# 候选方案 01 · Phase 4.1A Merchant 试点可靠性专项设计

## 当前状态

**Phase 4.1 原定本地开发验收通过，允许关闭。Phase 4 生产发布未完成，生产试点和 Phase 5 均未获授权。** 保留默认旧 Publisher 和历史消息兼容模式，不新增 B-5。

| 已归档阶段 | 本地验收结论 |
| --- | --- |
| [B-1](phase-4.1b-1-merchant-pilot-hardening-report.md) `89976b5` | 资料更新仅写允许字段，已修复审批状态回退，R01-P41-01 关闭。 |
| [B-2](phase-4.1b-2-merchant-pilot-hardening-report.md) `a9ebf26` | 已采用 `approvalEventId`、Notification 专用台账和三个短事务。READY 通过 CAS 获取发送权，UNKNOWN 不自动重发，同一 attemptId 仅可恢复结果持久化。 |
| [B-3](phase-4.1b-3-merchant-pilot-hardening-report.md) `7df0150` | Merchant 局部日志治理与两个 Topic 的幂等预置已通过隔离验收。 |
| [B-4](phase-4.1b-4-merchant-pilot-hardening-report.md) `c05aed3` | 四个真实 SDK 监听容器完成三轮端到端专项，验证下游业务、Broker 重投、消费进度及 DLQ 路径。全仓默认测试 1402 项通过，报告级人工评审 98/100。 |

**生产阻塞。** 发布端仅验证同 JVM 上下文切换，独立应用进程切换和生产编排单活仍待演练。四个日志模拟渠道不能证明外部送达。下游转换及渠道日志、DLQ 逐条关联、目标 ACL、日志转发、时钟与租约预算仍需治理或核验。`MerchantApprovalNotifications.recoverReady` 已实现，生产可信执行入口、UNKNOWN 对账职责和历史消息处置仍待批准。

当前风险分类和原 18 项门槛的逐项结论见[本地关闭与发布准备评审](phase-4.1-local-closure-review.md)，操作边界见[对账与发布规程](merchant-pilot-b4-runbook.md)。

## 历史设计与原始证据

> 以下第 1–12 节保留 Phase 4.1A 设计、当时的失败证据及后续评审约束。“本轮”“当前”“建议”等均指原记录时点。实际实施范围与结果以上表所链接的各阶段报告为准。

## 1. Phase 4 最终核查

| 核查 | 结果与证据 |
| --- | --- |
| Git 归档 | 本地 `master` 为 `c7be7eec5eb3412bc46275e96d7badeeb0907416`，提交信息 `feat(outbox): add opt-in Merchant relay pilot`，父提交是独立归档的 Phase 3 `8db97713eb3f35d98883a53d607b145efed8ee28`。核查开始时索引、工作区与未跟踪清单均为空。本地 `origin/master` 为 `31d9a2c45eecd4bb4eae527d51cee7a3ff22f6a5`，本地领先两提交；未请求远端状态或修改跟踪引用。 |
| 完整差异 | 12 文件，新增 1393 行。原始 `phase4-workspace.diff` 与归档补丁的 `git patch-id --stable` 同为 `18123dcf7feaf86b8286964248b5342449f16bed`；`git diff --check` 通过。 |
| 代码边界 | 旧 Merchant Publisher 只添加两个条件注解及 import；Registry 只映射 `merchant-approved` 和 `merchant-closed`。应用 YAML 无改动，旧路径默认生效。实际装配测试覆盖开关矩阵、非法值启动失败及缺少依赖不回退。业务事务、DTO、消费者、DDL、common、Adapter 和其他六个 Publisher 字节保持。 |
| 原始日志 | `final-exit-status` 七步及总退出状态均为 0。全仓 1402、订单 reactor 641、订单模块 338、网关 reactor 176、网关模块 36、common 140、Adapter 46。最终订单和全仓日志分别各有 19 条精确业务锁等待和 1 条无关等待负向。候选 07 源码、配置、冻结资源及架构测试无变更。 |
| 真 Broker 专项 | `pilot-final.log` 37 项含 8 项实库/Broker IT（旧 2、新 6）；专项与全仓均为零失败、零错误、零跳过。逐项确认 `legacy-it.log:96–97` 原始两个 JSON tree 与提交的两份黄金样本逐树相等。 |
| 隔离 | 脚本使用随机容器网络、回环端口、临时数据库、受限账号和 guard token；故障动作核对隔离 Broker 标签。就绪和接收有界，EXIT 清理容器、网络与临时文件。当前未发现残留的 Merchant 试点 Docker 资源。 |
| 下游探针 | `DownstreamProbe.java`、`downstream-probe.sh`、`downstream-probe.log`、`downstream-exit-status` 仍在 `/tmp/ecommerce-outbox-phase4.RJRyLA/`，退出码 0。源文件通过真实 Broker 收取消息后直接调用四个原消费者，真实 MyBatis/事务代理写库。未运行生产监听容器与实际第三方渠道。 |

核查依据 [候选 01 主设计](design-01-outbox-relay.md)、[Phase 0](phase-0-outbox-relay-report.md)、[Phase 1](phase-1-outbox-relay-report.md)、[Phase 2](phase-2-outbox-relay-report.md)、[Phase 3](phase-3-outbox-relay-report.md)、[Phase 4](phase-4-outbox-relay-report.md)、[候选 07 最终报告](order-deep-modules-final-report.md)、[候选 07 Phase 4.1](phase-4.1-order-deep-modules-closure-report.md) 及 [CONTRIBUTING.md](../CONTRIBUTING.md)。旧 Publisher、Registry、测试护栏分别见 [装配条件](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/outbox/MerchantOutboxPublisher.java#L20)、[两个映射及布尔校验](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/outbox/MerchantOutboxTopicsConfiguration.java#L17)、[真实 Spring 装配测试](../ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantOutboxSchedulingTest.java) 与 [隔离脚本](../scripts/test-merchant-outbox-pilot.sh)。

## 2. 六项 Review Findings

| ID | 严重级别 | 已验证事实 | 关闭门槛 |
| --- | --- | --- | --- |
| R01-P4-01 | P1 | 启用 `MERCHANT_APPROVED` 模板时，重复审批投递提交两条成功记录并调用两次 `AppPushChannel.send`。原 Notification 缺陷。 | 真实 MySQL 同事件竞争最多一个调用者；两条不同事件均可处理；失败与不明状态可恢复或对账；兼容历史消息方案获批。 |
| R01-P4-02 | P2 | SDK 真实超时打印含 DTO 的 `GenericMessage`，Adapter 短错误无法影响上游日志调用。 | 实际可验证的 Merchant 日志链路中合成名称和编号不泄漏，安全统计和故障诊断仍可用。 |
| R01-P4-03 | P2 | 原初始化清单缺 `merchant-closed`，隔离专项单独创建。 | 启动脚本幂等预置；目标的两条 Topic、路由、队列和 ACL 经有权运维方核验。 |
| R01-P4-04 | P2 | 目标环境时钟误差、DATETIME 映射及领取到完成时间预算未验证。 | 用目标配置与压测/故障演练实测，满足安全不等式，有持续监控和超限停切规则。 |
| R01-P4-05 | P2 | 原探针直调 `onMessage`，Phase 4 切换是隔离 Spring 上下文演练。 | 真实 SDK 容器验证成功、失败、重投与确认，实现部署单活的实际演练。 |
| R01-P4-06 | P2 | 探针及运行脚本存在临时目录，未固化到仓库。 | 新克隆能通过仓库命令独立执行四个下游断言和真 Broker 专项，不依赖临时文件或生产网络。 |

## 3. Notification 的实际处理与故障窗口

```mermaid
sequenceDiagram
    participant B as RocketMQ Broker
    participant L as SDK CLUSTERING 并发监听
    participant C as MerchantApprovedConsumer
    participant S as NotificationService 事务代理
    participant D as Notification MySQL
    participant H as NotificationChannel
    B->>L: merchant-approved
    L->>C: 反序列化后的 MerchantApprovedMessage
    C->>S: send(MERCHANT_APPROVED, null, request)
    S->>D: 开启事务，查询有效模板 LIMIT 1
    alt 找不到启用模板
        S-->>C: 正常返回 null
    else 找到启用模板
        S->>D: INSERT notification_log status=0
        S->>H: 调用第一条匹配渠道
        H-->>S: 返回或抛出 Exception
        S->>D: UPDATE status=1 或 2
        S->>D: 提交事务
        S-->>C: 返回通知记录
    end
    C-->>L: 正常返回后本次回调确认成功
```

- 原入口是 `MerchantApprovedConsumer.onMessage(MerchantApprovedMessage)`，组为 `${rocketmq.consumer.group}-merchant-approved`，默认解析为 `ecommerce-notification-consumer-merchant-approved`。DTO 只有 `Long merchantId` / `String merchantName`。消费者把两者作为模板参数传入，未设置 `userId` 或 `recipient`。当前没有从商家 ID 查找并补齐收件地址的逻辑。两参 `Map.of` 不接受 null 值，空商家名称触发的异常在通知事务前传播，由监听器失败路径处理。实际生产商家名称来自 NOT NULL 列。 [消费者](../ecommerce-notification/src/main/java/com/ecommerce/notification/consumer/MerchantApprovedConsumer.java#L15) · [应用配置](../ecommerce-notification/src/main/resources/application.yml) · [DTO](../ecommerce-common/src/main/java/com/ecommerce/common/dto/MerchantApprovedMessage.java)
- `send` 是从消费者调用的 Spring 代理事务入口。MyBatis-Plus 查询 `template_code`、`status=1` 并逻辑删除过滤，使用 `LIMIT 1`，无显式排序。DDL 无 `template_code` 唯一约束。即使配置多条同码有效模板，本次调用也取一条并只调用第一个类型相等的渠道；历史模板处理没有广播机制。四个实际渠道为 APP_PUSH、SMS、EMAIL、MINI_PROGRAM，源码均仅输出日志。渠道接口返回 void，无外部发送引用、平台幂等键或结果查询。 [send 实现](../ecommerce-notification/src/main/java/com/ecommerce/notification/service/impl/NotificationServiceImpl.java#L43) · [渠道目录](../ecommerce-notification/src/main/java/com/ecommerce/notification/channel) · [模板及日志 DDL](init.sql#L460)
- 新日志包含模板、渲染内容、渠道、用户和收件人、状态及时间，主键是日志 ID。Mapper 使用 BaseMapper，DDL 无事件身份列或唯一约束。先在事务内插入待发送，再调用渠道；正常返回后改成功，捕获到渠道 `Exception` 后改失败，找不到渠道也改失败。若失败记录成功提交，消费者正常返回并确认，项目未发现 `notification_log.status=2` 的自动通知重试任务、补偿或按日志重试入口。管理端可重新发起新发送，用户接口查询历史。 [NotificationLog](../ecommerce-notification/src/main/java/com/ecommerce/notification/entity/NotificationLog.java) · [Mapper](../ecommerce-notification/src/main/java/com/ecommerce/notification/mapper/NotificationLogMapper.java) · [管理端发送](../ecommerce-notification/src/main/java/com/ecommerce/notification/controller/AdminNotificationController.java#L30)
- 渠道调用之后的 `updateById` 及事务提交位于捕获渠道异常之外。数据库抛异常时事务回滚，渠道已经完成的日志/外部发送不能回滚。当前未检查 `updateById` 影响行数；更新 0 行可能仍正常返回成功对象并被 SDK 确认。进程崩溃、数据库提交失败或已提交但确认/offset 未持久化，也可使同一消息再执行。超时异常可能意味着对方已经处理。 [事务与更新](../ecommerce-notification/src/main/java/com/ecommerce/notification/service/impl/NotificationServiceImpl.java#L67)
- RocketMQ Spring 2.3.6 `DefaultRocketMQListenerContainer` 的并发回调在 `handleMessage` 正常返回后给 `CONSUME_SUCCESS`，转换或处理抛出 Exception 则给 `RECONSUME_LATER`（源文件 467–484、512–515、582–603 行）。当前注解默认 CLUSTERING/CONCURRENTLY，`maxReconsumeTimes=-1` 交给 SDK 默认策略。实际重投延迟、发送回重试 Topic、消费组 offset、死信及保留期受端侧和 Broker 配置共同影响，Phase 4 未测生产策略。 **生产确认的证据需含真实回调结果和 Broker 消费进度**。

归档 `downstream-probe.log:40–57` 中，两条 `merchant-approved` 消息拥有不同 msgId，日志显示两次 `AppPushChannel.send`，独立连接查得 status=1 两行。Auth 为 1 账号及 1 角色绑定；Product 目标下架、其他商家未变，共 1 条搜索 Outbox；Seckill 目标状态 2，其他商家未变。该探针制造的是两条相同业务输入的独立 Outbox，经过真实 Broker 后按收到的 wire 数据直调消费，不构成同一 Broker 消息重投或外部 APP_PUSH 投递证据。

## 4. 商家审批状态、事件身份与新增风险

```mermaid
stateDiagram-v2
    [*] --> Pending : 注册新商家 ID
    Pending --> Approved : 审核 action=1 / 审批记录 + merchant-approved
    Pending --> Rejected : 审核 action=2 / 有理由 / 无消息
    Pending --> Closed : 审核 action=3 / merchant-closed
    Approved --> Closed : 审核 action=3 / merchant-closed
    Closed --> Closed : 再次关停 / 提前返回 / 无消息
```

经正常业务入口，同一 merchantId 仅有一次 `0→1`。注册总是分配新 Snowflake ID，按名称查重，不复用既有商家记录。已通过、已驳回或已关停无重开、回待审、同 ID 重新申请或再次审核通过的已定义路由。资料更新 DTO 没有 status 字段。审批用状态 CAS，受影响为 1 后才写审批记录与 Outbox。每条 `merchant_audit.id` 是独立 Snowflake 主键，与商家状态及 Outbox 同事务提交，可作为审批动作的权威身份。现有 enqueue 参数里的 `aggregate_id` 仍为 merchantId，审批记录 ID 未写进消息；Outbox 行有自己的 Snowflake ID，既未进入 payload，也未设为 SDK 消息 key。 [注册/资料更新](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/service/impl/MerchantServiceImpl.java#L42) · [审批事务](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/service/impl/MerchantServiceImpl.java#L129) · [审核表](init.sql#L252) · [Outbox 写入](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxServiceImpl.java#L49)

**历史复现（B-1 已修复）。** 资料更新加载完整 Merchant 实体后调用 `updateById`，实际 SQL 把旧 `status` 一并写回，WHERE 无原状态校验。本轮在隔离 MySQL 使用两个连接及 latch：资料更新读取 PENDING 后停在 updateById 前，审批事务提交 APPROVED，再放行资料更新。SQL 如下，实测状态恢复 PENDING；第二次通过最终得到两个审核记录和两条 Outbox。这是非预期状态回退产生的两条独立记录，不能视为两次合法业务审批。它同时证明以 merchantId 或内容指纹永久判重会掩盖生产端事件差异。建议商家团队另行批准资料更新只更新允许字段或增加状态并发保护；通知去重不能修复已生成的两条审批。试点需独立验证该竞态已治理，或批准并验证临时运营门槛能够防止状态回退。 [资料更新](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/service/impl/MerchantServiceImpl.java#L74) · [审批 CAS](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/service/impl/MerchantServiceImpl.java#L142)

```sql
UPDATE merchant
SET name=?, status=?, created_at=?, updated_at=?
WHERE id=? AND deleted=0
```

分析探针 `/tmp/ecommerce-outbox-phase41a.a6G8IS/MerchantApprovalRace.java`，原 SQL 和 `status=1→0→1`、`approvals=2 outbox=2` 见同目录 `stale-profile-probe.log`，退出码 0。本次无生产修改，也未对该探针计入归档的 1402 项。

| 场景 | 变化的标识 | 正确处理 |
| --- | --- | --- |
| 同一 Broker 消息重投 | 重投的投递次数、offset、retry Topic 及物理消息标识可能不同；可追溯原标识，并非业务主键。 | 同一审批事件只分配一次处理权。 |
| 同一 Outbox 行重发 | Outbox ID 不变；每次新的 SDK 发送可能产生新 msgId。Phase 4 已实际观察到该情况。 | 审批事件 ID 不变，跨 msgId 归并。 |
| 两条 Outbox 表达同一审批 | Outbox ID 与 msgId 均不同；若生产者重建时保留同一审核记录 ID，可归并。 | 以审批记录 ID 区分。这是业务判据，消息体相同本身不能证明同一动作。 |
| 同商家两次独立审批记录 | 审核记录 ID 不同。当前无合法的同 ID 再审核入口；实际状态回退可以意外产生两条。如果未来业务批准重开，合法两次动作也会有不同审核 ID。 | 保留不同事件身份，单独治理非法状态回退。未来支持重新审批时无需改幂等键。 |

SDK 支持在 Spring `Message` header 中传 `RocketMQHeaders.KEYS`，`RocketMQUtil` 178–186 行调用 `rocketMsg.setKeys`。该 key 供检索和传递，Broker 不据此做业务去重。当前旧 Publisher 和 Adapter 均以 DTO 对象发送，SDK 710–724 行构建空业务 header 的 Spring 消息；公共 Transport 只接收 topic + payload，原类型监听器也只得到解析后的 DTO。使用 header 携带身份需要 Producer、适配 seam 和消费者读取路径合同变更审批。 [旧发送](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/outbox/MerchantOutboxPublisher.java#L57) · [Relay 发送](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/DefaultOutboxRelay.java#L90) · [Transport 接口](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxTransport.java#L12)

## 5. 现有幂等能力与方案比较

库存模块已有 `inventory_event_log` 的 `UNIQUE(topic,order_no)`、订单业务锁和状态更新。库存写入、处理记录可由同一个本地事务约束；该模式提供数据库竞争语义参考，表和锁属于库存。Auth 的用户名与角色绑定唯一键直接保护本地实体，Product 用商品行锁和状态 CAS 保护本地状态及搜索 Outbox，Seckill 的状态设置天然可重复。项目已有生产者 Outbox 状态、重试和人工恢复；订单及会员有各自的业务 CAS/锁与补偿键。未发现可供 Notification 复用的通用持久化 Consumer Inbox、通知任务队列或渠道幂等/查询协议。现有 `notification_log` 只能作为结果，成功历史无法推出发生的是哪个审批事件。 [库存事件唯一键](sql/migrations/2026-05-28-inventory-event-log.sql) · [库存处理](../ecommerce-inventory/src/main/java/com/ecommerce/inventory/service/impl/InventoryMessageServiceImpl.java#L103) · [Auth 审批处理](../ecommerce-auth/src/main/java/com/ecommerce/auth/service/impl/MerchantAccountProvisioningService.java) · [Product 关停处理](../ecommerce-product/src/main/java/com/ecommerce/product/service/impl/ProductServiceImpl.java#L538)

| 方案 | 键、竞争、事务及恢复 | 影响和取舍 |
| --- | --- | --- |
| A. 复用现有业务键/唯一约束 | 复用审核 ID 做键可保留业务语义，但 Notification 收不到该 ID，现有 log 仅有发送行主键。用 merchantId、内容指纹、模板 ID 或 MQ msgId 替代会漏掉重发或者抹掉独立事件。在同一事务先查历史再发，两个消费者可共同通过查询；用确定性日志主键并单独提交可以串行，仍需表达开始与结果不明。 | 仅变 Notification Consumer/Service 的实现成本低，但无足够的既有约束。若增加 log 唯一列或复用其可见状态，需 DDL、历史策略及通知接口回归，且渠道故障窗口仍在。回滚应用不能盲目重放。保留审核 ID，采用独立记录。 |
| **B. Notification 专用持久化幂等记录** | `(source, approval_event_id, purpose)` 唯一键并发去重，短事务 CAS 获得唯一发送权，渠道调用在事务外，结束用调用尝试 ID 做 CAS。调用前可确认安全的失败与发送结果不明分开；前者走 SDK 重投，后者人工对账。 | Merchant 携带审批 ID；Notification 专用表与小范围实现；现有日志和其它通知入口不迁移。需要隔离 MySQL 并发和故障矩阵。回滚保留幂等记录，启用通知时不能切回丢弃身份的处理路径。无渠道幂等时仍有不明状态与人工处置成本。 |
| C. Consumer Inbox | 同源审批 ID 唯一收件。事务提交 Inbox 后确认 MQ，后台认领再处理。能分离重投与执行，但 Inbox 已确认、执行者崩溃、外部发送结果不明仍需执行状态和对账。 | 增 Inbox DDL、轮询调度、积压监控及重驱工具；消息身份依然必须变更。需双重幂等、失败及积压测试。停消费者和任务后才能回滚，且要保留未完成 Inbox。当前仅一条通知路径，建设通用 Inbox 的成本较高。 |
| D. 通知任务 + 渠道幂等 | 本地事务持久化通知任务和唯一事件键，Worker 用审批 ID/用途派生稳定渠道请求键；支持渠道查询或幂等时可以在未知结果后受控重试。渠道不支持时仍需保留未知状态。 | 增任务表、调度、渠道接口及分发状态；异步执行改变原时序。需要渠道沙箱端到端故障测试。停 Worker、对账在途任务、保留任务后才可回滚。若未来接入真实通知平台，有单独的治理价值。 |
| 对比用 Redis SETNX | TTL 过短时在途发送后可再获锁；过长或崩溃时未发送也可能被挡；Redis 与 MySQL/渠道没有共同事务，故障恢复不能仅依靠锁续期。 | 需要另一份可运维状态及跨存储测试；若再加 MySQL 台账已覆盖 B 的核心。Redis 不进入本次推荐。 |

先提交去重标记再调用可能发生“已保留、尚未发送就崩溃”。先发送再提交可能发生“已发送、尚未记录就崩溃”。单个 DB 事务不会撤销渠道已完成的动作，且会延长锁持有时间。B 优先防止自动重复发送，同时把不能确认是否发送的记录作为明确运维项保留下来。真实渠道无稳定请求幂等键或权威结果查询时，方案不能承诺外部 exactly-once。

## 6. 推荐方案 B 的执行契约

### 6.1 事件身份和兼容部署

- 生产者在 `audit(action=1)` 创建记录后使用同一 `merchant_audit.id`。建议在 `MerchantApprovedMessage` 增加可选字符串 `approvalEventId`（正十进制、无前导零，按正的有符号 BIGINT 校验）。保持原 Long 商家字段、名称及 Topic，两个发送路径从同一个审批 Outbox 读取同一个 ID。只在新记录中写实际 ID，旧消息缺失仍可解析。可选的新字段需要单独批准，并以真实存储 JsonMapper、SDK converter、旧 Auth/Notification 版本组合验收未知字段行为。保留既有两份黄金样本，新增样本说明新契约。若任一旧消费者拒绝新增字段，须先部署兼容 reader 或另行审批 header 方案，不能直接滚动发送。方案不要求修改公共 Relay 或 Adapter。
- Notification 唯一键 `(source='merchant.approved', approval_event_id, purpose='MERCHANT_APPROVED')`，用非空、规范化字段组成。商家 ID、选中的模板、渠道及本地日志 ID 属于校验/快照，不进入去重键，避免模板变更导致重复发送。当前每事件只选一个渠道。未来明确支持多收件人或多渠道时需审批用途/收件目标的粒度；本次不增加广播。重复键若对应不同 merchantId、不同事件身份或不符合审批合同，拒绝合并、记录安全告警并按非预期数据处置。
- **历史消息必须有批准的处理策略。** 当前 payload 无审核 ID，历史日志也无编码后的事件键，不能用 merchantId、msgId 或时间近似自动补造。上线前分别清点 Producer 的 PENDING/FAILED/到期与活动 SENDING、Broker 消费积压、重试与死信、允许的历史手工重放窗口。优先在旧路径受控处理能确认的积压，对剩余缺 ID 消息走隔离/人工对账，确认后按批准的审核 ID 创建受控重放。不自动重发历史成功通知。只读确认历史通知是否完成后再决定补发；未获批准前保留当前行为的兼容版本，不批准启用试点。在启用严格模式后，缺 ID 不得静默发送或提前确认丢弃；需有可观测失败及已验证的死信/保留与人工处置。
- 已禁用或缺失模板首次处理决定是否持久化 `SKIPPED`。推荐持久化并确认同一事件，即同一条审批在模板后来启用后不会因重投而首次发送。与旧路径在重投时重新匹配模板有差异，须人工批准；批准前保留原行为的证据。原来模板的单选逻辑及其他 Notification 入口不变。

### 6.2 持久化边界和渠道调用

建议新增 Notification 自有的 `merchant_approval_notification` 表。字段包括事件唯一键、merchantId、所选模板/渠道/通知日志 ID、状态、尝试 ID、认领及完成时间、安全错误分类和可选渠道引用。渠道所需数据按一次快照渲染，复用原日志内容；在该路径对显示字段与留存策略进行审批。历史通知表无需批量改写。现有泛用 `send` 入口保持，原 Merchant 消费者只调用窄业务入口。表访问由 Notification 实现封装，唯一键冲突后在独立事务读取胜者结果；应用判断不依赖非锁定的快照查重。需要批准 DDL、索引、记录保留时间及权限。

```mermaid
flowchart TD
    A["SDK 调用 Merchant 审批通知入口"] --> B["校验事件 ID"]
    B -->|"缺失、非法或冲突"| Q["由已审批的异常、重投和死信流程处置"]
    B -->|"合法"| C["短事务写或读事件台账，选择模板"]
    C -->|"模板不可用，策略已批准"| K["SKIPPED，确认消费"]
    C -->|"新记录或安全恢复"| D["READY"]
    C -->|"已终结或调用中"| E["不再调用渠道，按持久状态应答"]
    D --> F["短事务 CAS：READY → SENDING，写待发送日志，提交"]
    F -->|"获权 0 行"| E
    F -->|"获权 1 行"| G["事务外执行渠道调用"]
    G -->|"正常 / 明确失败"| H["新短事务用 attemptId CAS 写 SENT / FAILED 与日志"]
    G -->|"超时、应答丢失或进程停止"| I["SENDING 暂存，超时后列为 UNKNOWN"]
    H -->|"提交失败或结果不明"| I
    H -->|"提交成功"| J["确认消费"]
    I --> L["安全日志及人工/渠道结果核查，禁止自动再次发送"]
```

| 状态及事务 | 契约与可观察结果 |
| --- | --- |
| READY / SKIPPED | 事务一以唯一键持久化一次。选中模板后固定渠道与内容快照；缺/禁模板可在经批准的语义下记 SKIPPED，无通知日志和调用。记录写入失败或确认回滚时让 SDK 重投。在 READY 时发现真正尚未获权，可由原消息重投或批准的恢复入口继续。 |
| SENDING | 事务二用真实 SQL CAS，条件为事件键和 READY，生成唯一 attemptId 并与最多一条待发送日志一起提交。隔离观察者须能看见提交后才允许调用渠道；状态更新 0 行的竞争者不调用。消费者正常返回仅限该事件已由另一事务持久接管或已终结。知晓未进入渠道前的本地故障可通过原 attemptId CAS 明确退回 READY，原日志 ID 保持。 |
| SENT / FAILED | 渠道调用在短事务外，正常结果用事务三检查事件键、SENDING、attemptId，同时落台账和日志，影响行数需确认。渠道可证明未完成的明确失败保持原状态 2 与成功确认消费的契约，不新增自动渠道重试。没有匹配渠道也保持失败语义，不调用任何渠道。 |
| UNKNOWN | 在 SENDING 已提交后进程可能尚未发送就停止，也可能已发送而缺少结果。超时、完成 0 行/异常、JDBC 提交应答丢失等不允许盲目重新获取发送权。先查同 attemptId 在库中的真实提交，再由对账入口按判断 CAS 标记 UNKNOWN 或已知结果。已收到的本地成功结果可用于重试**写状态**，且只允许同一 attemptId。未证明未发送时不重发；若以后渠道提供权威结果查询或稳定请求键，再独立批准安全重发。 |
| 运营可见性 | 发送权占用期间待发送日志会比旧单事务更早对外可见，字段和成功/失败含义保持，需要审批这一时序变化。至少监控 READY 年龄、SENDING/UNKNOWN 积压、去重命中、失败、影响零行、缺少事件 ID 与审批身份冲突；在允许的窗口保留台账和便于核对的渠道引用。 |

SENDING 的时限用于告警，不用作自动抢占。仍在运行的尝试和人工判定必须按相同 CAS 条件互斥；过期也不代表渠道未执行。若首次提交在 READY 后崩溃，库内有可恢复的记录且无渠道副作用；若在 SENDING 后崩溃，可能无法确认发送，推荐人工处理并显式承认可能有未通知事件。此设计不默认引入额外 Worker、Redis 或公共 Inbox。若审批要求自动处理所有不明状态，应先批准支持查询或幂等的渠道协议，再采用任务方案。

### 6.3 兼容与回滚

计划使用扩展式 DDL，再部署兼容消费者，随后在旧/新发布器均可携带审批 ID 的版本启用生产者合同，最后按批准策略启用严格消费者与试点开关。验证旧 SDK reader 对新字段的容忍度之后才允许过渡。原审核、Outbox 写入仍为一个事务，租约、退避、Topic、订阅组名称保持。老审批和通知历史不迁移、不删除。关 Relay 回滚仅恢复旧调度路径，业务键仍由同版本的两种发布器从消息体保持。若要回退到不传身份或不消费幂等记录的版本，须先停止相关消费、完成账务/渠道对账并获得单独批准方能处理历史，避免已确认通知再次执行。保留新增表和所有证据，DDL 回撤独立审批。

## 7. SDK 日志安全设计

| 位置 | 真实行为 |
| --- | --- |
| RocketMQ Spring 2.3.6 | `RocketMQTemplate.java:63` 使用实际 logger `org.apache.rocketmq.spring.core.RocketMQTemplate`。对象发送走 710–724，普通发送在 680–699 catch 中输出 destination、Spring Message、Throwable，再以原 cause 构造 MessagingException。另一个定时/delay 重载在 663–665 有同样风险。 |
| 真实 Phase 4 超时 | `pilot-final.log:146` 的 `GenericMessage` 同时出现合成商家名称和 ID、Spring headers。随后是 `RemotingTooMuchRequestException: sendDefaultImpl call timeout`。**这个具体 cause 未显示原 payload**，泄漏来自格式化 Message 参数；其他转换器、Broker 和运行异常仍可能把正文放进异常消息，不能因此放行完整 cause。 |
| Merchant 旧 Publisher | catch 警告传异常对象，写 `last_error` 时使用原异常消息。仅屏蔽 SDK logger 无法覆盖这里。 |
| Relay/Adapter | 发送已知异常主要存安全短消息，保留 cause 供传播，公共调度按失败分类、操作和异常类型/frames记录。永久失败 WARN 仍带 `aggregateId`，对 Merchant 即商家 ID；不能称所有 ID 都已脱敏。 |
| 其它实际日志 | Notification 现有消费 INFO 记录 merchantId，渠道输出正文；SDK 监听转换失败会打印字符串。在扩展试点日志验证时需按原生产数据分类判断可见范围，避免仅验证 Producer 一处。 |
| 框架与转发 | 本地归档为 Boot/SLF4J 的应用输出，没有找到仓库独立日志 Appender/Filter 或 Collector 配置。演示脚本把 stdout/stderr 写服务日志文件，Compose 另收集中间件日志。目标容器日志驱动、异步 Appender、Collector 路由、重放缓存、S3/索引、备份保留及 RBAC 未验证。 |

证据：[旧 Publisher 日志](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/outbox/MerchantOutboxPublisher.java#L60) · [Relay 失败日志](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/DefaultOutboxRelay.java#L115) · [公共批次日志](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxRelayScheduler.java#L18) · [Adapter 异常分类](../ecommerce-outbox-rocketmq/src/main/java/com/ecommerce/outbox/rocketmq/RocketMQOutboxTransport.java#L30) · [演示日志重定向](../scripts/start-demo.sh#L167)。SDK 源码复核使用本地 Maven `rocketmq-spring-boot-2.3.6-sources.jar`。

优先评审 Merchant 局部配置。可对 SDK 这个 logger 禁止其原始输出（`logging.level.org.apache.rocketmq.spring.core.RocketMQTemplate=OFF` 只限 Merchant）并保留安全失败诊断。若局部通用级别影响其他诊断，改为只匹配这个 logger 的同步/异步发送异常事件，在消息格式化、异步入队与分流前丢弃原参数/Throwable，再保留安全的失败分类、Topic、Outbox 行 ID、重试、耗时及操作码。基于已渲染文本的正则脱敏难以覆盖嵌套 cause 和换行，应用侧已阻止原始事件进入日志优先于 Collector 端补救。旧 Publisher 回滚时必须另测 full stack 和 `last_error` 路径，确有泄漏时评审仅限该入口的安全诊断替代或定向丢弃。聚合 ID、现有消费者日志和渠道输出若不符合目标数据分类，应在对应作用域做最小过滤。目标日志平台按最小权限与必要保留期管理，不能代替源头防泄漏。SDK 本体与全局错误日志保持。

验收以不同的合成名称、编号验证审批/关停及故障路径，使用隔离 Broker 暂停制造真实超时，另覆盖转换失败、永久失败日志、旧路径及模式切换。逐层检查原始 stdout/stderr、文件 Appender、异步输出/重启冲刷、可访问的测试转发目的地与 `last_error`，均断言敏感标记不出现且能关联安全故障记录。用无副作用的 Logger 消息验证正常错误未被全局关闭。目标 Collector 和访问/保留策略未核验前保持发布阻塞。

## 8. Topic 初始化设计

`docker/rocketmq/init-topics.sh:17–27` 配置 `merchant-approved:4`，无 `merchant-closed`；`scripts/start-middleware.sh`、PowerShell 对应入口及 `scripts/start-demo.sh` 独立维护 Topic 清单，同样缺少该项。Compose 使用 RocketMQ 5.5.1 镜像、单独 NameServer 和 Broker，Broker 挂载 `broker.conf`，本地 `autoCreateTopicEnable=true` 能掩盖缺项。未发现 Compose 默认将这些脚本作为 Broker 启动入口；独立运行脚本先等待并调用 mqadmin，其原始循环按输出判断成功，最后仍打印已初始化，不能单凭最后一行断言路由可用。Phase 4 隔离脚本用 `autoCreateTopicEnable=false` 并显式创建两项且查询路由。目标环境的 Broker、集群、ACL 和实配队列未核验。 [独立 Topic 脚本](../docker/rocketmq/init-topics.sh#L17) · [Compose](../docker-compose.yml#L59) · [Broker 配置](../docker/rocketmq/broker.conf) · [Bash 中间件](../scripts/start-middleware.sh) · [PowerShell 中间件](../scripts/start-middleware.ps1) · [Demo](../scripts/start-demo.sh#L250)

建议在实际调用的本地初始化清单补齐 `merchant-closed`（初次本地分配建议沿用 4 读/4 写队列，隔离测试的 1 队列保持专用于测试）。按幂等预置实现两项的发布前确认：

1. 以指定 NameServer 和目标集群做有界查询。使用 `mqadmin topicRoute -n <namesrv> -t <topic>` 核对已存在路由，包括 Broker、集群归属、读写权限及实际队列。区分 Topic 不存在、路由未传播、ACL 拒绝、NameServer 不通；后几类直接报错。
2. 仅缺失时用获批 Broker 及预期读写队列创建，后续再次查询并核验配置；重复运行若配置一致则无改动。配置漂移、部分 Broker 缺路由时显式失败并由运维决定，避免重复运行覆盖现有队列数量。初始化失败必须返回非零。
3. 用隔离凭据在关闭自动创建条件下验证两轮执行、Producer 可发布、消费组有订阅及消费权限、未批准的凭据无法访问，验证实际生产证据另由目标环境管理员提供。确认 Auth/Notification 组可消费审批，Product/Seckill 可消费关停，及有效 Broker/队列的可达性。ACL 机制和凭据来源以目标部署为准。本轮未对生产 Broker 或其配置写入或探测。

## 9. 下游测试资产与完整监听器验证

把探针断言归入各服务拥有的测试，隔离脚本负责跨模块编排。这样生产模块之间不增加依赖，测试无需将临时脚本及 classpath 搬进其他模块，使用项目既有 Maven 测试依赖。不使用 test-jar 的跨模块相互引用。每个服务先运行真实数据库处理集成测试，跨 Broker 编排窗口再验证真实 listener。所有共享连接参数来自脚本，随机回环端口、一次性 schema/guard 和账号，注入故障和 SQL 验证均限定到隔离数据源。Consumer Group 使用稳定的随机试点后缀，重启步骤保留本次组名以验证 offset。测试过程以 latch、原始 SDK 状态或独立数据库查询协调，有界超时。未准备测试环境、缺 Topic/订阅或迁移失败时专项直接失败，不能计入通过。

| 测试归属 | 固化的关键断言 |
| --- | --- |
| Notification | 用已提交的两条旧合同载荷先证明当前重复业务结果。未来正式回归在审批 ID 方案上验证同一审批两次输入只有一次处理权与一次渠道调用，持久化成功/失败/未知正确；历史兼容从原两字段样本单独验收。测试渠道替身计量调用、故障、事务边界，不宣称外部平台实际发送。 |
| Auth | 同一 ID 第二次审批通知后仍为一个账号和一个角色绑定；账户属性不变；已撤销绑定仍保持原审批重放策略。使用原 schema、MyBatis 和事务代理。 |
| Product | 同一关停重放只生成一条 `product-search-sync`，原目标商品状态及 payload 保持，其他商家的商品状态不变。 |
| Seckill | 同一关停重放后目标会话为状态 2，其他商家会话不变，无新增业务事件。用迁移提供真实 merchant_id，保留独立连接查库。 |

**至少一条完整 Consumer 容器链路**以 Notification 为强制入口。启动真实 RocketMQ Spring 自动注册的 `DefaultRocketMQListenerContainer`、原 MerchantApprovedConsumer、真实 Notification MyBatis/事务代理和实际 DDL；隔离上下文可禁用 Nacos 注册，渠道可用受控替身。等待容器启动、NameServer 可见路由、实际分配队列后发消息。通过 SDK 5.3.2 真实 PushConsumer 的测试 ConsumeMessageHook 观察回调状态与 `reconsumeTimes`，只记录消息身份及状态；独立读取实际消费组进度和 DB 事务提交来佐证。禁止用直接调用容器的 `handleMessage` 或 SDK 的管理端直接消费 API 代替真实回调。

1. 正常消息需观察 `CONSUME_SUCCESS`、消费组 offset 推进、数据库 1 条通知及 1 次渠道调用。
2. 第一次仅在领取/写记录开始前注入可回滚数据库异常。实际监听返回 `RECONSUME_LATER`，观察重投且 `reconsumeTimes` 增长、之后处理成功，最后 offset 及 DB 状态符合预期。测试延迟可通过隔离 Broker 审批的短档位控制，不能把该档位当作生产值。
3. 再用两次真实 SDK 发送同一审批 ID，断言不同 msgId、仍只一次渠道调用；重启同组后重投消息及正向对照，使“没有第二次副作用”与“第二次没有被消费”可区分。使用独立 poison/死信用例观察耗尽与人工处置。
4. 使用真实 Merchant 旧 Publisher 和 Relay 两轮发送，核对两版 wire 和消费者兼容。生产试点门槛要求四个下游实际部署监听器、消费组和切换流程分别验证；本地完成 Notify SDK 容器专项不代替生产检查。

### 测试矩阵

| 编号 | 场景 | 验收证据 |
| --- | --- | --- |
| 01 | 正常审批与启用模板 | 真实 Merchant 审批记录 ID 与存储/wire 一致；真实监听成功，独立连接各见一条台账与成功日志。 |
| 02 | 同事件顺序重复 / Broker 重投 | 回调分开时仍用同一键，确实消费两次，只有一个 DB 处理权。 |
| 03 | 同事件不同 msgId、同 Outbox 重发、两行 Outbox | 实际 Broker 两次 SEND_OK 且收到两个 ID。三种重复形态仍使用同一审批键、只一次渠道副作用。 |
| 04 | 双消费者同时处理 | 两独立连接，latch 对齐唯一键插入；用 `performance_schema.data_lock_waits` + `threads` 绑定实际等待方/阻塞方的 CONNECTION_ID；一条唯一记录、CAS 影响行数分胜负、一条真实通知结果。跨连接查库，不能只核对 mock verify。 |
| 05 | 不同商家相同时间；同一商家不同审批 ID | 两事件均各处理一次，使用合成不同审核记录模拟未来合法事件；当前真实入口不接受普通二次审批。另保留陈旧写回探针的实际证据，商家修复另批。 |
| 06 | 模板不存在 / 禁用后重投 / 后启用 | 原路径不发送；新路径如批准 SKIPPED 验证终态与后启用重投，包括缺模板和禁用两种。 |
| 07 | 多条同码有效模板、配置多渠道、找不到渠道 | 原查询 `LIMIT 1`，测试只断言处理一条有效模板与只调用匹配渠道，不固化数据库未承诺的选择顺序。无渠道落 status=2，确认后无自动重投。 |
| 08 | 三个发送前窗口 | 记录写入失败、READY 提交后进程停止、安全的调用前故障分别验证无副作用、数据库回滚/READY 恢复；SENDING 提交后停止时保留未知证据，不能误标“已发送”。 |
| 09 | 渠道明确失败 | 真实事务提交 FAILED/status=2，SDK 确认，原无自动渠道重试语义保持。 |
| 10 | 渠道成功后 DB 更新失败、影响 0 行、commit 响应丢失 | 受控渠道证明一次已执行；独立查库确认 SENT 或保留原 SENDING/UNKNOWN。对同一尝试只重试持久化，不发第二次。 |
| 11 | 渠道超时但实际已执行 | 可控渠道先登记副作用再超时。UNKNOWN 被告警，重复消息不再次调用，人工可核对。 |
| 12 | Tx 回滚与应用重启 | 幂等记录插入/日志提交在真实事务中故障注入，重启保留同隔离 DB 和 group，观察重投与持久化恢复。不可用测试外层事务包住服务调用。 |
| 13 | 历史字段缺失、旧消费者、新旧交叉读 | 保留两份冻结样本逐树校验，增新字段版本样本；验证 Auth/Notification 旧 consumer 的实际 converter，验证批准后的隔离/重放，历史已成功无自动补发。 |
| 14 | 下游四组, 日志, Topic 预置, 切换 | 按前述四个服务持久化断言；真 Broker 超时不泄漏合成标记；重复预置不覆盖队列；旧→新→旧期间只有一个发布路径。 |

## 10. 原规划文件、阶段和验收命令（历史）

下表记录原计划，文件名及阶段分工可能与实际归档不同。

| 阶段 | 预期文件 |
| --- | --- |
| 4.1B-1 固化复现 | `ecommerce-notification/src/test/java/com/ecommerce/notification/consumer/MerchantApprovalListenerIT.java`、`ecommerce-auth/src/test/java/com/ecommerce/auth/consumer/MerchantApprovedReplayIT.java`、`ecommerce-product/src/test/java/com/ecommerce/product/consumer/MerchantClosedReplayIT.java`、`ecommerce-seckill/src/test/java/com/ecommerce/seckill/consumer/MerchantClosedReplayIT.java`。复现先运行旧代码，保留原缺陷证据；后续回归断言新契约。复用并评审扩展 `scripts/test-merchant-outbox-pilot.sh` 的专项入口、服务账号及 DDL。 |
| 4.1B-2 审批键与通知实现 | `ecommerce-common/src/main/java/com/ecommerce/common/dto/MerchantApprovedMessage.java`（仅在字段获批后）、`ecommerce-merchant/src/main/java/com/ecommerce/merchant/service/impl/MerchantServiceImpl.java`（仅传既有审核 ID）、`ecommerce-notification/.../consumer/MerchantApprovedConsumer.java`、`ecommerce-notification/.../service/impl/MerchantApprovalNotificationService.java`、专用事务协作者、持久化实体与 Mapper、`docs/sql/migrations/<批准日期>-merchant-approval-notification.sql`，以及同属 Notification 的 `MerchantApprovalNotificationMySqlIT.java`。新增有审批 ID 的 Merchant 样本保留旧样本。另行审批资料写回竞态治理。 |
| 4.1B-3 日志与 Topic | Merchant 本地日志 profile 配置；经故障验收确定是否还需要旧入口安全日志替代。扩展实际入口覆盖的 `docker/rocketmq/init-topics.sh`、`scripts/start-middleware.sh`、`scripts/start-middleware.ps1`、`scripts/start-demo.sh` 中必须改的清单/预置检查。隔离测试扩展日志和重复初始化断言。 |
| 4.1B-4 集成与签署 | 既有脚本加真实 listener 入口，更新专项报告和目标环境演练记录。按门槛分别签署代码、本地验收、目标验证及生产发布。 |

以下为原拟验收命令，实际执行记录见 B-4 报告。专项入口使用新克隆的源码和既有 Docker Compose 构建固定版本镜像，Maven 每次依托 reactor，绝对 `/tmp` 探针路径不进入测试代码。显式选择 IT；专用命令配置的测试没有发现则失败，并对账预期测试类与数量。

```bash
docker compose build rocketmq-broker
scripts/test-merchant-outbox-pilot.sh -- mvn -B -ntp -pl ecommerce-merchant -am \
  -Dtest=MerchantOutboxBaselineIT,MerchantOutboxRelayIT,MerchantOutboxSchedulingTest,MerchantOutboxPublisherTest \
  -Dsurefire.failIfNoSpecifiedTests=false test

# 历史命令草案，测试类和脚本参数以归档版本为准。
scripts/test-merchant-outbox-pilot.sh -- mvn -B -ntp \
  -pl ecommerce-notification,ecommerce-auth,ecommerce-product,ecommerce-seckill,ecommerce-merchant -am \
  -Dtest=MerchantApprovalListenerIT,MerchantApprovalNotificationMySqlIT,MerchantApprovedReplayIT,MerchantClosedReplayIT \
  -Dsurefire.failIfNoSpecifiedTests=false test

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

全仓以 1402 项归档结果为基线，独立报告原 8 项和新增真实隔离 IT，各专项零失败、零错误、零跳过，不能用 `-Dsurefire.failIfNoSpecifiedTests=false` 掩盖漏执行。候选 07 锁等待、负向等待、路由、三调度、契约和包图仍通过原资产验收。本轮已核对历史正式七步与真 Broker 日志、执行独立商家竞态分析探针；未重跑整套 Maven，当时未执行上述拟议测试。

## 11. 生产发布检查表（原始门槛）

以下均需目标环境的证据及有权人员签署。Phase 4 本地结果只支持默认关闭的代码归档。

| 门槛 | 设计时状态与验收内容 |
| --- | --- |
| 1. 通知重复副作用 | 阻塞。确认审批身份传递、真实竞争保护、历史消息策略及不明结果处置。资料更新状态回退另行治理或验证批准的运营约束。 |
| 2. SDK 日志安全 | 阻塞。用合成名称、ID 验证真实超时后的本地输出、目标 Collector、归档与转发，对照安全故障计数。核查最小权限和保留。 |
| 3. 两个 Topic 和 ACL | 待验证。对两个 Topic 取得实际路由、Broker、读写队列和生产/消费权限证据，验证禁用自动创建下也可正确发布和消费。 |
| 4. 实际消费者装配 | 待验证。确认 Auth、Notification、Product、Seckill 各实际监听容器、镜像版本、Topic 和解析后的组及订阅。 |
| 5. 消费确认和重投 | 待验证。验证真实回调结果、消费 offset、已知失败到恢复及死信处置；重投同一审批不应重复调用通知渠道。 |
| 6. 时钟同步 | 待验证。记录所有候选 JVM 所在节点的 NTP source、偏差、误差界限、采样时间与守护告警；时钟回拨、节点 suspend 或超限立即停止扩容/切换评估。 |
| 7. JVM、MySQL 和 JDBC | 待验证。统一各运行实例的固定 offset；对比应用 `ZoneId.systemDefault()`、DB `@@global.time_zone`、`@@session.time_zone`、`@@system_time_zone` 和 JDBC 有效 `connectionTimeZone`/`serverTimezone`、会话强制时区设置。用隔离环境两实例分别写/读同一 DATETIME 秒边界并验证等值 CAS，核对 JVM 偏移和 DB 默认值。仓库 `Asia/Shanghai` 配置与隔离 probe 的 UTC 成功不能替代目标映射。 |
| 8. 单条最大耗时 | 待验证。对目标配置的同构环境，从成功领取前的最早足以保守估算的时间到 CAS 返回，以单调时钟测量 `D`。涵盖转换、同步发送默认 3000 ms 及实际 SDK 重试/路由、两端数据库、线程调度和暂停。记录峰值和故障下的安全上界，不能用整批耗时或平均值代替。 |
| 9. 秒级安全条件 | 待验证。以每节点相对同一参考基准的最大误差含测量不确定度作为 `S`，目标需满足 `D + 2S + 1s < 120s` 且有安全余量。对秒截断、偏差、租约过期和旧 CAS 做同构验证。不能从默认超时配置推出成立，也不能承诺消除秒级 ABA 风险。 |
| 10. 调度配置 | 待验证。有效批次保持 20、固定延迟 5000 ms，120 s 租约保留。监控领取到完成和批次耗时分别记录。 |
| 11. 发布策略 | 待验证。目标选择 Recreate 或 scale to 0 → deploy → scale up，防止滚动期间混用旧、新发布路径。演练记录编排事件、版本和停止时间。 |
| 12. 停止全部旧实例 | 待验证。查全部 Pod 实例和调度活跃证据，旧任务都停后才能启动新路径；核对在途 SEND_OK 和状态更新风险。 |
| 13. 活动租约自然到期 | 待验证。库存量、最早/最晚到期及在途发送留档。等待原租约到期，不清表、不强制重置活动租约、不复活 SENT。 |
| 14. 单副本新 Relay | 待验证。确认只有一个新调度，核对 Registry 两个 Topic、历史到期可继续、消费端幂等生效。达第 6–9 项之前不允许多实例切换。 |
| 15. 监控和告警 | 待验证。按第 6 节状态台账及 [Phase 4 只读查询](phase-4-outbox-relay-report.md#6-单轮询切换监控和回滚) 建立 PENDING/FAILED/SENDING、到期与耗尽、最老待处理年龄、Relay 批次分类、SDK/DB 失败、下游消费 lag、UNKNOWN 和对账视图。限定日志访问范围。 |
| 16. 异常反向切换 | 待验证。先全停新 Relay，再用仍保留审批身份与 Phase 1 CAS 修复的旧调度启动，保持 Notification 去重状态及 consumer group；故障演练须证明无双发布、历史记录继续处理及不明状态可对账。 |
| 17. 观察期与量化验收 | 待批准。建议先以单副本观察至少 72 小时且覆盖一次代表性业务高峰、两条 Topic 的真实业务动作和一次受控异常后的恢复。低流量时延长至达到提前批准的事件样本量，SLA 与日常事件量未知，不能将 72 小时本身视为通过。 |
| 18. Phase 5 独立授权 | 不满足。全部门槛签署、试点观察期达标，渠道/日志/幂等风险得到批准处置，并另行授权各业务服务迁移。 |

建议把同一审批 ID 的额外渠道调用、无解释的 UNKNOWN/SENT 状态更新失败、敏感标记、未预期 DLQ/Topic 解析或有效时钟预算违约，作为单次即暂停审核的信号。对正常重试、`leaseLost`、非终态积压和最老待处理年龄，发布前用实际历史和 SLA 定基线。例如先约定年龄告警为 SLA 预算的 50%，达 100% 触发停切；按目标峰值取样设置连续 3 个监控窗口的持续积压告警。观察期只接受批准样本中 0 次重复渠道调用、0 条未解释缺失或未知结果、0 个泄漏标记、100% 观察样本可由审批 ID 关联到最终账本，且故障恢复耗时不超过批准 SLA。观察不到足够样本或没有监控覆盖的窗口须延长，不填造生产吞吐与阈值。

回滚顺序遵循第 16 项，默认仍可保持旧发布路径。消息格式换代、历史异常重放、通知暂停/补发及外部渠道处置都须按事件账本和审批单处理。若上线架构允许单独暂停该通知消费，须核对 Broker 保留和重试窗口，停止消费期间的延迟与潜在丢失风险须获人工批准。


### Phase 4.1B 人工 Review 约束

| 决策 | 原评审约束 |
| --- | --- |
| R01-P41-01 商家状态回退 | 资料更新仅写入口拥有的字段，保留原名称查重、null/空字符串、更新时间、逻辑删除、返回值和事务边界。不得改审批状态机、事件或 Outbox，具体红/绿证据见 [Phase 4.1B-1 报告](phase-4.1b-1-merchant-pilot-hardening-report.md)。 |
| R01-P41-02 READY 恢复 | READY 必须可重复执行、可审计，不能把重试完全寄托于 Broker 重投。原设计要求提供受控的恢复入口，按原事件键使用同一个 READY → SENDING CAS，记录操作者、安全原因、事件 ID、尝试 ID、时间及前后状态。扫描或重试入口看见已占用/终态时不再授权发送。无需建设通用 Worker。 |
| R01-P41-03 UNKNOWN | 不允许凭超时把 UNKNOWN 重置 READY，不提供通用 UNKNOWN 重发入口。数据库 CAS 可约束本地状态完成，不能阻止旧执行者继续调用渠道。只有证明未进入渠道才可按原 attemptId 通过 CAS 退回 READY；明确的渠道失败按原失败语义处理；结果不明进入对账；已成功但本地写入失败只可用原 attemptId 重试持久化或对账，不再发渠道。 |
| R01-P41-04 审批 ID 兼容 | 分别验证原 Java 构造器可用、存储 JsonMapper、真实 RocketMQ SDK converter、旧消费者及新消费者的双向组合。禁止更新旧冻结样本；新字段另建样本。兼容模式保留经批准的旧事件行为，严格模式只接受合法审批 ID 并显式处理缺 ID 及非法消息，部署前验证重投/死信和人工处置策略。历史消息不自动推断 ID。 |
| R01-P41-05 台账保留 | 台账保留期最少覆盖经批准的最大重放窗口（Broker 保留、重试、死信、自助及人工 Outbox 重放合并取最大窗口），窗口延长时先核对旧台账覆盖范围。默认不增加台账自动删除定时任务；任何归档/删除需单独批准并验证重复风险。 |
| R01-P41-06 并发证据 | 实库、真实服务代理和独立观察连接。需要证明锁等待时，复用候选 07 的请求连接与阻塞连接精确定位方法，从实际 JDBC 连接取得 CONNECTION_ID，核对实际等待方向，拒绝以全局等待数作为证据。先处理完已提交再放行资料 UPDATE 的测试使用 latch，因此该场景无预期数据库锁等待。 |

## 12. 原决策清单与 Phase 4.1B 前置条件（历史）

1. 批准 `approvalEventId` 作为业务身份，并选择具备交叉版本验证的可选 DTO 字段方案；若改用 header 或生产者/Transport 契约，服务范围和版本切换需单独批准。
2. 批准 Notification 专用表、唯一键与短事务状态转移、READY/SENDING/UNKNOWN 运维权限、记录留存并明确按模板禁用时是否记录 SKIPPED。明确成功/失败前短暂可见待发送日志、缺身份的隔离/重放政策及审批责任人。
3. 明确目标模板和渠道真实配置，是否存在支持幂等请求键或结果查询的外部渠道。若不支持，批准不明状态的人工核查及“未证实未发前不重发”的取舍；按 SLA 确定补偿要求。
4. 审核 Merchant 资料更新状态回退证据并决定独立治理或可验证的运营防护。台账仅解决同一事件的重复执行，不吞掉生产端产生的不同审核 ID。
5. 批准 Merchant 局部日志策略、Topic 初始化最小修改及可访问的隔离转发/ACL 验证环境。确认新测试资产可用现有模块依赖和脚本扩展，无测试或生产依赖环。
6. 先固化原缺陷、四个下游断言及历史 wire 样本；确认除本专项拟授权文件外工作区无冲突。Phase 4.1B 已完成本地验收。开启生产 Relay、变更生产配置或开始 Phase 5 均需分别授权。

Phase 4.1A 设计轮唯一仓库变更为本设计文档。未修改生产代码、POM、DDL、配置、SDK、冻结样本或其他服务，未提交或推送。
