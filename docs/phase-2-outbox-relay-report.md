# 候选方案 01 · Phase 2 通用 Outbox Relay 实施报告

本轮在 `ecommerce-common` 完成默认关闭的公共 Relay。采用显式 topic 注册、现有租约 CAS、四类异常边界及互斥结果计数。正式验收 common 131 项、全仓 1327 项，均 0 失败、0 错误、0 跳过。分步打包成功。代码和测试已具备 Phase 3 适配器的前置条件，实施仍待人工 Review 和单独授权。 提交前复验见第 11 节。

## 1. Git 基线和候选 07 归档

从 `master` 的 `ea7805fde32a10704ea90f37b7f8aa4bc1c2fbe2` 开始，本地 `origin/master` 同值。启动时已跟踪工作区、暂存区和未跟踪文件均为空。候选 01 Phase 1 实际提交为 `c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f`，是 HEAD 的祖先。候选 07 Phase 4 在 `fa4f41f`，Phase 4.1 和原样独立审查报告在 `ea7805f` 的同一提交归档。候选 07 历史报告仍保留形成时的状态，Git 以实际提交为准。 [Phase 1 报告](phase-1-outbox-relay-report.md) · [候选 07 收敛报告](phase-4.1-order-deep-modules-closure-report.md)

先执行完四步隔离基线，再写工作区。订单 reactor 559、订单模块 338、网关 reactor 94、网关模块 36、全仓 1254。原订单 19 条定向业务锁等待及一条无关等待负向用例均执行，分步打包成功。与候选 07 归档基线一致，各步零失败、错误和跳过。

## 2. Phase 1 契约复核

从 `c4cdfbb` 到本轮基线，common Outbox 实现及七个 Publisher 的文件逐一比较无差异。现行代码与真实 MySQL 用例支持以下前置契约。 [OutboxLease](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxLease.java) · [OutboxService](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxService.java) · [OutboxServiceImpl](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxServiceImpl.java) · [MySQL 测试](../ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxServiceMySqlIntegrationTest.java)

| 项目 | 现行证据 |
| --- | --- |
| 租约值及领取 | 不可变 record，字段为 `Long messageId`、整秒 `LocalDateTime leaseUntil`、非负 `int retryCount`。领取返回 `Optional<OutboxLease>`，只在更新一行时返回实际写入凭证，输入消息保持快照。 |
| 领取条件 | ID、原状态、原重试次数、原 `next_retry_at`、候选状态 0/1/3、到期和未耗尽，写 SENDING 及 now＋120 秒。 |
| 完成条件 | 三个布尔方法共享 `currentLease`，比较 ID、SENDING、租约截止及领取计数。重领后旧凭证更新零行。逾期但尚无人重领可完成。 |
| 退避和永久失败 | 可重试使用领取计数加一和 Java 指数退避。0/1/8/19 的旧计数得到 5/10/300/300 秒。永久失败使用行内 `max_retry_count`。 |
| 人工重试 | 明确写 `retry_count=0, last_error=NULL, next_retry_at=now, status=PENDING`。单条允许 PENDING/FAILED，批量允许缺省 PENDING/FAILED 或显式过期 SENDING。SENT、活动 SENDING 与非法状态受保护。 |
| 持久化边界 | 服务仅把 Spring DAO 和 MyBatis 持久化异常转为现有 `OutboxPersistenceException`。程序异常保持原样。 |
| 旧 Publisher | 七个都按本次领取凭证完成，严格只认非空 `SEND_OK`。未确认用原重试路径。确认后 `markSent` 抛错或零行均不会调用 `markFailed`。实库争抢、旧租约、人工重试及七个发布器现有测试均实际复跑。 |

原设计第 1 节的旧实现问题表对应 Phase 0。实施以其修订第 3 节和 Phase 1 现行代码为准。实际服务使用已注入 Clock 的整秒 `now()`、`currentLease` 和显式 wrapper。Phase 2 直接复用，未重建租约、CAS 或退避。文档中的结果计数松写法与旧 bool 描述已对齐实际精确等式及 Optional。启动条件用两个显式属性的 `@ConditionalOnProperty` 表达，与设计的布尔条件等价。调度按既有周期键读取，默认值及正数校验由属性 Bean 支持。新增测试以实际 Spring Boot 4.2.0 与 Jackson 3.1.8 运行。

