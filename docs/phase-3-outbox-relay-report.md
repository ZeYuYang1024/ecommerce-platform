# 候选方案 01 · Phase 3 RocketMQ Adapter 实施报告

Phase 3 在独立的 `ecommerce-outbox-rocketmq` 库中实现并验证 RocketMQ 发送端口。既有业务服务未接入该库，生产 Relay 保持默认关闭。正式验收新增 46 项 Adapter 测试，全仓 1382 项，0 失败、0 错误、0 跳过。分步打包成功。满足 Phase 3 验收条件，等待人工 Review 和 Phase 4 独立授权。

## 1. Git 基线与 Phase 2 复核

Phase 2 已独立提交并推送为 `31d9a2c45eecd4bb4eae527d51cee7a3ff22f6a5`。步骤 B 开始时分支为 `master`，HEAD 和本地 `origin/master` 均在该提交，索引、工作区和未跟踪文件为空。候选 07 Phase 4.1 归档提交 `ea7805f` 是该提交的直接父提交。 [Phase 2 最终核查](phase-2-outbox-relay-report.md#11-phase-2-提交前最终核查)

R01-P2-01 在 Phase 2 已关闭。真实 Jackson 3.1.8 探针证实读取约束异常与输入绑定异常可永久失败，映射定义、构造器和自定义反序列化器程序异常保持传播。真实 Reader 与 Relay 用例证实超限消息不会阻塞下一条，包装中断恢复标记、保留租约且不写失败状态。该提交同时用 Unicode 码点与 MySQL `VARCHAR(128)` 对齐。Phase 3 没有改动上述 common 代码或测试。

新增模块前先复跑五步隔离基线。common 140、订单 reactor 641（订单 338）、网关 reactor 176（网关 36）、全仓 1336，原 19 条精确业务等待及负向等待通过，均零失败、错误和跳过，分步打包成功。这是 Phase 2 最终收敛后的实际基线，高于原评审报告 1327 的 9 项来自步骤 A 的 reader 和 topic 边界补测。

## 2. 新模块结构与依赖

~~~text
ecommerce-outbox-rocketmq/
  pom.xml
  src/main/java/com/ecommerce/outbox/rocketmq/
    RocketMQOutboxTransport.java
    RocketMQOutboxAutoConfiguration.java
  src/main/resources/META-INF/spring/
    org.springframework.boot.autoconfigure.AutoConfiguration.imports
  src/test/java/com/ecommerce/outbox/rocketmq/
    RocketMQOutboxTransportTest.java
    RocketMQOutboxAutoConfigurationTest.java
    RocketMQOutboxRelayIntegrationTest.java
    RocketMQOutboxWireContractTest.java
~~~

根 POM 在 `modules` 和 `dependencyManagement` 各登记一次新库。新库复用现有 Java 21、Spring Boot 4.2.0 及 `rocketmq-spring-boot-starter` 2.3.6 版本管理，实际 SDK Client 与 Remoting 为 5.3.2。Spring Boot 测试 starter 仅测试范围。Adapter 为普通 JAR，无启动入口或 Boot repackage。三个冻结样本通过测试资源 include 原样引用，既有订单测试资源不进入生产包。

~~~mermaid
flowchart LR
  A[新 Adapter 库] --> C[ecommerce-common]
  A --> S[RocketMQ Spring 2.3.6 / Client 5.3.2]
  B[七个现有 Publisher] --> C
  B --> S
~~~

本地 reactor 子模块 21 → 22。解析实际 POM 并遍历模块依赖无环。common 没有 Adapter 及 RocketMQ 依赖，Adapter 仅依赖仓内 common。实际 Surefire 类路径核对了 RocketMQ 版本与现有业务一致，旧业务服务没有 Adapter 类路径。原 common 依赖检查继续覆盖核心对 Spring、MyBatis、MQ 和业务模块的直接引用限制。 [父 POM](../pom.xml) · [模块 POM](../ecommerce-outbox-rocketmq/pom.xml)

## 3. Transport 确认、异常与中断

~~~java
public final class RocketMQOutboxTransport implements OutboxTransport {
    public RocketMQOutboxTransport(RocketMQTemplate template);
    public void send(String topic, Object payload);
}
~~~

实现调用模板的 `syncSend(String, Object)` 一次，传原 topic 和 payload 对象。SDK 2.3.6 源码第 710–725 行从 Producer 获取配置超时，再以 `MessageBuilder.withPayload` 创建消息，第 680–700 行转换并调用 Producer。Adapter 不指定超时、tag、header 或编码。真实 SDK 转换测试让 Producer 替身返回 4321ms 的配置值并核对实际收到该超时。SDK 内部已有的重试策略沿用原行为。 [Transport 源码](../ecommerce-outbox-rocketmq/src/main/java/com/ecommerce/outbox/rocketmq/RocketMQOutboxTransport.java)

| 结果 | Adapter 行为 |
| --- | --- |
| 非空结果，状态 `SEND_OK` | 正常返回 |
| null 结果或 null 状态 | `OutboxSendException`，未确认 |
| `FLUSH_DISK_TIMEOUT`、`FLUSH_SLAVE_TIMEOUT`、`SLAVE_NOT_AVAILABLE` | `OutboxSendException`，未确认 |
| 以后出现的其他状态 | 同一非 OK 比较路径 |

未确认结果不能用来判断 Broker 是否已经收件。保持至少一次语义。

| 异常或中断 | Adapter 行为 |
| --- | --- |
| `MessagingException` 包装 `MQClientException`、`RemotingException` 或 `MQBrokerException` | 转为 `OutboxSendException`，安全短消息保留原模板异常为 cause，根因可追溯。连续的 Messaging 包装也识别。 |
| SDK 包装的 `IllegalArgumentException`、`IllegalStateException` 或其他 RuntimeException | 传播原 RuntimeException 对象。无已知发送根因的 MessagingException 保持未分类。 |
| 直接抛出的非 Messaging RuntimeException | 原样传播。Adapter 不增加通用异常捕获。 |
| `InterruptedException` 藏在单层或多层 cause 中 | 优先于普通失败分类，恢复线程标志，传播原 MessagingException。因果链遍历防止循环。 |
| 进入前已经中断、或模板正常返回但已置标志 | 保留标记并抛出 `CancellationException`。前者不调用模板，后者不判断返回状态为重试失败。 |

与设计示例的区别是检查整条因果链的中断，并按 Producer 声明的已知三类检查型异常转换正常发送失败。未知原因不会占用 Outbox 重试次数。真实 Relay 联合测试在 SDK 包装中断下保留标志且不做任何完成更新、也不领取下一条，Phase 2 接口已足够。

Adapter 自身无 payload 日志。其新增异常文本只包括 topic 和发送结果。测试用含标记的故障原因确认文本及 Adapter 日志不复制 payload，同时保留原 cause。SDK 源码第 698 行在 SDK 自己捕获发送异常时会记录 Spring Message 和原异常，这是旧 Publisher 既有行为。本阶段没有修改 SDK 日志。真正联调时需将 SDK 原有错误日志和 Adapter 的安全短消息区分。 [发送及异常测试](../ecommerce-outbox-rocketmq/src/test/java/com/ecommerce/outbox/rocketmq/RocketMQOutboxTransportTest.java)

## 4. 自动配置的条件和顺序

自动配置通过模块的 `AutoConfiguration.imports` 注册。使用 `@AutoConfiguration(after = RocketMQAutoConfiguration.class, before = OutboxRelayAutoConfiguration.class)`。SDK 模板先定义，Adapter 提供 Transport，然后 common 独立启动检查解析依赖。原 common 对原 `OutboxAutoConfiguration` 的顺序保持。利用实际 SDK 自动配置及 Producer 替身验证 Bean 定义顺序并使用 SDK 提供的模板。没有连接 Broker。

| 场景 | Spring 上下文结果 |
| --- | --- |
| 任一开关未开启，包括 relay 缺省 | 没有新增发送 Bean 或 Relay/Scheduler |
| 两个开关开启，SDK Template 类不在过滤后的类路径，且无自定义 Transport | Adapter 跳过，原 common 启动校验失败 |
| SDK Template 类存在但缺 Bean，且无自定义 Transport | 注入阶段启动失败。全局懒加载不能推迟该校验。 |
| 两开关开启，模板与非空 Registry 完整 | 一个 Adapter Transport、一个 common Relay 和一个原 common Scheduler |
| 有用户 Transport | 即使模板 Bean 缺失或 SDK 类被过滤，也使用用户实现，默认 Adapter Bean 回退 |
| Registry 缺失或为空 | 仍使用 Phase 2 的原启动失败。自定义 Relay 和全局懒加载不绕过。 |

[自动配置源码](../ecommerce-outbox-rocketmq/src/main/java/com/ecommerce/outbox/rocketmq/RocketMQOutboxAutoConfiguration.java) · [真实上下文测试](../ecommerce-outbox-rocketmq/src/test/java/com/ecommerce/outbox/rocketmq/RocketMQOutboxAutoConfigurationTest.java)

## 5. Relay 联合与序列化证据

联合测试使用真实 `DefaultOutboxRelay` 与 Adapter、受控模板，检查发送后才以原 lease 标记 SENT。非 OK、空结果或 SDK 检查型失败都以原 lease 进入 `markFailed`，随后继续处理下一条。程序错误与中断中止批次，且不执行状态更新。确认后 `markSent` 返回 false 或抛持久化异常，仅计入 `leaseLost` 或 `stateUpdateErrors`，同批其余消息继续，不改调用 `markFailed`。校验调用顺序、对象身份、禁止调用和完整计数。 [联合测试](../ecommerce-outbox-rocketmq/src/test/java/com/ecommerce/outbox/rocketmq/RocketMQOutboxRelayIntegrationTest.java)

Wire 测试将 `after-sale-refund-requested`、`order-created`、`recommendation-signal` 的冻结存储 JSON 交给项目 `JacksonConfig` 实际生成的 JsonMapper，经 common Reader 得到 DTO 对象。使用真实 RocketMQ Template、真实消息转换器，只有底层 Producer 使用替身。Producer 收到的对象 JSON 与三个冻结 `wire` 样本逐树相等，验证 Long 存储字符串到原 wire 数字的差异、显式 null、原枚举及金额，并验证无 JSON 二次编码。另用现有 `OrderRefundedMessage` 的固定输入验证日期字段 `yyyy-MM-dd HH:mm:ss`、超 JS 安全整数的 Long 和高精度金额。相比旧链路没有改变 Producer 超时、目标和默认消息 tag/延迟。 [Wire 测试](../ecommerce-outbox-rocketmq/src/test/java/com/ecommerce/outbox/rocketmq/RocketMQOutboxWireContractTest.java)

## 6. 正式验收、兼容范围与对账

~~~
scripts/test-order-phase1-mysql.sh -- bash -e -c '
  mvn -B -ntp -pl ecommerce-common -am test
  mvn -B -ntp -pl ecommerce-outbox-rocketmq -am test
  mvn -B -ntp -pl ecommerce-order -am test
  mvn -B -ntp -pl ecommerce-gateway -am test
  mvn -B -ntp -fae clean test
  mvn -B -ntp -Dmaven.test.skip=true package
'
~~~

执行环境为 Java 21.0.13.1、Maven 4.0.0-rc-7、Docker 29.1.3、临时 MySQL `mysql:26.10.0.1`（服务端 SQL 版本 26.10.0），使用原隔离脚本、一次性 loopback 数据库与项目 DDL。基线先执行除了 Adapter 的五步，全部退出 0。正式六步与整体退出 0。

| 执行项 | Phase 2 实测基线 | Phase 3 正式实测 | 失败／错误／跳过 |
| --- | ---: | ---: | --- |
| common reactor | 140 | 140 | 0／0／0 |
| Adapter reactor／模块 | — | 186／46 | 0／0／0 |
| 订单 reactor／模块 | 641／338 | 641／338 | 0／0／0 |
| 网关 reactor／模块 | 176／36 | 176／36 | 0／0／0 |
| 全仓 clean test | 1336 | 1382 | 0／0／0 |
| 分步 package | 成功 | 成功 | 打包命令按指定参数跳过测试 |

新增实例分布为 Transport 20、Spring 自动配置 14、Relay 联合 8、Wire 4。Adapter 定向测试全部执行。开发期间对新增未实现类型保留两次预期编译失败日志，随后定向通过。正式全仓只增加 Adapter 实例，旧用例未弱化或删除。

对基线 Git blob 逐字节核对原七个 Publisher、订单生产与测试源码、36 份 HTTP 与 9 个 MQ 黄金和一个 SENT 样本，均未变。七类 Publisher 原 68 个测试实例复跑。订单 reactor 和全仓各包含相同的原 19 条精确连接对等待及另一个无关等待负向用例。原 39 条 HTTP 路由、三项订单调度、订单包图无环、七能力装配、SENT 凭证和冻结存储/wire 合同均继续验收。真实 MySQL 是原隔离环境，HTTP、Feign 与 MQ 使用原本地契约或替身测试。不存在真实 Broker 发消息的结果。

命令、环境、退出码及日志位于 `/tmp/ecommerce-outbox-phase3.bajVu4`，包括 `run-matrix.sh`、`environment.log`、`baseline-*.log`、`transport-red.log`、`config-red.log`、`adapter-targeted.log`、`final-*.log`，以及 `baseline-exit-status`、`final-exit-status`。 `scope-verification.log` 记录七个 Publisher 与冻结资源的摘要、业务等待及版本类路径核对。

## 7. 完整差异、回滚及下一阶段门槛

本轮工作区的完整统一差异（包括未跟踪文件）见 [phase-3-full.diff](/tmp/ecommerce-outbox-phase3.bajVu4/phase-3-full.diff)。以下为文件明细和行数，统计及生成差异均不触及真实索引。

~~~text
Add	Del	File
6	0	pom.xml
44	0	ecommerce-outbox-rocketmq/pom.xml
28	0	ecommerce-outbox-rocketmq/src/main/java/com/ecommerce/outbox/rocketmq/RocketMQOutboxAutoConfiguration.java
88	0	ecommerce-outbox-rocketmq/src/main/java/com/ecommerce/outbox/rocketmq/RocketMQOutboxTransport.java
1	0	ecommerce-outbox-rocketmq/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports
201	0	ecommerce-outbox-rocketmq/src/test/java/com/ecommerce/outbox/rocketmq/RocketMQOutboxAutoConfigurationTest.java
213	0	ecommerce-outbox-rocketmq/src/test/java/com/ecommerce/outbox/rocketmq/RocketMQOutboxRelayIntegrationTest.java
207	0	ecommerce-outbox-rocketmq/src/test/java/com/ecommerce/outbox/rocketmq/RocketMQOutboxTransportTest.java
143	0	ecommerce-outbox-rocketmq/src/test/java/com/ecommerce/outbox/rocketmq/RocketMQOutboxWireContractTest.java
147	0	docs/phase-3-outbox-relay-report.md
~~~

回滚可独立去掉根 POM 的两个 Adapter 登记项、新模块与本报告，回到 Phase 2 基线 `31d9a2c`。原服务没有新依赖和启动开关变化，不涉及配置或数据迁移。回滚后用原五步矩阵复核 Phase 2 基线。

未执行真实 Broker 连接、网络失败窗口、真实 Feign/网关联调、生产数据库或 Merchant 切换。单次 `clean verify` 的原 Saga 类路径技术债保持。已确认 SDK 原有失败日志可能包含消息对象，Adapter 安全短消息不会消除此 SDK 行为。秒级租约和至少一次语义继续沿用 Phase 1/2 的时钟、并发及重复发送约束。

Phase 4 Merchant 试点须单独授权。前置事项包括核对两个 Merchant topic 与对象契约、配置依赖与旧/新调度互斥、确认单轮询切换和回滚窗口、评估 SDK 错误日志的脱敏与访问控制，在隔离 Broker 验证实际确认、重试、监控和重放。现在停在 Phase 3，等待人工 Review。
