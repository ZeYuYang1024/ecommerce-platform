# 候选方案 01 · Phase 4.1B-4 本地集成验收

## 归档与范围

启动时 `master` 和本地 `origin/master` 均为 `7df0150390153afd60d0d4669bd42062412ae59c`，索引及工作区干净。父提交 `a9ebf2626e9ea263df6a474134110a6d83568899` 独立归档 B-2。B-3 的 19 文件、+914/-42 与报告一致，`git diff a9ebf262 7df0150 --check` 通过。

B-3 原始目录 `/tmp/ecommerce-outbox-b3.5jPs4u/` 确认正式九步退出 0、日志红灯退出 1、最终日志专项 1 项通过、Topic 冻结脚本退出 0、联合 62 项通过、旧版兼容 2 项通过。B-2 稳定审批事件 ID、账本与状态机保持。本次范围仅测试源码、隔离脚本和文档。原 SDK、生产源码、配置、依赖和业务 DDL 没有修改。 [B-3 归档报告](phase-4.1b-3-merchant-pilot-hardening-report.md)

## 起始进度、隔离和真实装配

B-3 的原联合日志中出现 `Expected size: 2 but was: 10`，失败批次含同一 Topic 较早的物理消息。RocketMQ Client 5.3.2 的 `DefaultLitePullConsumerImpl.assign` 可先启动拉取任务，`seekToEnd` 再清缓存、换任务和下发 seek offset。旧任务在拉取响应后检查取消，最终入队还经过另一段锁区间；这是可能读到原进度的并发窗口。现有历史日志没有提供失败当时的线程交错，不能断定具体时序。

旧 Notification 专项改用原生产监听容器，先通过 5.5.1 的 `updateSubGroup` 建立随机组，在容器启动前把真实 Broker 队列的结束位置写作初始 offset，再从 Broker 读回。本次原联合命令实际从 12 启动，仅确认 offset 12、13 的两个新消息，最终提交 14。发送两条新消息后，按实际 msgId 和回调结果完整断言，旧记录与额外重复都没有被过滤。Merchant 的独立 wire 观察器只负责核对发送体，使用实际 Broker 的队列边界预置本地内存进度，开始 assign 后没有 seek。固定 Topic 保持生产名，首次跨服务测试用全新 Broker 单队列和源端清单，多模块各用真实独立组。Product、Seckill 保留生产硬编码组名，隔离随机 Broker 提供边界；Auth 和 Notification 使用各自原注解占位解析出的隔离组。测试重启保留同一数据库、Broker 和同一 Notification Group。

四个模块分别用真实 `RocketMQAutoConfiguration`、`RocketMQMessageListenerBeanPostProcessor`、SDK Registrar 和 `DefaultRocketMQListenerContainer` 自动注册生产消费者。按实际订阅、队列分配及容器 running 状态等待。使用 SDK 原生 `ConsumeMessageHook` 捕获结果、物理 ID、队列 offset 和重投次数。提交进度通过 Broker OffsetStore 的 `READ_FROM_STORE` 读取。Auth、Product 运行原服务事务代理，Notification 运行原 NEVER 入口和短事务代理，Seckill 原入口直接调用实际 Mapper。脚本从真实仓库初始化与迁移准备独立 MySQL，guard 后按 schema 授权，默认脚本不扩张原授权。监听器测试不启动 Nacos、HTTP 服务、其他应用消费者或跨服务生产依赖。

首次单项尝试先遇到 group 尚未建立的 `CODE:26`。改用 SDK 的旧管理请求时 Broker 5.5.1 返回 `request type 200 not supported`，随后采用该镜像的 mqadmin。之后新建组的 Broker offset 可返回 `0`，夹具核对从空队列基线开始，并以实际首批 offset 和全部物理 ID 验证。试跑日志保留。

## 实际发布路径和业务验证