## 3. 实施范围、类型与接口

生产新增集中在原 `com.ecommerce.common.outbox` 包。保留原自动配置及 Phase 1 基础设施。没有新增 Maven 模块、依赖、数据库 DDL、业务配置、业务注册表或 MQ SDK 实现。

| 类型 | 职责 |
| --- | --- |
| `TopicDescriptor`、`TopicRegistry`、包内 `DefaultTopicRegistry` | 显式类型绑定，精确查找，拒绝重复，提供不可变注册快照。 |
| `OutboxPayloadReader`、包内 `JacksonOutboxPayloadReader` | 接受指定 Java 类型并用现有 JsonMapper 绑定。 |
| `OutboxTransport` | 发送端口。正常返回表示满足实现约定的确认语义。 |
| `OutboxSendException`、`OutboxPermanentSendException`、`InvalidOutboxPayloadException`、`OutboxFailureKind` | 可重试、明确永久或输入错误，以及稳定 last_error 前缀。复用已有 `OutboxPersistenceException`。 |
| `OutboxRelay`、`DefaultOutboxRelay`、`RelayRunResult`、包内 `OutboxInterruption` | 无状态的顺序批次、租约传递和完成分类，处理中断并返回完整批次计数。 |
| `OutboxPublisherProperties`、`OutboxRelayAutoConfiguration`、`OutboxRelayScheduler` | Spring 开关、默认 Bean、启动校验、调度与顶层日志。 |

~~~java
record TopicDescriptor(String topic, Class<?> payloadType) {
    static TopicDescriptor of(String topic, Class<?> payloadType);
}
interface TopicRegistry {
    Optional<TopicDescriptor> find(String topic);
    Set<String> topics();
    static TopicRegistry of(Iterable<TopicDescriptor> descriptors);
}
interface OutboxPayloadReader { Object read(String json, Class<?> payloadType); }
interface OutboxTransport { void send(String topic, Object payload); }
interface OutboxRelay { RelayRunResult runOnce(); }
record RelayRunResult(int loaded, int claimed, int sent, int retryableFailed,
                      int permanentlyFailed, int skipped, int leaseLost, int stateUpdateErrors) {}
~~~

公开实现构造器为 `DefaultOutboxRelay(OutboxService, TopicRegistry, OutboxPayloadReader, OutboxTransport, int)`。结果提供各字段访问器及 `boolean hasActivity()`。公共失败枚举提供 `String format(String detail)`，输入异常提供 `String getPayloadType()`。发送异常提供消息及可选 cause 的构造器。调度入口是 `void OutboxRelayScheduler.poll()`，属性 Bean 提供 `getBatchSize()/setBatchSize(int)` 和 `getFixedDelayMs()/setFixedDelayMs(long)`。 [核心代码](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/DefaultOutboxRelay.java) · [结果类型](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/RelayRunResult.java)

## 4. 批次编排、异常及计数

~~~mermaid
flowchart TD
  L[loadPendingBatch] --> C[逐条 markSending]
  C -->|Optional.empty| S[skipped]
  C -->|领取成功| T[留存同一 lease 并查 topic]
  T -->|无映射| P[markPermanentlyFailed]
  T -->|有映射| R[按 descriptor 反序列化]
  R -->|输入无效| P
  R -->|合法对象| M[Transport.send]
  M -->|明确永久失败| P
  M -->|暂时失败| F[markFailed]
  M -->|正常返回| A[markSent]
  P --> U[只调用一次完成 CAS]
  F --> U
  A --> U
  U -->|true| O[对应 sent 或失败分类]
  U -->|false| X[leaseLost]
  U -->|持久化异常| D[stateUpdateErrors]
  S --> Z[批次完成后验证守恒]
  O --> Z
  X --> Z
  D --> Z
~~~

完整批次按 `loaded = claimed + skipped` 与 `claimed = sent + retryableFailed + permanentlyFailed + leaseLost + stateUpdateErrors` 验证。每条候选恰有一个终结分类。只有发送正常返回且 `markSent` 为 true 才计 sent。混合实测结果为 `(6,5,1,1,1,1,1,1)`，兑现全部分类。构造器拒绝负计数、漏计及重复计数。中断或异常结束不返回部分汇总。

