# 候选方案 01 · Phase 4.1B-3 实施报告

## 1. 归档与范围

实施基线为 `master` 的 `a9ebf2626e9ea263df6a474134110a6d83568899`，与当时的本地 `origin/master` 跟踪引用一致。索引、工作区及未跟踪文件为空。B-2 是从 `89976b565935478cdefb5b0d50f8a678dd94029f` 起的独立提交。提交含 27 个文件、+2128/-47，稳定 patch-id 为 `d63e7c9aeb408e639ecb4f4ba6a9f05de7bd980d`，与 B-2 原始增量一致。

B-2 原始证据仍在 `/tmp/ecommerce-outbox-b2.C1d7Nl/`。正式九步、62 项联合专项、旧 reader 兼容 2 项和历史行为对照均退出 0。原红灯退出 1，记录两次旧入口调用导致两条成功日志和两次受控渠道调用。Notification 初始化与增量脚本中的台账定义一致。原冻结数据、带审批 ID 的版本样本和 B-1 的资料更新修复均保留。 [B-2 报告](phase-4.1b-2-merchant-pilot-hardening-report.md)

B-3 仅改 Merchant 局部日志、两条 Merchant 发布路径的错误诊断和现有本地 Topic 预置入口。目标环境的开关、数据、Broker、ACL 和日志平台未操作。

## 2. 日志红灯与治理

| 路径 | 源码核查及修改前证据 | 处理 |
| --- | --- | --- |
| RocketMQ Spring 2.3.6 应用日志 | `RocketMQTemplate.syncSend(String, Message, long, int)` 第 698 行以 ERROR 记录 destination、完整 Spring Message 和原 Throwable。暂停 Broker 后，两个发送入口都记录了合成商家名称、商家 ID 和审批事件 ID | Merchant 的 `logback-spring.xml` 关闭这个具体 logger。该 logger 的启动、发送耗时和内部错误同样停止输出。Merchant 的两条发送入口继续提供自身诊断 |
| Client 5.3.2 异步 SDK 文件 | `DefaultMQProducerImpl.sendDefaultImpl` 的异常重试分支对 `Message.toString()` 和原 Throwable 记录 WARN。红灯捕获了单独文件中的超时、消息及异常链。该 Client 用独立 shaded Logback，Spring logger 配置不会覆盖它 | Merchant classpath 的 `rmq.logback.xml` 在 bundled Client 配置前加载。仅关闭具体 producer 实现 logger。其余 logger 保留 console、异步滚动文件、根级别和文件保留参数 |
| 旧 Publisher | 原 WARN 直接传异常，`last_error` 原样使用 `getMessage()`。嵌套、多行受控异常的合成正文出现在日志及错误字段 | 发送和解析失败分别记录固定分类 `ROCKETMQ_SEND_EXCEPTION` 和 `INVALID_PAYLOAD`。非 SEND_OK 保持原错误文字和状态名。追加操作、登记 Topic、Outbox 行 ID、失败前 retryCount、耗时和异常类型 |
| 原 Relay 日志与未知 Topic | 永久失败事件带原 Topic、aggregateType、aggregateId。未知 Topic 可含任意文本，并被公共 Relay 拼入 `last_error`；完成 CAS 和状态更新失败的日志同样带原 Topic | Merchant `TurboFilter` 在事件格式化前替换诊断，只允许已登记 Topic、行 ID、分类、租约时间和已知数据库操作。Merchant Relay 的 `OutboxServiceImpl` 本地装配仅把未知 Topic 的错误描述写成 `UNKNOWN_TOPIC: unregistered`，继续走原 mapper 和租约 CAS |
| 旧调度数据库失败 | 已确认的发送后写库异常在旧方法中向上抛出，Spring 调度错误处理器会附带异常链渲染 | 局部过滤此处理器的 `OutboxPersistenceException` 事件，仅写操作名与异常类型。测试验证旧入口抛出的仍是原异常。公共调度器原有分类和异常控制流保留 |