| 生产者／下游 | 实际断言 |
| --- | --- |
| Merchant 旧 Publisher | 实际审核、关停事务生成 audit 行和 Outbox，旧调度通过真实 Producer 发出，保存每个物理 ID、审批 ID、存储和 wire 契约 |
| Merchant Relay | 另一商家的实际审批和关停经 Relay。受控注入发送后 `markSent` 故障，原行保持 SENDING，活动租约不可领取或人工重试。隔离时钟验证 119 秒和 120 秒边界，重复实际发送保留审批 ID，旧 CAS 无法覆盖，最终为 SENT |
| 反向切换 | 停止新上下文，启动保留审批 ID 的旧入口，发布独立第二条 Outbox（相同审批 ID）及两条关停重复。已 SENT 行拒绝人工重试。上下文各有一个真实注册调度，测试显式触发其 Runnable；活动租约未经 SQL 重置。消费者为独立 Maven/Surefire 进程，同 JVM 的发布上下文切换并非目标多进程或生产 Pod 演练 |
| Auth | 四条初始物理消息均被真实回调，绑定写入后的受控故障触发回滚和 Broker 重投。原账号属性和已撤销角色绑定保持，新账号及活跃角色绑定各一条，Broker offset 到 4 |
| Product | 两个商家各成功下架一个商品，未命中商家保持，实际 SQL 出站写入故障同时回滚商品状态和搜索 Outbox。重复实际消费不多写事件，两个目标各一条原 `UPSERT` payload，Broker offset 到 4 |
| Seckill | 两个目标会话均为 2，无关商家仍为 1，原库存回补记录数量保持。四条实际回调和 Broker offset 到 4 |

### Notification 的实际 ACK、进度和数据库矩阵

| 场景 | 证据 |
| --- | --- |
| D1 正常审批 | Broker 首批 4 条真实发送覆盖两个审批 ID；4 次 CONSUME_SUCCESS、主 Topic offset 0–3，Broker 提交 4。独立 JDBC 查得两条 SENT 台账、两条成功通知日志、两次受控渠道调用 |
| D2 领取前回滚 | 实际台账 INSERT 后、提交前注入可回滚异常。首次回调 RECONSUME_LATER，`reconsumeTimes=0`，独立连接看不到台账且渠道次数不增。实际 Broker `%RETRY%` 队列出现副本，相同物理业务消息重投 `reconsumeTimes=1`、CONSUME_SUCCESS，最终一条 SENT 和一次渠道调用，主 offset 5 |
| D3 两个物理 ID | 原 `MerchantApprovalBrokerIT` 发送两次并按物理 ID 验证两次 ACK、一个事件账本和一次渠道调用 |
| D4 同一 Outbox 重发 | Relay 持久化失败和租约到期后两次实际 SEND_OK。Consumer 对照源清单验证两个物理 ID 绑定同一审批 ID，只获得一次发送权 |
| D5 两条 Outbox 同审批 | Merchant 源端证明行 ID 不同，Consumer 获得两个物理 ID 和同一审批 ID，只写一个通知日志 |
| D6 同组重启 | 重建 Spring 容器保留 Broker、数据库和 group，重启前 offset 8。收到旧审批、UNKNOWN 重投和新审批正向对照三次成功回调，offset 11，渠道只调用新审批 |
| D7 历史缺 ID | 使用真实旧版冻结 wire 两次，均 CONSUME_SUCCESS；offset 7，旧通知日志增加两条，台账数量不变。兼容行为未承诺历史去重 |
| D8 严格模式 | 缺 ID、非法 ID、冲突三条分别观察 reconsumeTimes 0、1、2 及 RECONSUME_LATER。无渠道调用、原身份未覆写，进入实际 %DLQ% |
| D9 Poison | 非法 JSON 第一次与两次 Broker 重投均失败。通过 Broker 元数据验证同组 %DLQ% 最大 offset 为 4，对应 3 条严格拒绝与 1 条非法 JSON。后续合法对照确认，主 Topic 提交 16。测试沙箱重试延迟 1 秒、最大重投两次 |
| D10 UNKNOWN | 受控替身先登记调用再抛含独立合成标记的超时，台账 UNKNOWN，日志错误固定 `CHANNEL_OUTCOME_UNKNOWN`。同事件重投及同组重启后未再次调用，原 attemptId 保留 |