| 场景 | 更新或异常 | 正常批次中的对应计数 |
| --- | --- | --- |
| 领取 CAS 空 | 无后续读取或发送 | skipped |
| 未知 topic | `markPermanentlyFailed(lease, "UNKNOWN_TOPIC: <topic>")`，不调 reader 或 transport | 更新成功才是 permanentlyFailed |
| 输入非法或 reader 返回 null | `markPermanentlyFailed(lease, "INVALID_PAYLOAD: <topic>")`，不发送 | 同上 |
| `OutboxPermanentSendException` | `markPermanentlyFailed`，前缀 `PERMANENT_SEND_FAILURE:` | 同上 |
| `OutboxSendException` | `markFailed`，前缀 `RETRYABLE_SEND_FAILURE:`。原服务计算退避 | 更新成功才是 retryableFailed |
| Transport 正常返回 | 独立调用 `markSent` | 更新成功才是 sent |
| 任一完成更新返回 false | 不尝试另一种完成更新 | leaseLost |
| 任一完成更新抛 `OutboxPersistenceException` | 记录更新、操作和租约上下文，继续其余行 | stateUpdateErrors |
| 加载、领取持久化异常或其他未分类 RuntimeException | 原异常向上抛出 | 本轮无汇总 |
| 线程中断或异常因果链中的 InterruptedException | 保留或恢复中断标记，终止本轮。透传原异常，已置标记且无原异常时抛 CancellationException | 本轮无汇总 |

核心代码直接传递领取时的租约对象，测试用对象身份及调用顺序验证。核心和调度无外层数据库事务，使用原 mapper 的独立 SQL，远程发送在领取之后。真实并发测试中的替身 Transport 确认线程无实际事务。发送 try/catch 与 `markSent` 所在更新边界分离，更新的零行、持久化失败和程序失败用例均断言不会改调用 `markFailed`。放行与失败记录均使用原 CAS。日志保留 topic、ID、状态或操作，避免输出 payload 或含输入文本的异常消息。 [核心测试](../ecommerce-common/src/test/java/com/ecommerce/common/outbox/DefaultOutboxRelayTest.java)

## 5. Registry 与 JSON 兼容

`TopicDescriptor` 拒绝 null、空白、超过 128 字符的 topic 和 null 类型，保留原字符串。Registry 工厂只从显式描述符构建独立映射，返回不可改集合。重名即失败，包括相同 payload 类型。精确查不到时返回空 Optional。空 Registry 可以构建，Relay 启用时会由独立启动检查拒绝，适用于默认及自定义 Registry。

默认 reader 注入应用 `JsonMapper`，字面 null、Java null、空白或绑定结果 null 按无效输入处理。只转换 `StreamReadException` 和 `MismatchedInputException`（含 `InvalidFormatException`）。映射定义错误、构造器实现故障和非 Jackson RuntimeException 保持原样。未引入新的类型反序列化策略或从数据库解析类名。真实 `JacksonConfig` 用例覆盖超 JS 安全整数的 Long 字符串、日期格式、BigDecimal、枚举、空字符串 JSON 值、错误类型、非法 JSON 及尾随值。装配测试用定制日期格式再验证实际读到应用的同一个 mapper 约定。 [Registry 测试](../ecommerce-common/src/test/java/com/ecommerce/common/outbox/TopicRegistryTest.java) · [Reader 测试](../ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxPayloadReaderTest.java)

## 6. 自动配置条件及调度

登记 `AutoConfiguration.imports` 并在原 `OutboxAutoConfiguration` 之后装配。属性键继续是 `outbox.publisher.batch-size` 与 `outbox.publisher.fixed-delay-ms`，默认 20 与 5000ms，均须为正。原生产应用配置、各自批量、轮询及 MQ 超时均保持不变。