两个 logger 的级别覆盖比对单行格式做正则过滤更可靠，能同时挡住原始参数和任意深度的 cause。只设 Spring logger 级别会遗漏 shaded Client，只改旧 Publisher 会遗漏两条 SDK 链。过滤范围限 Merchant，原 SDK 源码及公共 Relay、Adapter 都无差异。普通非目标 ERROR 在两套日志上下文中均有独立探针。 [Merchant Logger 配置](../ecommerce-merchant/src/main/resources/logback-spring.xml) · [SDK Logger 配置](../ecommerce-merchant/src/main/resources/rmq.logback.xml) · [局部过滤器](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/outbox/MerchantOutboxLogFilter.java)

首次实测旧路径同步发送用时 3024 ms。新路径在暂停期间记录 `retryableFailed=1`，Broker 恢复后同一批次记录 `sent=2`。写库故障记录 `stateUpdateErrors=1`，保持原发送权状态。正常失败字段仍通过实际数据库读取，未知 Topic 修订只改变错误描述，Outbox 原 Topic 字段另存原值。

允许日志关联的 ID 仅为内部 Outbox 行 ID，供受限运维按行查任务和租约。商家 ID、审批 ID、名称、消息体、未经注册的 Topic、原始异常正文及 cause 均不进入本轮修订的日志和错误字段。进程日志与数据库错误字段保留不同安全粒度。旧路径同步 Object 发送、超时、非 SEND_OK 判定、状态更新失败传播、租约、退避及旧入口的异常处理原样保留。新路径保留程序异常停止批次和中断标记。

### 两条发布路径的实际验证

| 场景 | 验证方式 |
| --- | --- |
| 正常审批、关停、重试 | 隔离 MySQL、真实 Broker、实际 Producer 和 converter，检查 SEND_OK、SENT 和 5 秒首次退避。冻结旧、新事件合约用例继续校验真实接收 |
| 旧、新路径 Broker 超时与恢复 | 暂停真实容器，分别执行 Publisher 和 Relay，随后解除暂停并按夹具时钟到期重试。原红灯在敏感标记断言处失败，两个恢复发送均成功 |
| 非 SEND_OK、格式错误、嵌套多行转换或发送异常 | SDK 返回和异常边界注入。检查固定失败分类、FAILED 或耗尽行为及安全日志 |
| 未知 Topic 与聚合 ID | 在真实 MySQL 放入合成 Topic 和商家 ID；本地装配的持久化边界写安全分类，公共 Relay 完成原永久失败流程 |
| 确认后写库故障、程序异常、中断 | 受控注入，不作为 JDBC 网络故障证据。检查 SENDING、异常传播、调度器分类、批次错误计数和中断标志，发送后不会误走失败更新 |
| 旧 → 新 → 旧 | 原 Merchant 真实 Broker 切换与调度互斥专项继续执行；新日志专项也覆盖两条实际发送路径 |

日志专项使用 Spring Boot 日志初始化、stdout、stderr、启用的应用文件 Appender、Client 异步文件和实际 `last_error`。关闭测试 LoggerContext 冲刷异步输出。无真实通知渠道。未核验目标 Docker logging driver、Collector、转发过滤、文件 ACL、留存或 JVM/Spring 外部日志配置覆盖。本机 Docker 默认为 `json-file`，Compose 未指定 driver，Demo 将 Java 进程输出重定向到本地目录。若目标使用 `logging.config`、`rmq.logback.configurationFile` 或外部级别覆盖，必须重新验证。 [日志专项](../ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantOutboxLogSafetyIT.java)

Notification 一侧，B-2 新审批台账将渠道异常映射为固定错误分类和错误正文。原兼容入口、Auth 与 Notification 审批消费者含商家 ID 日志，Notification 四个渠道当前日志实现仍记录目标、标题、内容。真实 SDK 消费容器在部分转换失败路径打印原始字符串。Product、Seckill 关停消费者未改。这些路径需在监听容器验收及目标日志权限核查中单独检查，本轮的 Merchant 策略不覆盖其他服务。存量 `last_error` 与历史日志须按目标环境审批及留存策略处置。