## READY、UNKNOWN、历史、日志与 Topic 门槛

READY 已有原 Java recovery 入口，本轮复跑真实短事务、恢复人与原因、attemptId、独立连接竞争和仅一次副作用的原实库测试。没有找到能向入口提供受信任执行者的既有生产机制。一次性受控执行设计单列待批，禁止通过 SQL 变造 READY 处理权。UNKNOWN 按同 attemptId 查审计字段、日志与外部证据，无渠道权威证据继续保留状态。四个渠道原本是日志模拟。历史无审批 ID 的兼容和严格配置仅在隔离测试切换。生产策略、数据保留和操作权限仍待批准。 [只读 SQL、对账和切换规程](merchant-pilot-b4-runbook.md)

Merchant 的原日志回归涵盖应用及 shaded Client 两套上下文。局部过滤器只检查已有源 logger 的结构化参数，替换事件 logger 与其源 logger 名称不同，避免再次进入同一重写分支。数据库完成异常原传播行为保留，未知 Topic 文本变化继续使用原 CAS、永久失败和退避实现。下游监听器日志边界和实测见下文。目标外部日志配置覆盖、Appender、转发、留存和访问控制仍待核验。 [B-3 策略](phase-4.1b-3-merchant-pilot-hardening-report.md)

| 路径 | 源码及隔离证据 | 发布状态 |
| --- | --- | --- |
| Merchant SDK 两套 logger 与存储错误 | 原日志专项复用真实 Broker 超时及 markSent 故障。新端到端套件还以真实 Mapper 与公共自动配置核对旧路径的 `outboxService` 和新路径唯一的 `merchantRelayOutboxService`，断言分别注入实际 Publisher 与 Relay。安全诊断 Appender 注入普通运行异常后仍完成原 CAS 和异常断言，两套输出未出现敏感标记。原 Merchant 审核服务 Spring 事务代理保持 | 待核对外部 `logging.config`、`rmq.logback.configurationFile`、Appender、Collector 和文件访问策略 |
| Notification SDK 转换失败 | Spring SDK 2.3.6 的 `DefaultRocketMQListenerContainer` 第 601 行按 INFO 记录参数 `str`。真实 poison 和非法审批 ID 日志包含独立合成标记。第 478／502 行 WARN 还传原异常，实际 cause 可再次包含转换正文 | 发布阻塞。建议单独审核下游局部过滤，以 logger 和事件参数精确去掉正文／原始 cause，保留结果、Topic、失败类别和重投次数 |
| Notification 渠道、历史与存储 | `AppPushChannel` 真实日志实现经替身委托时输出合成通知正文及商家 ID，模拟超时原始异常标记没有进入日志。兼容旧消息保留原处理，日志和账本中 UNKNOWN 使用安全固定错误 | 发布阻塞。渠道模板和收件人日志需局部字段白名单，其他三个渠道的格式同类风险以源码为证据；真实外部送达不在本轮验证范围 |
| Auth、Product 与 Seckill | Auth 实际消费者 INFO 记录商家 ID。Product、Seckill 的生产关停消费者源码没有同类业务正文日志；真实回调证据不含生产数据，受控 Product 异常仍保留 SDK 原 cause 诊断 | 目标数据分类与下游访问控制待签署 |
| Topic 与启动入口 | 保持 B-3 的同一脚本。隔离 PATH 去除 Python 3 后实际运行独立入口，在任何 Docker 操作前退出 127 并报 `python3: command not found`。Bash 启动入口错误传播静态核对 | Topic 管理必须串行，`updateTopic` 无原子 compare-and-create。当前无 pwsh，PowerShell 未运行。受控 ACL 拒绝响应与 Topic 权限位均不代表真实 ACL 控制器授权 |

## 命令、证据与正式验收