| outbox.enabled | outbox.relay.enabled | 装配结果 |
| --- | --- | --- |
| 未配置或 false | 未配置、false 或 true | 没有新增 Relay 相关 Bean，依赖可缺省。 |
| true | 未配置或 false | 原 Outbox 按原条件运行，不新增 Relay、reader、调度、属性或启动检查 Bean。 |
| true | true，依赖完整 | 原 Outbox 基础设施照常，单一 Relay、reader、Scheduler。Registry 和 Transport 由调用方提供。 |
| true | true，任一端口缺失 | 容器启动失败。 |
| true | true，Registry 为空 | 容器启动失败，包含定制 Registry 返回空集合。 |
| true | true，提供自定义 Relay 或全局懒加载 | 独立且非懒的启动校验仍需要 Registry、Transport 并校验非空及配置。默认 reader 和 Relay 按已有 Bean 回退。 |

实际 Spring 上下文验证默认关闭、两个共同启用、真实 Boot 的全局懒初始化处理器、有无两个依赖、空 Registry、属性非法、自定义 Registry / reader / transport / Relay 及合法调度。启动校验用独立的 `@Lazy(false)` Bean，调度 Bean 也明确非懒。使用 Spring 调度后处理器验证只注册一个任务及绑定的 fixed delay，接入受控 TaskScheduler，再运行实际任务 Runnable。库不会启用调度，需要宿主已有 `@EnableScheduling`。调度器只调用 runOnce，按有领取活动输出完整统计，区分持久化、程序异常和中断。顶层测试核对异常后下一轮仍可运行、已中断时不启动下一轮及日志不泄漏异常内文本。 [自动配置及调度测试](../ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxRelayAutoConfigurationTest.java) · [调度异常测试](../ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxRelaySchedulerTest.java)

## 7. 依赖与隔离实库证据

~~~mermaid
flowchart LR
  S[现有业务服务] --> C[ecommerce-common]
  subgraph C[ecommerce-common]
    A[Spring Boot 自动配置与调度] --> R[DefaultOutboxRelay]
    A --> J[已有 JsonMapper]
    R --> O[OutboxService 端口]
    R --> G[TopicRegistry / PayloadReader / Transport 端口]
    O --> M[原 MyBatis 持久化实现]
  end
~~~

`jdeps` 的回归测试校验核心及主要端口的编译产物，拒绝 Spring、MyBatis、RocketMQ、Kafka 与其他业务包的直接类型依赖。common 测试运行类路径亦断言 RocketMQ SDK 类缺席。POM、Maven 根模块表及依赖关系没有改动。扫描根 POM 中 21 个子模块的真实声明无环，common 无仓内模块依赖，图清单见 `module-dependencies.log`。完整 reactor 编译通过。七个 Publisher 的生产文件在本轮相对 HEAD 逐字节未变，七类既有测试合计 68 项。候选 07 的生产、测试、冻结 JSON 和脚本未修改。 [架构检查](../ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxRelayArchitectureTest.java)

真实 MySQL 复用现有 Outbox 测试夹具和项目 DDL。三个新场景如下。 [实库测试](../ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxServiceMySqlIntegrationTest.java)

1. 两个 Relay 的真实 SELECT 均加载相同候选集，以 `CyclicBarrier` 同步，后续真实 CAS 使用独立线程的 MyBatis 连接。两条行各发送一次，共两个跳过，最后均为 SENT。Transport 是替身。
2. 第一个 Relay 已确认发送，在三种完成路径中仅故障注入 `markSent` 边界。实际状态仍为 SENDING、原计数 0、错误为空，119 秒不可拉取。第二个 Relay 用固定时钟在 120 秒重领并重发，落库为 SENT。总两次发送，旧凭证更新为零行。故障是注入，提交时的真实断线窗口未模拟。
3. 未知 topic、JSON null、正常行和既有 SENT 凭证混在同一个真实库中。两条毒消息写各自行内上限与原定前缀，正常行发送一次，SENT 凭证不领取，下一轮无候选。原有 20 条 SQL、旧租约及人工重试实例全部保留。

## 8. 正式验收和数量对账

在修改前执行下列命令去掉第一条 Maven 命令的四步基线。实现后先单跑第一条 common 定向测试，再执行完整五步。