## 3. 两条 Merchant Topic 的幂等预置

原显式清单只含 `merchant-approved`。本地独立初始化脚本、Linux/macOS 中间件启动、Windows 中间件启动和 Demo 启动均改为调用同一个 helper。两个 Topic 共用原本地 `DefaultCluster`、`rocketmq-namesrv:9876`、4 读 4 写及 `perm=6`。既有其他 Topic 清单和 update 命令保留，Compose 与 Broker 配置未改。隔离环境使用 `MerchantPilot`、容器内 `namesrv:9876`、1 读 1 写，显式关闭自动创建 Topic。 [独立入口](../docker/rocketmq/init-topics.sh) · [Bash](../scripts/start-middleware.sh) · [PowerShell](../scripts/start-middleware.ps1) · [Demo](../scripts/start-demo.sh) · [预置实现](../docker/rocketmq/provision-merchant-topics.py)

真实 5.5.1 的 `mqadmin clusterList` 提供 Broker 名称、ID、地址与目标集群。脚本解析 `topicRoute` 实际的 Fastjson 输出，验证目标路由覆盖和读写队列、权限、Broker 地址。该 SDK 查询无路由和 NameServer 连不通都可能返回 0。只接受请求 Topic 专属的 `CODE: 17` 缺失响应。创建前二次查路由，并通过各 Broker master 的 `exportMetadata -t` 验证本地没有该 Topic，避免因迟滞路由覆盖已经存在的配置。导出仅存隔离临时文件并清理。创建必须获全部目标 master 成功响应，随后限定时间重查路由验证。

对已存在且一致的配置只执行查询。队列漂移、部分 Broker 路由、权限拒绝、NameServer 不可达及 mqadmin 异常均以非零退出。现有创建命令没有原子 compare-and-create，运维层应串行执行预置，避免与外部 Topic 管理操作并发。脚本不自动删除、覆盖或缩减已有 Topic。

主题专项分别记录初始缺失、两次初始化后路由、队列漂移保护、真实路由拒绝、受控延迟／ACL 返回／部分路由／滞后路由，以及真实 Producer、测试 Consumer 对两条消息的发送接收。ACL 仅验证拒绝响应不会触发更新，真实权限控制器和目标 Producer/Consumer 授权待验收。该专项的 Broker 队列权限校验使用 `perm=6`，属于路由配置证据。当前主机缺少 `pwsh`，已静态核对参数、失败退出和共享 helper 调用，目标 Windows 执行待验证。 [Topic 专项](../scripts/test-merchant-topic-provisioning.sh)

## 4. 回归命令及证据

环境为 Java 21.0.13.1、Maven 4.0.0-rc-7、隔离 MySQL 26.10.0.1 与仓库固定 RocketMQ Broker 5.5.1 镜像。测试用临时网络、回环地址、guard 和随机消费组，退出时回收。Rootless Docker 自动端口分配曾与宿主端口冲突，隔离脚本改用系统挑选的空闲回环端口，继续绑定 loopback。

正式九步在修改前后分别运行。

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
scripts/test-merchant-approval-compat.sh
MERCHANT_LOG_EVIDENCE_DIR="$(mktemp -d)" scripts/test-merchant-outbox-pilot.sh -- mvn -B -ntp \
  -pl ecommerce-merchant -am -Dtest=MerchantOutboxLogSafetyIT \
  -Dsurefire.failIfNoSpecifiedTests=false test
bash scripts/test-merchant-topic-provisioning.sh
```

B-2 专项的原联合命令。

```bash
scripts/test-merchant-outbox-pilot.sh -- mvn -B -ntp \
  -pl ecommerce-merchant,ecommerce-notification -am \
  -Dtest=MerchantProfileUpdateIT,MerchantOutboxBaselineIT,MerchantOutboxRelayIT,MerchantOutboxSchedulingTest,MerchantOutboxPublisherTest,MerchantApprovalNotificationIT,MerchantApprovalBrokerIT \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

