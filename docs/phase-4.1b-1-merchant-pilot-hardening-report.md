# 候选方案 01 · Phase 4.1B-1 实施报告

**R01-P41-01 已修复。** Merchant 资料更新只在数据库写入该入口拥有的资料字段，保留已提交的审批状态、审核意见和更新时间。真实 MySQL 先重现旧 SQL 覆盖状态，再使用同一回归测试验证修复。Notification 重复发送、事件 ID、台账、日志治理和 Topic 预置继续等待独立审批。仓库默认仍使用旧 Publisher，未开启生产试点。

## 1. Git 基线与范围

实际 HEAD 是 `d557e0b3c28b87c2db684313ff8e4e894efae16a`（`master`）；本地 `origin/master` 同值，未读取或修改实时远端。起始索引、工作区和未跟踪清单均为空。`d557e0b` 在已归档的 Phase 4 `c7be7eec5eb3412bc46275e96d7badeeb0907416` 之后仅新增专项设计；Phase 4 的父提交为 Phase 3 `8db97713eb3f35d98883a53d607b145efed8ee28`。本轮只修改 Merchant 资料更新、测试、专项设计和本报告，无 Git 暂存、提交或远端操作。

依据 [Outbox 总设计](design-01-outbox-relay.md)、[Phase 4.1 专项设计](design-01-phase-4.1-merchant-pilot-hardening.md)、[Phase 4](phase-4-outbox-relay-report.md)、[Phase 3](phase-3-outbox-relay-report.md)、[候选 07 总结](order-deep-modules-final-report.md)、[候选 07 Phase 4.1](phase-4.1-order-deep-modules-closure-report.md) 与 [CONTRIBUTING.md](../CONTRIBUTING.md)。

## 2. 原实现与缺陷