~~~bash
scripts/test-order-phase1-mysql.sh -- bash -e -c '
  mvn -B -ntp -pl ecommerce-common -am test
  mvn -B -ntp -pl ecommerce-order -am test
  mvn -B -ntp -pl ecommerce-gateway -am test
  mvn -B -ntp -fae clean test
  mvn -B -ntp -Dmaven.test.skip=true package
'
~~~

环境为 OpenJDK 21.0.13.1、Maven 4.0.0-rc-7、Docker 29.1.3。脚本使用 `mysql:26.10.0.1`，实际 SQL 版本 26.10.0，随机回环端口、tmpfs、一次性凭据及项目 DDL。订单和 common 使用两个隔离库，脚本退出自动清理。未访问真实业务库。全程日志保存在 `/tmp/ecommerce-outbox-phase2.zGO8l9`。基线、定向和正式日志分别为 `baseline-*.log`、`common-targeted.log`、`final-*.log`。对应 `*-exit-status` 保存退出码，`environment.log` 与 `run-matrix.sh` 保存版本和命令。开发时 Registry、核心和配置的 red 日志记录新类型尚未实现时的预期编译失败，green 定向日志分别记录实现后的运行结果。

| 执行范围 | 基线 | Phase 2 实际 | 失败／错误／跳过 |
| --- | ---: | ---: | --- |
| common 定向及正式 | 58 | 131 | 0／0／0 |
| 订单 reactor | 559 | 632 | 0／0／0 |
| 订单模块 | 338 | 338 | 0／0／0 |
| 网关 reactor | 94 | 167 | 0／0／0 |
| 网关模块 | 36 | 36 | 0／0／0 |
| 全仓 clean test | 1254 | 1327 | 0／0／0 |
| 分步 package | 成功 | 成功 | 测试结果来自上方命令 |

增量全部来自 common。Registry 8、核心 27、reader 12、自动配置 18、调度 3、依赖检查 2、MySQL 3，合计 73 个实例，未删减旧用例。订单模块与网关模块数量相同，两个 reactor 和全仓各增加 common 的 73 项。common 实库从 20 增至 23 项。

订单 reactor 和全仓的 19 条业务锁等待均按真实请求/阻塞连接对精确匹配，且各包含一条无关等待负向验证。39 条 HTTP 路由和 36 份冻结 HTTP 响应、9 个 topic 的存储/wire 及 1 个 SENT 拒绝凭证按候选 07 的原测试验证。七能力、原三调度、无包环、已退役 OrderService、事务提交及回滚断言均按原测试通过。网关为本地契约测试。冻结资源的 Git 比对、连接对清单与七发布器比对见 `scope-verification.log`。

## 9. 文件清单与 Git 差异

新增文件和修改文件全部列于下方。实现增量为 common 的 17 个生产类型、6 个新测试类、已有 MySQL 测试的追加覆盖及 imports 注册。文档只更新现行详细设计并新增本报告，历史报告保留。统计使用临时索引计入新增文件，实际暂存区为空。

~~~text
 docs/design-01-outbox-relay.md                                                                           |   9 +-
 docs/phase-2-outbox-relay-report.md                                                                      | 215 ++++++++++++++++++++++++++++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/DefaultOutboxRelay.java                       | 174 +++++++++++++++++++++++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/DefaultTopicRegistry.java                     |  37 +++++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/InvalidOutboxPayloadException.java            |  15 ++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/JacksonOutboxPayloadReader.java               |  30 ++++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxFailureKind.java                        |  12 ++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxInterruption.java                       |  32 +++++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxPayloadReader.java                      |   8 ++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxPermanentSendException.java             |  12 ++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxPublisherProperties.java                |  31 ++++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxRelay.java                              |   9 ++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxRelayAutoConfiguration.java             |  59 ++++++++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxRelayScheduler.java                     |  44 ++++++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxSendException.java                      |  12 ++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxTransport.java                          |  13 ++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/RelayRunResult.java                           |  37 +++++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/TopicDescriptor.java                          |  22 +++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/TopicRegistry.java                            |  16 +++
 .../src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports  |   1 +
 ecommerce-common/src/test/java/com/ecommerce/common/outbox/DefaultOutboxRelayTest.java                   | 398 ++++++++++++++++++++++++++++++++++++++++++++++++++++
 ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxPayloadReaderTest.java                  | 124 ++++++++++++++++
 ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxRelayArchitectureTest.java              |  67 +++++++++
 ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxRelayAutoConfigurationTest.java         | 304 +++++++++++++++++++++++++++++++++++++++
 ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxRelaySchedulerTest.java                 |  77 ++++++++++
 ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxServiceMySqlIntegrationTest.java        | 120 ++++++++++++++++
 ecommerce-common/src/test/java/com/ecommerce/common/outbox/TopicRegistryTest.java                        |  74 ++++++++++
 27 files changed, 1949 insertions(+), 3 deletions(-)