若缺少仓库固定镜像，先执行 `docker compose build rocketmq-broker`。从仓库根目录执行真实监听器端到端测试。每轮在一个独立 sandbox 运行五个目标 IT。脚本对每个精确测试类校验本次生成的 XML、测试数量及失败、错误和跳过。只给 Maven 上游依赖模块允许无匹配，目标未发现会使脚本失败。

```bash
scripts/test-merchant-pilot-listeners.sh
scripts/test-merchant-approval-compat.sh
scripts/test-merchant-outbox-pilot.sh -- mvn -B -ntp \
  -pl ecommerce-merchant,ecommerce-notification -am \
  -Dtest=MerchantProfileUpdateIT,MerchantOutboxBaselineIT,MerchantOutboxRelayIT,MerchantOutboxSchedulingTest,MerchantOutboxPublisherTest,MerchantApprovalNotificationIT,MerchantApprovalBrokerIT \
  -Dsurefire.failIfNoSpecifiedTests=false test
MERCHANT_LOG_EVIDENCE_DIR="$(mktemp -d)" scripts/test-merchant-outbox-pilot.sh -- mvn -B -ntp \
  -pl ecommerce-merchant -am -Dtest=MerchantOutboxLogSafetyIT -Dsurefire.failIfNoSpecifiedTests=false test
bash scripts/test-merchant-topic-provisioning.sh
```

候选 07 正式九步执行命令。

```bash
scripts/test-order-phase1-mysql.sh -- bash -e -c '
  mvn -B -ntp -pl ecommerce-common -am test
  mvn -B -ntp -pl ecommerce-outbox-rocketmq -am test
  mvn -B -ntp -pl ecommerce-merchant -am test
  mvn -B -ntp -pl ecommerce-notification -am test
  mvn -B -ntp -pl ecommerce-auth -am test
  mvn -B -ntp -pl ecommerce-order -am test
  mvn -B -ntp -pl ecommerce-gateway -am test
  mvn -B -ntp -fae clean test
  mvn -B -ntp -Dmaven.test.skip=true package
'
scripts/test-order-phase1-mysql.sh -- bash -e -c '
  mvn -B -ntp -pl ecommerce-product -am test
  mvn -B -ntp -pl ecommerce-seckill -am test
'
```

| 正式九步口径 | 修改前 | 修改后 |
| --- | ---: | ---: |
| common reactor | 140 | 140 |
| Adapter reactor（模块 46） | 186 | 186 |
| Merchant reactor（模块 59） | 245 | 245 |
| Notification reactor | 140 | 140 |
| Auth reactor | 232 | 232 |
| Order reactor（模块 338） | 641 | 641 |
| Gateway reactor（模块 36） | 176 | 176 |
| 全仓 clean test | 1402 | 1402 |
| 分步 package | 退出 0 | 退出 0 |

前后两次正式九步均退出 0，零失败、零错误、零跳过。订单定向和全仓分别验证原 19 条精确连接对等待和 1 条无关等待负向。39 条 HTTP 路由、36 份冻结 HTTP 黄金样本、9 个 MQ 契约、SENT 拒绝凭证、三个调度、七能力、无环包图和已退役 OrderService 由原测试保护。保护路径和冻结资源无差异。

| 新增端到端轮次 | 原始日志文件 | 目标结果 |
| --- | --- | --- |
| 第一轮 | `listeners-third.log` | 5 项，0 失败／错误／跳过，退出 0 |
| 第二轮 | `listener-round-2.log` | 5 项，0 失败／错误／跳过，退出 0 |
| 第三轮 | `listener-round-3.log` | 5 项，0 失败／错误／跳过，退出 0 |

5 项为 Merchant 源端 1 项、Auth 1 项、Product 1 项、Seckill 1 项和 Notification 1 项。重复轮次仅作稳定性证据，计为 5 项新增独立 IT，未加入全仓默认测试数。