实际更新路由为 `AdminMerchantController` 的 `PUT /api/v1/admin/merchants/{id}`，保留原商家归属校验和 `@Valid`。普通 `MerchantController` 的注册入口不经过资料更新。名称查重仍只在新名称非 null 且不等于已读名称时执行，排除本 ID；冲突抛原 `MERCHANT_NAME_EXISTS`（60010002），读不到或已逻辑删除商家报原 `MERCHANT_NOT_FOUND`（60010001）。业务层只拥有 name、logo、contact_name、contact_phone、business_license 五项；HTTP 上除 logo 外仍有 `@NotBlank`。 [管理控制器](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/controller/AdminMerchantController.java#L43) · [请求 DTO](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/dto/request/MerchantUpdateRequest.java) · [错误码](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/common/MerchantErrorCode.java)

旧代码只修改已读 Merchant 的资料属性，却整体交给 `BaseMapper.updateById`。MyBatis-Plus 3.5.18.1 默认更新策略 `NOT_NULL` 使实体中非 null 的 status、reason、created_at 等可能同时写回。资料更新无事务，普通读和 UPDATE 之间审批可能提交。注册写入状态 0；审批入口是原有业务状态迁移代码，按原状态 CAS 改为通过/驳回/关停。资料写路径原先因带出整个实体成为额外状态写入路径。DDL 实际 Outbox 表名为 `message_outbox`。审核记录与 Outbox 仍随 `audit` 的原事务提交。 [Service](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/service/impl/MerchantServiceImpl.java) · [Mapper](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/mapper/MerchantMapper.java) · [表定义](init.sql#L234) · [Outbox DDL](sql/migrations/2026-05-28-transactional-outbox.sql)

原临时探针及日志仍在 `/tmp/ecommerce-outbox-phase41a.a6G8IS/`，`stale-profile-probe-exit-status=0`。日志 20–24 行显示审批提交 1，资料更新将状态写回 0，第二次审批提交 1，最终审批记录 2、Outbox 2。旧 SQL 为 `UPDATE merchant SET name=?, status=?, created_at=?, updated_at=? WHERE id=? AND deleted=0`。

## 3. 可重复的 MySQL 回归与修改前证据

`MerchantProfileUpdateIT` 复用 Merchant pilot 的真实 Spring MerchantService 代理、MyBatis、Clock、项目 DDL、独立数据源连接以及回环和数据库 guard。拦截器直接观察真实 StatementHandler，从实际 JDBC 连接读 CONNECTION_ID，记录 SQL 模板、Spring 事务状态、autocommit 和影响行数。线程 A 的资料 SELECT 完成后，在 UPDATE 执行前用 latch 暂停。线程 B 走实际审核代理，Future 返回后独立连接查到已提交的状态、审核记录及 Outbox，然后放行 A。等待均有界，测试无外层事务或 Mapper 替身。该顺序不需要 InnoDB 锁等待。 [回归测试](../ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantProfileUpdateIT.java) · [隔离夹具](../ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantPilot.java) · [隔离脚本](../scripts/test-merchant-outbox-pilot.sh)

正式红灯在修改生产前执行，退出码 1。8 项中 4 项状态断言失败、0 错误、0 跳过，其他 4 项通过。批准用例的 A 读连接 61、写连接 63（autocommit）；B 状态更新、审核 INSERT、Outbox INSERT 均在事务连接 64、各影响 1 行。观察连接 65 见 APPROVED、审核 1、审批 Outbox 1。放行 A 后写入成功 1 行，连接 66 见 PENDING。驳回及两条关停路径也都写回旧状态，见 `profile-red.log:113–155,161–207`。新测试在状态被覆盖时即失败；第二条审批记录的产生由原探针独立证明。

```sql
-- 正式红灯通过 JDBC 捕获
UPDATE merchant
SET name=?, logo=?, contact_name=?, contact_phone=?, business_license=?,
    status=?, created_at=?, updated_at=?
WHERE id=? AND deleted=0;

-- 审批原 SQL，修复前后相同
UPDATE merchant SET status=?,reason=? WHERE deleted=0 AND (id = ? AND status = ?);
```

## 4. 生产补丁与行为兼容

`MerchantServiceImpl.update` 仍先读实体并查重，保留原请求属性映射和 VO。SQL 改为按 ID 的 LambdaUpdateWrapper，只为非 null 的 name、logo、contact_name、contact_phone、business_license 生成赋值。空字符串仍写入，null 仍不清空数据库列；返回值继续由原读取快照与请求值生成，包含原来可能返回的 null。并发审核后，响应中的状态和原因仍是该请求读取时的视图，数据库以已提交审核结果为准。无新增重读、事务或受影响行数错误类型。

BaseEntity 的 `updatedAt` 标记为 INSERT_UPDATE，原填充器只填充 null。旧全实体更新会显式写已读非 null 的时间，使正常资料更新时间保持，也可能覆盖审核刚由数据库 ON UPDATE 写入的时间。Wrapper 没有实体填充，SQL 显式使用当前行的 `COALESCE(updated_at, ?)`，保留当前值；历史 NULL 才使用原填充同来源的 JVM 时间。逻辑删除仍经原 `@TableLogic` 与 Mapper 自动过滤。 [实际修复](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/service/impl/MerchantServiceImpl.java#L76) · [字段声明](../ecommerce-common/src/main/java/com/ecommerce/common/entity/BaseEntity.java) · [填充器](../ecommerce-common/src/main/java/com/ecommerce/common/config/MetaObjectHandlerConfig.java)

```sql
-- 正式绿灯 SQL
UPDATE merchant
SET name=?,logo=?,contact_name=?,contact_phone=?,business_license=?,
    updated_at = COALESCE(updated_at, ?)
WHERE deleted=0 AND (id = ?);
```

| 并发用例 | A 已读 | B 提交后 | A 提交后（旧 → 新） | 最终审核 / 审批 Outbox / 关停 Outbox |
| --- | --- | --- | --- | --- |
| PENDING → 通过 | 0 | 1 | 0 → 1 | 1 / 1 / 0 |
| PENDING → 驳回 | 0 | 2 | 0 → 2 | 1 / 0 / 0 |
| PENDING → 关停 | 0 | 3 | 0 → 3 | 1 / 0 / 1 |
| 已通过 → 关停 | 1 | 3 | 1 → 3 | 2 / 1 / 1，含先前正常通过 |

实测 A 写入五项资料，最终审核原因和状态、创建时间、审核后的更新时间保持。再次审批均抛原 `MERCHANT_NOT_PENDING`（60010004），审核与 Outbox 数不变。不存在/逻辑删除仍返回原错误，正常待审及已通过资料更新保留 null、空字符串和时间行为。历史 NULL 时间仍填充。正式绿灯连接及日志位点见测试证据。

## 5. 下游原探针与后续固化

归档源文件、脚本、日志仍在 `/tmp/ecommerce-outbox-phase4.RJRyLA/`，`downstream-exit-status=0`。`downstream-probe.log:36–57` 有两条审批、两条关停的真实 SEND_OK 及测试 Consumer 实际接收。临时探针把 wire 交给原四个 `onMessage`，使用实际 MyBatis 与事务代理，观察连接核对业务结果。四个生产监听容器及实际外部渠道均未启动。

| 服务 | 原始证据 | 后续归属和夹具 |
| --- | --- | --- |
| Auth | 同商家两次审批后一个账号、一条角色绑定。 | Auth 模块的 MerchantApprovedReplayIT，真实本地唯一键、事务和已撤销绑定保护，部署专项验证 SDK 消费组。 |
| Product | 目标商品状态 0、其他商家 1，搜索 Outbox 只有 1 条。 | Product 模块 MerchantClosedReplayIT，真实商品及 Outbox schema，复用原锁和 CAS。 |
| Seckill | 目标状态 2，其他商家状态 1。 | Seckill 模块 MerchantClosedReplayIT，应用实际 merchant_id 迁移，独立连接观察隔离。 |
| Notification | 两条 status=1 记录、两次原 AppPushChannel 日志调用。 | Notification 模块 MerchantApprovalListenerIT，真实 SDK 监听、独立数据库和可控渠道。该重复副作用仍是后续实施与生产阻塞项，本轮没有把预期失败测试计入全绿集。 |

隔离脚本负责 schema、guard 和 Broker 编排，测试归属各服务，用现有依赖。没有新增跨生产模块依赖或 Maven 环。 [后续测试设计](design-01-phase-4.1-merchant-pilot-hardening.md#9-下游测试资产与完整监听器验证)

## 6. 人工 Review 决策

专项设计增补六条约束。R01-P41-01 由本次实库回归关闭；R01-P41-02 要求可审计且复用 READY CAS 的恢复入口；R01-P41-03 禁止 UNKNOWN 通过超时自动重置；R01-P41-04 明确构造器、存储、SDK converter、新旧消费端及严格/兼容模式；R01-P41-05 台账保留覆盖最大重放窗口且不提前增加自动删除；R01-P41-06 实际需要锁等待时使用与候选 07 同样的真实连接对证据。后五项只更新设计。 [补充决策](design-01-phase-4.1-merchant-pilot-hardening.md#phase-41b-人工-review-约束)

## 7. 测试执行与数量口径

真实绿灯批准用例的资料 UPDATE 连接 208、审核事务连接 209、观察连接 210/211/213，见 `final-broker.log:400–408`。观察状态连续为 1，审批记录和 Outbox 始终各 1。驳回与关停见 414–446 行，legacy NULL 更新时间见 451 行。新类实际 8 项（4 个竞争、2 个正常状态、1 个历史时间 NULL、1 个缺失/删除），均为独立实库 IT。测试脚本中的 Broker 资源仅用于隔离，与订单 MySQL 容器分开。

| 验收范围 | 测试类与方法 |
| --- | --- |
| 名称查重、原请求契约 | 保留并校准 `MerchantServiceImplTest.QueryTests.shouldRejectUpdateWhenNameAlreadyBelongsToAnotherMerchant` 针对新 Mapper 更新入口的否定断言，保留 `shouldUpdateMerchantProfileFields`。`AdminMerchantControllerTest.merchantAdminShouldBeForbiddenFromOtherMerchantUpdate` 验证商家不可更新他店；审批状态机保留已有 `shouldRejectNonPending`、`shouldRejectConcurrentAuditWhenPendingStatusWasAlreadyChanged` 和 `shouldCloseOperatingMerchantOnce`。 |
| 资料字段与实库并发 | 新 `MerchantProfileUpdateIT.profileUpdateCannotOverwriteCommittedAudit` 四组、`profileKeepsOriginalTimestampAndNullSemantics` 两组、`profilePreservesTimestampFillForLegacyNull`、`missingAndLogicallyDeletedMerchantsKeepOriginalError`。 |
| 审批回滚与两个冻结消息 | 保留 `MerchantOutboxBaselineIT.originalAuditAndOutboxAreAtomicOnCommitAndRollback`、`oldPublisherEmitsTheStoredMerchantAuditContractsToARealBroker`，以及 `MerchantOutboxRelayIT.realRelayDeliversBothAuditEventsUsingTheFrozenLegacyWire`。 |
| 新旧装配和投递保护 | 保留 `MerchantOutboxSchedulingTest.actuallyRegistersAtMostOnePublisherTask` 及缺 Template/Registry 的装配测试；`MerchantOutboxRelayIT` 的真实超时恢复、毒消息、状态更新故障和过期重发、双实例竞争、旧→新→旧演练均执行。 |

基线和最终正式命令相同，另用 Merchant pilot 脚本提供其库及 Broker。红灯命令只选择新 IT 类，执行当时生产代码未修改。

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
scripts/test-merchant-outbox-pilot.sh -- mvn -B -ntp -pl ecommerce-merchant -am \
  -Dtest=MerchantOutboxBaselineIT,MerchantOutboxRelayIT,MerchantOutboxSchedulingTest,MerchantOutboxPublisherTest \
  -Dsurefire.failIfNoSpecifiedTests=false test # 基线
scripts/test-merchant-outbox-pilot.sh -- mvn -B -ntp -pl ecommerce-merchant -am \
  -Dtest=MerchantProfileUpdateIT -Dsurefire.failIfNoSpecifiedTests=false test # 红灯
scripts/test-merchant-outbox-pilot.sh -- mvn -B -ntp -pl ecommerce-merchant -am \
  -Dtest=MerchantProfileUpdateIT,MerchantOutboxBaselineIT,MerchantOutboxRelayIT,MerchantOutboxSchedulingTest,MerchantOutboxPublisherTest \
  -Dsurefire.failIfNoSpecifiedTests=false test # 正式专项
```

| 范围 | 修改前 | 修复后 | 退出码 |
| --- | ---: | ---: | --- |
| common reactor | 140 | 140 | 0 / 0 |
| Adapter reactor（Adapter 模块） | 186（46） | 186（46） | 0 / 0 |
| Merchant reactor（Merchant 模块） | 245（59） | 245（59） | 0 / 0 |
| 订单 reactor（订单模块） | 641（338） | 641（338） | 0 / 0 |
| 网关 reactor（网关模块） | 176（36） | 176（36） | 0 / 0 |
| 全仓 clean test | 1402 | 1402 | 0 / 0 |
| 独立 Merchant 专项 | 37 | 45 | 0 / 0 |
| 分步 package | 成功 | 成功 | 0 / 0 |

两轮正式命令均为零失败、零错误、零跳过。默认 Maven 全仓维持 1402；独立专项新增 8 项，所以由 37 升为 45，其中 29 项复用原定向单测、原 8 项真实 Broker IT 和新 8 项实库资料更新 IT。IT 未列入默认 Surefire 类发现范围。红灯只记为预期失败，不计入绿灯。首次正式执行的单测夹具失配单列，不覆盖原始结果。

订单定向及全仓日志各记录 19 条精确业务锁等待及 1 条无关等待负向。原 39 条 HTTP 路由、36 份 HTTP 黄金样本、9 个 MQ 契约、SENT 拒绝凭证、三个调度任务、无环包图及退役结构由原 338 项订单和对应网关测试验证，保护路径和冻结资产与 HEAD 无差异。

原始证据目录为 `/tmp/ecommerce-outbox-phase41b1.0wYw9B/`。首次正式依赖回归运行时，Mock Mapper 单测未像真实 MyBatis 一样注册实体映射，因 LambdaUpdateWrapper 的列元数据缺失中止于 Merchant。新增 `@BeforeAll` 将实际 MerchantMapper 注册进测试用 MybatisConfiguration，再从头运行正式七步；生产与 Broker IT 代码未因该夹具错误改变。首轮日志保留在 `first-formal-attempt/`。其余原始证据包含 `environment.log`、`baseline-*.log`、`baseline-exit-status`、`baseline-broker-exit-status`、`profile-red.log` 与红灯 JUnit XML、`profile-red-exit-status`、`final-*.log`、`final-exit-status`、`final-broker-exit-status`、`profile-green.xml`、`scope-verification.log` 和含未跟踪文件的 `phase41b1-workspace.diff`。环境为 OpenJDK 21.0.13.1、Maven 4.0.0-rc-7、Docker 29.1.3、MySQL 镜像 26.10.0.1（运行版本 26.10.0）、RocketMQ 项目镜像 5.5.1。未连接真实开发库或生产数据库/Broker。

## 8. 变更范围、回滚和后续门槛

| 文件 | 实际变更 |
| --- | --- |
| `ecommerce-merchant/src/main/java/com/ecommerce/merchant/service/impl/MerchantServiceImpl.java` | 资料更新 SQL 收窄，保留原更新时间策略和返回快照 |
| `ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantPilot.java` | 保持原 guard、MyBatis 及 Broker 装配，提供可选测试拦截器 |
| `ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantProfileUpdateIT.java` | 新增 8 项实库测试及确定性并发 SQL 取证 |
| `ecommerce-merchant/src/test/java/com/ecommerce/merchant/service/impl/MerchantServiceImplTest.java` | 校准现有资料更新/名称冲突测试针对新 Mapper 方法 |
| `docs/design-01-phase-4.1-merchant-pilot-hardening.md` | 新增人工 Review 六项实施约束 |
| `docs/phase-4.1b-1-merchant-pilot-hardening-report.md` | 新增本报告 |

完整工作区补丁包含 6 文件，新增 577 行、删除 4 行（含两个未跟踪文件），见证据目录的 `phase41b1-workspace.diff`。

七个 Publisher（包括 Merchant 旧 Publisher）已比对 SHA-256 与 HEAD，逐字节相同。common、Adapter、四个下游、候选 07 的生产及测试冻结资产、脚本、CI、应用配置、DTO、DDL 与根 POM 均未修改，见 `scope-verification.log`。

无数据库和消息迁移。代码级回滚仅撤回上述独立增量，但会重新暴露并发资料覆盖审批状态的已知风险。若人工决定回滚，保持试点关闭，并由运维安排避免资料更新与审批并行的临时操作约束，确认风险及停启顺序后再发布。不得通过回滚复活 SENT 或删除历史审批及 Outbox。

剩余事项包括 Notification 重复副作用、审批 ID 和历史兼容、局部日志、Topic/ACL、完整下游监听容器、生产时钟和单条时间预算。名称查重仍为查询后写入，DDL 没有名称唯一键，并发同名竞争是原有独立风险，未在本次实验或实现扩展。后续 Phase 4.1B-2 须经人工 Review，明确批准事件字段和版本兼容、历史/严格模式策略、READY/UNKNOWN 恢复、台账迁移与保留期、四个下游测试归属及正式命令。Phase 5 与生产试点仍未批准。

建议后续独立提交信息 `fix(merchant): prevent profile updates from reverting approval state`。