~~~

## 10. 限制、独立回滚及 Phase 3 前置条件

Phase 2 保持默认关闭。在旧发布器尚无互斥开关时，不在任何现有业务服务启用 Relay。Phase 3 需要单独实现并验证实际 RocketMQ 适配器的 `SEND_OK`、其他结果、包装异常与真实中断。后续服务迁移才验证显式生产 topic、原业务载荷、真实 Broker 重投与单轮询切换。完整跨服务联调、生产时钟偏差、JDBC 提交应答丢失、真实 Broker 或网络、单次 `clean verify` 的历史 Saga 类路径仍未验证。秒级租约继续受统一时区和同步时钟约束。确认后数据库失败可能重发，因而维持至少一次语义。

如需回滚，独立移除本报告清单中的增量及新增 imports 条目，保留 `ea7805f` 上的候选 07 和 `c4cdfbb` 的 Phase 1。无需数据、DDL 或消息迁移。按四步隔离基线复跑并核对订单精确锁等待与契约。当前工作区未提交或推送。

**Phase 2 验收通过，满足 Phase 3 技术前置条件。** 本轮停在 Phase 2，等待人工 Review 和后续独立授权。

## 11. Phase 2 提交前最终核查

**R01-P2-01 已关闭。** 当前 HEAD 和本地 `origin/master` 均为 `ea7805fde32a10704ea90f37b7f8aa4bc1c2fbe2`。Phase 2 仍是工作区增量，暂存区为空。第 8、9 节保留原获评审的实现和执行记录，最终结果以本节为准。

### Jackson 3.1.8 输入与程序异常

使用真实 `JacksonConfig` 生成的 `JsonMapper`、最小 DTO 和本地 Jackson 3.1.8 源码完成核查。默认 reader 继续精确转换输入异常。新增转换的是独立于 `StreamReadException` 的 `StreamConstraintsException`，触发包括本项目实际配置的数字长度 1000 和嵌套深度 500。修改前，过长数字和深嵌套会中止整个批次并留下 SENDING，租约到期后可重复阻塞。修改后按既有 `INVALID_PAYLOAD` 耗尽当前行，实测继续发送后一条并校验同一租约、状态更新次序和计数。没有改变应用 Jackson 配置或 Relay 编排。

| 实际输入或故障 | 实际 Jackson 表现 | 当前 reader 和 Relay 行为 |
| --- | --- | --- |
| 截断 JSON、尾随值 | `UnexpectedEndOfInputException` 属于 `StreamReadException`，尾随值抛 `MismatchedInputException` | 输入失败，永久标记 |
| 字段类型不匹配、非法枚举、无法解析的日期 | `MismatchedInputException`，非法枚举和日期格式抛其子类 `InvalidFormatException` | 输入失败。现有日期解析器仍允许的值继续接受，例如实测 2026-02-30 解析为 2026-02-28。 |
| Long 越界 | 数字 token 抛 `InputCoercionException`（`StreamReadException` 子类），数字字符串抛 `InvalidFormatException` | 输入失败，永久标记 |
| 数字超长、JSON 深度超限 | `StreamConstraintsException` 直接继承 `JacksonException` | 输入失败，永久标记，继续当前批次 |
| JSON 字面 null | Jackson 返回 Java null | reader 拒绝，永久标记 |
| DTO 映射定义错误 | `InvalidDefinitionException` 属于 `DatabindException` | 原样传播，保留租约 |
| DTO 构造器程序异常 | `ValueInstantiationException` 包装原 `IllegalStateException` | 原样传播，保留租约 |
| 自定义反序列化器程序异常或声明输入不匹配 | 普通程序异常包装为 `DatabindException`。显式 `reportInputMismatch` 抛 `MismatchedInputException`。 | 程序异常传播。声明输入不匹配才标记毒消息。 |
| 自定义反序列化器包装的 `InterruptedException` | `DatabindException → IllegalStateException → InterruptedException` | Relay 保留异常、恢复中断标记、停止批次。实测不执行任何错误状态更新，也不领取后一条。 |
| 其他 Jackson 异常 | `JacksonIOException`、定义及实例化错误等同属 `JacksonException`，但没有证明输入有误 | 父类不作为捕获范围。继续保留现有 mapper 可绑定的 coercion 和字段规则。 |