原专项 Merchant 46 项、Notification 16 项在同一隔离 Broker 上共 62 项通过。旧版 reader 兼容 2 项单独通过。B-3 日志专项 1 项通过，Topic 脚本退出 0，其内嵌的真实收发复用了原 1 项 Merchant 用例。Topic 首次创建两条路由，第二次的只读断言通过。队列漂移、假缺失、部分路由、NameServer 不可达、mqadmin 执行失败、受控 ACL 拒绝和无效路由响应都按预期拒绝，两个 Topic 都实际 SEND_OK 并由测试端接收。目标环境没有执行此命令。

同一隔离 Broker 继续复跑原 Notification 物理重复用例三次，使用三个新组且保留全部历史消息，三轮退出码均为 0。起始和最终提交 offset 分别为 `0 → 2`、`2 → 4`、`4 → 6`，每轮仅收到两条本轮发送的物理消息。此补充不新增测试计数。

Product 和 Seckill 在隔离 MySQL 下的定向 reactor 分别为 251 项和 156 项，模块分别为 111 项和 16 项，均无失败、错误和跳过。此前未启动实库夹具的单独定向尝试，两模块自身通过，但每个 reactor 中 common 有 11 项跳过，保留日志且不计为正式有效结果。

环境为 Java 21.0.13.1、Maven 4.0.0-rc-7、Docker 29.1.3、MySQL 26.10.0.1、RocketMQ Broker 5.5.1。使用 Spring SDK 2.3.6 和 Client 5.3.2。原始证据目录为 `/tmp/ecommerce-outbox-b4.LI5U7C/`，包括 `baseline-*.log`、`final-*.log`、退出状态、监听轮次的完整日志及各 5 份 XML、实际回调和 SQL 摘录、旧 62 项 XML、兼容、日志和 Topic 数据。原诊断失败保留在 `first-listener.log`、`listeners-first.log`、`listeners-second.log` 及相应退出状态。补充起始进度三轮见 `offset-round-*.log`、XML 和状态，定向命令结果见 `product-isolated.log`、`seckill-isolated.log`。候选 07 的精确连接对见 `final-order-lock-pairs.log`，新增监听 SQL 见 `notification-listener-evidence.log`。隔离资源已回收。

复跑起始 offset 的流程是在 `scripts/test-merchant-outbox-pilot.sh -- bash -e -c '<循环>'` 内循环执行 `mvn -B -ntp -pl ecommerce-notification -am -Dtest=MerchantApprovalBrokerIT -Dsurefire.failIfNoSpecifiedTests=false test` 三次，对每轮校验本次 XML 恰有 1 个目标且无失败、错误和跳过。三个进程共享同一隔离 Broker，测试各自建立新 Group 并从当前队列末尾开始。

## 18 项发布门槛

| 项 | 本地证据 | 目标或业务签署 |
| --- | --- | --- |
| 1 通知副作用 | 隔离审批台账、重复发送和恢复验证 | 缺 ID 策略、目标 DDL、留存、访问权限、READY 可信执行和 UNKNOWN 对账仍阻塞 |
| 2 SDK 日志安全 | Merchant 两套日志专项 | 下游泄漏评审、目标转发与留存待核验 |
| 3 Topic 和 ACL | 两条 Topic 路由、漂移防护、读写权限位 | 目标控制器、Producer／Consumer ACL 与部署路由未验证 |
| 4 消费者装配 | 四个实际 SDK 容器、有效组与唯一订阅 | 目标每个应用的组、镜像版本和装配待核验 |
| 5 ACK、重投和 DLQ | 本地实测矩阵 | 目标重试、滞留、保留期和对账审批待核验 |
| 6 NTP | 隔离测试时钟 | 目标 NTP 源、偏差和告警待实测 |
| 7 JVM、MySQL、JDBC | Guard 环境 JDBC UTC 映射 | 目标节点和秒边界读写待实测 |
| 8 单条最大耗时 D | 实际本地 Broker 与受控故障 | 目标同构最坏上界待量化 |
| 9 租约安全式 | 原秒级 CAS 和 120 秒租约 | 满足 `D + 2S + 1s < 120s` 及余量待证 |
| 10 调度参数 | 批次 20、5000 ms、120 s | 目标有效配置待核验 |
| 11 单活策略 | 本地旧、新调度互斥 | 目标 Recreate 或 scale-to-0 演练待实施 |
| 12 旧实例全停 | 顺序关闭本地上下文 | 所有目标 Pod、发布途径和在途消息待核验 |
| 13 自然到期 | 120 秒边界、活动租约拒绝人工重试 | 目标实际租约有界自然到期待记录 |
| 14 新 Relay 单副本 | 本地单调度和两条 Topic | 目标单副本和保留旧状态待签署 |
| 15 监控告警 | 已给出只读快照及对账规程 | 告警接入、权限和 SLA 阈值待批准 |
| 16 反向切换 | 本地新停旧启、SENT 不复活 | 目标拓扑和反向故障演练待批准 |
| 17 观察及样本 | 建议至少 72 小时覆盖高峰 | 真实样本量、SLA 和量化验收待批准 |
| 18 Phase 5 | 本次未授权 | 目标放行、试点达标后再独立授权 |