联合基线的 Notification Broker 用例偶发读到 Merchant 用例已发布的历史消息。该轮 `seekToEnd` 后仍拉取到旧记录，实际返回 10 条，原断言期望 2 条。测试及断言保持。可用两个独立 sandbox 运行同一批测试，让 Notification 的 Broker 仅含本组消息。

```bash
scripts/test-merchant-outbox-pilot.sh -- mvn -B -ntp -pl ecommerce-merchant -am \
  -Dtest=MerchantProfileUpdateIT,MerchantOutboxBaselineIT,MerchantOutboxRelayIT,MerchantOutboxSchedulingTest,MerchantOutboxPublisherTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
scripts/test-merchant-outbox-pilot.sh -- mvn -B -ntp -pl ecommerce-notification -am \
  -Dtest=MerchantApprovalNotificationIT,MerchantApprovalBrokerIT \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

| 正式九步 | 修改前 | 修改后 |
| --- | ---: | ---: |
| common reactor | 140 | 140 |
| Adapter reactor / 模块 | 186 / 46 | 186 / 46 |
| Merchant reactor / 模块 | 245 / 59 | 245 / 59 |
| Notification reactor | 140 | 140 |
| Auth reactor | 232 | 232 |
| 订单 reactor / 模块 | 641 / 338 | 641 / 338 |
| 网关 reactor / 模块 | 176 / 36 | 176 / 36 |
| 全仓 clean test | 1402 | 1402 |
| 分步 package | 退出 0 | 退出 0 |

两次正式九步均为 0 失败、0 错误、0 跳过。旧版兼容专项修改前后各 2 项通过。订单定向和全仓独立复现各 19 条精确锁等待和 1 条无关等待负向。39 条 HTTP 路由、36 份冻结 HTTP 样本、9 个 MQ 契约、SENT 拒绝凭证、三个调度任务、七个能力、无环包图和已退役 OrderService 结构由原测试验证，保护路径无差异。其他六个 Publisher 逐字节一致，Merchant 只改本阶段日志和错误描述。B-2 的审批 DTO、台账、三短事务、READY CAS、attemptId、UNKNOWN、不自动重发、默认兼容模式、版本样本及 B-1 修复无差异。

原联合命令修改后退出 0，Merchant 46 项、Notification 16 项，均为 0 失败、0 错误、0 跳过。原 8 项真实 Broker IT、B-1 的 8 项资料更新 IT 和 B-2 的审批身份 IT 保留。新日志专项独立运行 1 项，依赖真实 Broker 和 MySQL，退出 0。原基线同一命令曾在跨用例消息隔离处出现 1 项失败，Notification 单独使用全新 Broker 复跑后 16 项通过。

Topic 专项在干净的 RocketMQ 5.5.1 sandbox 复跑并退出 0。第一次从两条 `CODE:17` 缺失响应创建，第二次在禁止任何 updateTopic 的测试包装下读得同一路由。

| Topic | 首次路由 | 第二次路由 | 实际消息 |
| --- | --- | --- | --- |
| `merchant-approved` | `merchant-pilot/0@127.0.0.1:37629`，1R/1W，权限 6 | 同一组配置，无写入 | 真实发送 SEND_OK，测试 Consumer 收到原审批 ID wire |
| `merchant-closed` | `merchant-pilot/0@127.0.0.1:37629`，1R/1W，权限 6 | 同一组配置，无写入 | 真实发送 SEND_OK，测试 Consumer 收到原关停 wire |

受控注入一次创建后路由迟滞，最终成功。7 项负向分支均拒绝且返回非零。实际检测包括队列漂移、NameServer 不可达及 mqadmin 执行失败。ACL 拒绝、部分路由、滞后导致已存在 Topic 的假缺失、无效 null 响应由受控返回验证。假缺失用真实 master 元数据证实 Topic 已存在，因此未覆盖。真实发送和接收复用原 `MerchantOutboxBaselineIT` 一项已有测试单独执行，不重复计为新增测试。Notification 分开复跑的 16 项同样退出 0。

原始证据位于 `/tmp/ecommerce-outbox-b3.5jPs4u/`。正式九步保留 `baseline-*.log`、`final-*.log` 及各退出状态。保留撤销日志策略前的预期失败 `log-red.log`（退出 1），最终日志 `log-final.log`、`log-final.xml` 与 `log-evidence/` 四个输出文件。Topic 的完整复跑为 `topics-rerun.log`、`topics-rerun-exit-status`、`topic-delivery.xml` 和 `topic-deliveries.log`。首次 Topic 专项运行期间脚本仍在编辑，Bash 读取中途退出 2，已保留 `topics-interrupted-by-script-edit.log`，最终证据来自冻结脚本的全量复跑。联合及独立专项日志、精确锁对与 SQL、JUnit XML、Publisher blob 校验和四入口其他 Topic 清单对照均在同目录。测试结束后核对无遗留 Merchant pilot 容器或网络。

## 5. 变更与回滚

| 路径 | 变更 |
| --- | --- |
| `README.md`、`README.en.md` | 同步本地初始化对 Python 3 的依赖 |
| `docker/rocketmq/init-topics.sh`、`scripts/start-middleware.sh`、`scripts/start-middleware.ps1`、`scripts/start-demo.sh` | 四个入口调用统一的两条 Topic 校验 |
| `docker/rocketmq/provision-merchant-topics.py` | 新增仅处理 Merchant Topic 的预置实现 |
| `ecommerce-merchant/src/main/java/com/ecommerce/merchant/outbox/MerchantOutboxPublisher.java` | 安全错误分类、日志和 `last_error` |
| 同包 `MerchantOutboxLogFilter.java`、`MerchantOutboxTopicsConfiguration.java` | 局部原始参数过滤、安全永久失败描述装配 |
| `ecommerce-merchant/src/main/resources/logback-spring.xml`、`rmq.logback.xml` | 两套独立日志上下文的 Merchant 配置 |
| `ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantOutboxLogSafetyIT.java`、`MerchantOutboxRelayIT.java`、`MerchantPilot.java` | 真实超时和日志专项，复用原暂停 Broker 方法和真实 Mapper |
| `scripts/test-merchant-outbox-pilot.sh`、`scripts/test-merchant-topic-provisioning.sh` | 复用预置及随机回环端口，提供真实 Broker Topic 专项 |
| `docs/design-01-phase-4.1-merchant-pilot-hardening.md`、本报告 | 当前进展及证据 |

完整工作区统计（含未跟踪文件）见 `phase41b3-workspace.diff` 与 `phase41b3-workspace-stat.log`。`19 files changed, 914 insertions(+), 42 deletions(-)`。

回滚应用和本地脚本只需使用 B-3 前归档版本。已创建的 Topic、消息和租约应保留。旧日志配置恢复前须确认不会重开原泄漏路径。无数据、DDL 或消息迁移，旧 Publisher 仍是仓库默认值。

## 6. 待验收与发布门槛

本地日志分类和 Topic 预置证据仅覆盖隔离环境。生产试点仍需核验目标 ACL、队列和路由、目标日志采集及历史可访问性、DDL 实际结构、JVM/MySQL/JDBC 时间映射及 `D + 2S + 1s < 120s`。B-4 还需真实 SDK 监听容器、确认、重投、offset、DLQ、四服务下游、历史缺 ID 消息核对、READY 审计执行方式、UNKNOWN 对账以及目标单活切换。通知表保留期和快照访问权限需单独确认。未开启严格模式或 Relay，未修改生产部署。

建议独立提交信息 `fix(outbox): harden merchant pilot logging and topic provisioning`。