[reader](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/JacksonOutboxPayloadReader.java) · [定向测试](../ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxPayloadReaderTest.java) · [设计第 3.5 节](design-01-outbox-relay.md#35-outboxpayloadreader)

### TopicDescriptor 边界

项目 DDL 实际为 `VARCHAR(128)`、`utf8mb4`。隔离 MySQL 只读探针实测 128 个补充字符的 `CHAR_LENGTH` 为 128，Java `String.length()` 为 256。公共描述符改用 Unicode 码点计算存储上限，接收后保留原字符串。128 个补充字符可以注册和查回，129 个拒绝。原大小写、空白匹配及 ASCII 边界仍由既有测试校验。生产七个 Publisher 的 23 个注册项逐项匹配已提交源码，最长为 27 个 ASCII 字符。RocketMQ Client 5.3.2 的 `Validators.checkTopic` 另施加 127 字符上限及其字符范围。公共 Registry 保留与 DDL 一致的上限，本阶段没有改变 Broker 的验证或配置。 [DDL](sql/migrations/2026-05-28-transactional-outbox.sql) · [描述符](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/TopicDescriptor.java) · [Registry 测试](../ecommerce-common/src/test/java/com/ecommerce/common/outbox/TopicRegistryTest.java)

### 最终验收对账

定向测试先在旧实现复现 4 个问题用例（2 失败、2 错误），修复后 29 项全部通过。相比原 Phase 2 验收，`OutboxPayloadReaderTest` 多 8 项，`TopicRegistryTest` 多 1 项。17 个新增生产类型、6 个新增测试类、原 MySQL 测试扩展及自动配置 imports 的文件清单与第 9 节相同。提交前本轮只收敛 reader、descriptor、对应两个测试文件及设计和报告。POM、七个 Publisher、业务生产代码、DDL、配置和冻结资源未改动。

| 验收项 | 原 Phase 2 | 提交前最终复跑 |
| --- | ---: | ---: |
| common reactor | 131 | 140 |
| 订单 reactor／订单模块 | 632／338 | 641／338 |
| 网关 reactor／网关模块 | 167／36 | 176／36 |
| 全仓 clean test | 1327 | 1336 |
| 分步 package | 成功 | 成功 |

正式重复第 8 节的隔离五步命令，五步及整体退出码均为 0，所有测试 0 失败、0 错误、0 跳过。订单 reactor 和全仓各实际记录同一组 19 条按请求者和阻塞者精确匹配的业务锁等待，另有原负向等待测试。原 39 条 HTTP 路由、36 份冻结 HTTP、9 个 MQ topic 样本、SENT 拒绝凭证、三项调度和订单无环依赖检查继续通过。Relay 双开关的默认关闭、原 fail-fast 和装配测试通过。测试仅使用隔离 MySQL，未访问业务库、未连接真实 Broker。

证据保存在 `/tmp/ecommerce-outbox-phase2-review.SKBgSG`。包含 `probe-before.log`、`probe-after.log`、`topic-storage.log`、`topics.log`、定向测试的 `focused-{red,green}.log`、`final-{common,order,gateway,all,package}.log`、`final-exit-status` 及 `scope-verification.log`。待提交清单另存为 `pending-files.txt`。

**建议提交信息** `feat(outbox): introduce reusable relay core with lease-safe processing`。步骤 A 完成，等待使用者独立提交 Phase 2，并另行授权开始步骤 B。