## 文件、回滚及验收结论

| 文件 | 范围 |
| --- | --- |
| `ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantListenerSourceIT.java` | 新增实际审核、关停、旧新发布、租约和源事件证据 |
| 同目录 `MerchantPilot.java`、`MerchantOutboxRelayIT.java`、`MerchantOutboxLogSafetyIT.java` | 测试观察器固定起点，复用生命周期，验证旧／新装配和诊断 Appender 故障 |
| `ecommerce-auth/src/test/java/com/ecommerce/auth/consumer/MerchantApprovedListenerIT.java` | 新增实际审批消费与回滚 |
| `ecommerce-product/src/test/java/com/ecommerce/product/consumer/MerchantClosedListenerIT.java` | 新增实际关停消费与搜索 Outbox |
| `ecommerce-seckill/src/test/java/com/ecommerce/seckill/consumer/MerchantClosedListenerIT.java` | 新增实际关停消费与租户隔离 |
| `ecommerce-notification/src/test/java/com/ecommerce/notification/service/impl/MerchantApprovalListenerIT.java`、同目录 `ApprovalListenerProbe.java` | 新增监听器、真实 Broker 回调矩阵和观察夹具 |
| 同目录 `MerchantApprovalBrokerIT.java`、`NotificationPilot.java` | 原重复消息专项隔离初始 offset，并复用实际 Listener |
| `scripts/test-merchant-outbox-pilot.sh`、`scripts/test-merchant-pilot-listeners.sh` | 隔离迁移、权限、短重试和精确 IT 发现核对 |
| `docs/merchant-pilot-b4-runbook.md`、`docs/design-01-phase-4.1-merchant-pilot-hardening.md`、本报告 | 运营审批方案、设计当前状态和本地证据 |

完整 Git 差异及统计见证据目录的 `phase41b4-workspace.diff` 和 `phase41b4-workspace-stat.log`。`16 files changed, 1671 insertions(+), 84 deletions(-)`。

测试资产和只读规程可整体退回 B-3 归档。此项回滚不改变生产 DDL、审批 DTO、消费组或消息。生产故障反向切换另按规程操作，保留 B-2 的审批 ID 和 Notification 台账，不回退到缺失事件身份的版本。

B-4 代码与本地集成验收通过，等待人工 Review。发布端本地切换为同 JVM 内顺序关闭和启动独立 Spring 上下文，其他四个监听服务运行于独立测试 JVM。目标进程和生产编排单活尚未演练，真实外部通知渠道未运行。已观察到下游 SDK 转换日志和渠道正文日志，生产试点继续暂缓。目标 ACL、日志治理和权限、可信 READY 命令、UNKNOWN 对账职责、历史缺 ID 处理、时钟及租约预算均需独立签署。

建议独立提交信息 `test(outbox): verify merchant pilot end-to-end reliability`。
