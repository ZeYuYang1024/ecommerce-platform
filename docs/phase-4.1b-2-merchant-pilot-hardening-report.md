# 候选方案 01 · Phase 4.1B-2 实施报告

本阶段增加稳定的审批事件身份，并使 Notification 对带合法身份的审批事件只授权一次渠道尝试。仓库默认兼容无审批 ID 的历史消息，这些消息仍走旧发送路径。外部渠道结果不明时保留 UNKNOWN 或待核查 SENDING，禁止自动重发。生产试点保持禁止。

## 1. 归档、范围与基线

工作起点为 `master` 的 `89976b565935478cdefb5b0d50f8a678dd94029f`，本地 `origin/master` 与其相同；未查询实时远端。索引与工作区为空，无未跟踪文件。B-1 父提交为 `d557e0b3c28b87c2db684313ff8e4e894efae16a`，独立 6 文件补丁通过 `git diff --check`，与原工作区的稳定 patch-id 同为 `1aff86e5f6012763581a116c31ece8b945e690db`。原始证据中红灯 8 项含 4 项预期失败，绿灯新 8 项通过，原七步与 Merchant 45 项专项退出码均为 0。七个 Publisher、common Relay、Adapter、候选 07 保护路径和原冻结样本与基线逐字节相同。

修改前执行本阶段正式九步基线及原 Merchant 隔离专项，归档原始日志。核对了 [总设计](design-01-outbox-relay.md)、[专项设计](design-01-phase-4.1-merchant-pilot-hardening.md)、[B-1 报告](phase-4.1b-1-merchant-pilot-hardening-report.md)、[Phase 4](phase-4-outbox-relay-report.md)、[Phase 3](phase-3-outbox-relay-report.md)、[候选 07 最终报告](order-deep-modules-final-report.md)、[候选 07 Phase 4.1](phase-4.1-order-deep-modules-closure-report.md) 和 [CONTRIBUTING.md](../CONTRIBUTING.md)。实现只涉及批准的 Merchant 生产身份、Notification 持久化、对应 DDL、隔离测试和文档。

## 2. 原重复发送红灯与旧行为保护

`NotificationLegacyDuplicateProbeIT` 在原生产实现上调用真实 Spring 事务代理和 MyBatis，两次向旧入口提交同一 DTO。原始红灯日志记录 `NOTIFICATION_LEGACY committed=2 channelCalls=2`，期望一条成功记录、一次调用的断言失败，Maven 退出 1。保存原红灯源文件、日志和 JUnit XML。本次正式结果不累计该红灯。保留仓库可重复的历史行为探针，按兼容模式断言实际仍为 2；它不被默认 Surefire 执行，也与正式绿灯分开。新专项另外保护兼容模式和严格模式的切换效果。

原通用 `NotificationService.send` 的模板查询仍为启用且未逻辑删除、按模板编码 `LIMIT 1`、未增加排序。通用发送仍按原顺序选第一个匹配渠道，保留路径内的原有事务、模板/缺模板/禁用、正常成功、无匹配渠道、渠道异常的日志和查询行为。通用入口与新入口共用模板查询和渲染实现。管理端发送和通知历史入口的业务断言在真实 MySQL 执行。额外用归档生产类执行原行为探针，实测成功两条、失败两条，缺/禁模板无发送；归档源和处置证据为 `HistoricalNotificationContractIT.java` 和 `historical-contract.log`，退出 0。项目四个生产渠道仍只是日志实现，本轮替身只证明本地状态与调用次数。

## 3. 事件 ID 与真实转换

审批原状态 CAS 成功后，先按原规则生成并写入 `merchant_audit.id`，审批通过的 Outbox payload 使用该记录 ID 的十进制字符串。商家状态、审核记录、Outbox 保持一个事务。关停、拒绝路径、Topic、消费组、Header 和七个 Publisher 发送算法均不改。 [Merchant 审批事务](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/service/impl/MerchantServiceImpl.java) · [DTO](../ecommerce-common/src/main/java/com/ecommerce/common/dto/MerchantApprovedMessage.java)

| 版本与方向 | 实际处理 |
| --- | --- |
| 原 Java 两参构造 → 新代码 | 保留两参构造，继续编译原调用点，序列化省略空审批身份 |
| 旧两字段 JSON → 新存储 JsonMapper 与真实 RocketMQ converter | 按原字段反序列化，审批 ID 为 null。显式 null 与缺字段在 DTO 内同为 null |
| 三字段 JSON → 新存储与 SDK | 事件值为字符串，规范格式且不超过 `9223372036854775807`；空、前导零、有符号前缀、空白、溢出、数字 JSON token、布尔、对象都被拒绝 |
| 三字段与旧两字段 wire → 旧 Auth / 旧 Notification | 从 Git 归档基线重新编译实际旧生产类，隔离加载旧 DTO 和旧消费者的参数类型，用项目 SDK converter 解码，再调用旧 `onMessage` 验证下游调用。两个真实旧 reader 均接受两种 wire |
| 新 Auth | 新旧 DTO 都按原 merchantId 进入原 Auth 逻辑；本轮 Auth 只改测试 |
| 新 Notification | 兼容模式下缺字段或显式 null 保留旧行为；严格模式拒绝二者。非法非空身份在 DTO 或入口拒绝，永不回退。合法 ID 总进入台账，冲突显式异常，供 SDK 失败流程处置 |

SDK 为 RocketMQ Spring 2.3.6 / Client 5.3.2。生产者 `RocketMQTemplate.syncSend(String,Object)` 通过 Spring Message 与实际 RocketMQ converter 序列化，测试使用相同 converter，未改变全局 Jackson。旧类兼容脚本用固定 `89976b5` 的源码编译旧类，并验证类加载器隔离。 [兼容命令](../scripts/test-merchant-approval-compat.sh) · [契约测试](../ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantApprovalCompatibilityIT.java)

原两份 [审批样本](../ecommerce-merchant/src/test/resources/merchant-outbox-golden/merchant-approved.json) 和 [关停样本](../ecommerce-merchant/src/test/resources/merchant-outbox-golden/merchant-closed.json) 逐字节保留，旧/new 发送路径实测也保留旧审批 wire。新增 [带身份样本](../ecommerce-merchant/src/test/resources/merchant-outbox-golden/merchant-approved-with-event-id.json)，merchantId 在存储中为字符串、wire 为整数，approvalEventId 在两种 JSON 中均为字符串。动态用例将从真实数据库查出的审核 ID 替换进新样本再逐树对比，其中 ID 大于 JavaScript 安全整数上限。旧 Publisher 与新 Relay 实测处理同一条 Outbox 重发和两条 Outbox 表示同一审批时传出同一审批 ID，真实 Broker 的 msgId 各不相同；另以真实 Broker 收到的两个不同 msgId 直接调用 Notification 入口，验证相同审批 ID 只产生一次渠道调用。

## 4. DDL、状态与三个短事务

完整、可执行 DDL 见 [扩展迁移](sql/migrations/2026-12-27-merchant-approval-notification.sql)，与 [新建环境 DDL](init.sql) 同表定义。MySQL 新建表未改动历史通知日志。表的唯一键为 `(source, approval_event_id, purpose)`，均 NOT NULL，固定 source 为 `merchant.approved`、purpose 为 `MERCHANT_APPROVED`。事件 ID 使用无尾空格折叠的二进制排序规则，CHECK 验证正十进制规范及 BIGINT 上界。另对通知日志 ID 设唯一键，并按 status、updated_at 索引非终态。保存商家 ID、模板、渠道、标题/内容/收件目标、日志 ID、attempt ID、领取/完成时间、错误分类、领取者、原因及创建/更新时间。商家 ID 不同却复用同一事件 ID 会返回 `APPROVAL_IDENTITY_CONFLICT`，无新日志或渠道调用。名称、模板等变化对已建记录采用首次快照。

```sql
CREATE TABLE IF NOT EXISTS merchant_approval_notification (
    id                 BIGINT       NOT NULL PRIMARY KEY,
    source             VARCHAR(48)  COLLATE utf8mb4_0900_bin NOT NULL,
    approval_event_id  VARCHAR(19)  COLLATE utf8mb4_0900_bin NOT NULL,
    purpose            VARCHAR(48)  COLLATE utf8mb4_0900_bin NOT NULL,
    merchant_id        BIGINT       NOT NULL,
    status             VARCHAR(12)  NOT NULL,
    template_id        BIGINT       NULL,
    channel_type       VARCHAR(32)  NULL,
    title              VARCHAR(256)         NULL,
    content            TEXT         NULL,
    recipient          VARCHAR(256) NULL,
    notification_log_id BIGINT      NULL,
    attempt_id         BIGINT       NULL,
    claimed_at         DATETIME     NULL,
    completed_at       DATETIME     NULL,
    error_code         VARCHAR(32)  NULL,
    claimed_by         VARCHAR(80)  NULL,
    claim_reason       VARCHAR(48)  NULL,
    created_at         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_approval_notification_event (source, approval_event_id, purpose),
    UNIQUE KEY uk_approval_notification_log (notification_log_id),
    KEY idx_approval_notification_status (status, updated_at),
    CONSTRAINT chk_approval_notification_id CHECK (
        REGEXP_LIKE(approval_event_id, '^[1-9][0-9]{0,18}$', 'c')
        AND (CHAR_LENGTH(approval_event_id) < 19 OR approval_event_id <= '9223372036854775807')
    ),
    CONSTRAINT chk_approval_notification_status CHECK (
        status IN ('READY','SENDING','SENT','FAILED','UNKNOWN','SKIPPED')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Merchant approval notification idempotency ledger';
```

```text
SDK/测试入口 → MerchantApprovalNotifications (NEVER)
             → 代理 prepare (REQUIRES_NEW) → READY 或 SKIPPED
             → 代理 claim   (REQUIRES_NEW) → SENDING + 待发送日志
             → 原匹配渠道                    → 事务外
             → 代理 finish  (REQUIRES_NEW) → SENT / FAILED / UNKNOWN + 日志
```

- **事务一**。按事件唯一键读取或普通 INSERT，不使用 INSERT IGNORE。唯一键冲突退出原事务后，独立读取胜者。有效模板选一条并固定快照。缺/禁模板持久化 SKIPPED，不写通知日志；模板以后开启时同事件仍 SKIPPED。
- **事务二**。按主键和 READY CAS，生成 attemptId，在同一事务写待发送日志。独立连接实际观察到 SENDING、attempt ID 和待发送日志后，测试渠道断言当前线程无数据库事务。CAS 0 行按持久状态确认或报错；领取提交结果不明时只查询实际结果并抛错，SENDING 也不会使当前线程取得安全发送资格。
- **事务三**。相同主键、SENDING、同一 attemptId 的 CAS 和待发送日志更新同一短事务，两条写操作严格检查行数。成功为 SENT/status=1。无匹配渠道保持原失败日志；能证明未发送的渠道异常为 FAILED/status=2。其他渠道异常默认 UNKNOWN，日志保持 pending 并记录安全分类。中断恢复标记并停止执行，不继续调用其他渠道。完成异常后独立读取，若确认仍为同一 SENDING 尝试，最多复试同一结果写入一次；没有第二次调用渠道。UNKNOWN 不回到 READY。

```sql
UPDATE merchant_approval_notification
SET status='SENDING', attempt_id=?, notification_log_id=?,
    claimed_at=CURRENT_TIMESTAMP, claimed_by=?, claim_reason=?
WHERE id=? AND status='READY';

UPDATE merchant_approval_notification
SET status=?, error_code=?, completed_at=CURRENT_TIMESTAMP
WHERE id=? AND status='SENDING' AND attempt_id=?;

UPDATE notification_log SET status=?,error_msg=?,sent_at=?
WHERE deleted=0 AND (id = ? AND status = ?);
```

[短事务实现](../ecommerce-notification/src/main/java/com/ecommerce/notification/service/impl/MerchantApprovalTransactions.java) · [CAS Mapper](../ecommerce-notification/src/main/java/com/ecommerce/notification/mapper/MerchantApprovalNotificationMapper.java) · [调用与恢复](../ecommerce-notification/src/main/java/com/ecommerce/notification/service/impl/MerchantApprovalNotifications.java)

## 5. READY 恢复、UNKNOWN 与历史策略

内部应用入口 `recoverReady(eventId,operator,reason)` 只供同一进程内有权限的可信调用方使用。没有新增 HTTP、外部运维入口、Worker 或定时重试。调用方提供经认证的操作者；实现校验操作者格式与允许的原因枚举，复用同一 READY CAS，使用持久化快照。成功领取的操作者、原因、attempt 和时间持久化，迁移前后状态和拒绝/无操作以安全日志留痕。没有新的渠道权限鉴别或实际部署运维命令。若受控恢复与 MQ 同一时刻到达，实测一方 CAS 1、另一方 CAS 0。

SENDING 超时只用于运维对账。没有抢占、释放进行中的 attempt、UNKNOWN 重发或从 UNKNOWN 自动推断结果的入口。提交不明、SENDING 后线程中止、渠道结果不明按实际状态留存。旧执行线程可继续执行远端调用，数据库 CAS 只能保护本地结果，不能撤销外部副作用。未增加自动清理台账任务，保留至少覆盖经批准的历史重放窗口。默认兼容开关为 `notification.merchant-approval.strict=false`，缺身份的历史消息仍可能重复，未回填或自动补发。

部署顺序需要独立审批：先扩展 DDL，再部署兼容消费者及审查历史积压，再启用写入新身份的生产者，后续人工对账并验证严格模式的实际 SDK 重投/死信，最后才可批准严格启用。回滚 Relay 开关应使用本阶段版本中的原 Publisher，仍携带身份。禁止在继续消费时简单退回忽略台账的 Notification 版本。紧急回退先停相关消费、明确暂缓及对账方案，保留新增表/记录，不回滚 SQL 结构或已执行外部副作用。

## 6. 故障与实库证据矩阵

| 需求号 | 用例与证据 |
| --- | --- |
| 1–3 | 正常及重启后重复，真实 Tx 与快照，独立连接见待发送和已提交状态；双线程唯一键等待按实际请求/阻塞连接对取证 |
| 4–6 | Merchant 真实 Broker 的旧 Publisher、Relay、同一行重发及两行同事件产生不同 msgId；Notification 使用真实 Broker 收到的两个 msgId，经实际 converter 进入原消费者入口后只发一次 |
| 7–10 | 同一商家两个不同审批 ID、不同商家、相同 ID 的不同商家冲突；项目 JsonMapper 和 SDK 非规范与越界输入 |
| 11–14 | 缺/禁用且后来启用、多个有效模板只选一条、无匹配渠道明确失败 |
| 15–18 | 台账 INSERT 回滚、真实提交 READY 后受控中止、READY 恢复和重投精确 CAS 竞争、领取回滚且无待发送日志 |
| 19–20 | 真实 COMMIT 后注入领取结果丢失；SENDING 与待发送日志持久化后，受控中断阻止渠道，陈旧 SENDING 不重发 |
| 21–25 | 明确失败、已有替身副作用后的不明异常、渠道成功后的结果故障、完成 CAS 0、通知日志更新失败引发两行回滚 |
| 26–29 | 同 attempt 原结果重试、完成成功后丢失应答的读回、注入更换 attempt 后旧 ID 更新 0 行、迟到 SENDING 和 UNKNOWN 重投不再次调用渠道 |
| 30–32 | Spring 上下文重启持久去重，缺身份兼容/严格；旧管理端发送、模板状态、无渠道/明确异常、原通知历史查询 |

最终专项的唯一键等待实测 requester 432、blocker 431；READY CAS 竞争实测 requester 513、blocker 511，双方条件更新分别影响 0/1 行。真实旧 Publisher 样本的审核 ID 为 `2136999078431690752`，存储和 wire 均保留完整字符串。两组并发通过实际 JDBC 获取 CONNECTION_ID。独立连接把 InnoDB `REQUESTING_THREAD_ID` 映射到请求连接，用 `BLOCKING_ENGINE_TRANSACTION_ID` 与 `INNODB_TRX` 匹配阻塞连接。原 SQL 和 affected rows 由 StatementHandler 记录，latch 和等待均有界。事务回滚注入发生在实际 SQL 执行后；提交不明是 JDBC 事务管理器真实提交后受控抛错；应用停止是隔离进程内的提交后异常或中断。均未声称是真实网络丢包、进程被杀或第三方送达。

## 7. 测试、归档与结果

原始证据目录 `/tmp/ecommerce-outbox-b2.C1d7Nl/`。包括 `environment.log`、`baseline-*.log` 和退出状态、`notification-red.log`、`notification-red.xml`、`notification-red-source.java`、`compat.log`、`final-specialists.log`、`specialist-xml/`、`final-*.log`、`final-exit-status` 与完整补丁。测试环境采用临时 Docker MySQL 26.10.0.1、项目 RocketMQ Broker 5.5.1、回环地址及随机 guard。隔离账号只新增 Notification schema DML 和连接对查询存储过程的 EXECUTE，未授予业务库或全局读取权限。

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
scripts/test-merchant-outbox-pilot.sh -- mvn -B -ntp -pl ecommerce-merchant,ecommerce-notification -am \
  -Dtest=MerchantProfileUpdateIT,MerchantOutboxBaselineIT,MerchantOutboxRelayIT,MerchantOutboxSchedulingTest,MerchantOutboxPublisherTest,MerchantApprovalNotificationIT,MerchantApprovalBrokerIT \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

| 范围 | 修改前 | 修改后 | 退出码 |
| --- | ---: | ---: | --- |
| common reactor | 140 | 140 | 0 / 0 |
| Adapter reactor | 186（Adapter 46） | 186（Adapter 46） | 0 / 0 |
| Merchant reactor | 245（Merchant 59） | 245（Merchant 59） | 0 / 0 |
| Notification reactor | 140（本模块新 IT 单列） | 140（本模块新 IT 单列） | 0 / 0 |
| Auth reactor | 232 | 232 | 0 / 0 |
| 订单 reactor | 641（订单 338） | 641（订单 338） | 0 / 0 |
| 网关 reactor | 176（网关 36） | 176（网关 36） | 0 / 0 |
| 全仓 clean test | 1402 | 1402 | 0 / 0 |
| 分步 package | 成功 | 成功 | 0 / 0 |
| Merchant 独立专项 | 45 | 46 | 0 / 0 |
| Notification 独立专项 | 本轮新增 | 16 | — / 0 |
| 归档 Auth / Notification 兼容专项 | 本轮新增 | 2 | — / 0 |

正式验收零失败、零错误、零跳过。默认全仓仍为 1402，Merchant 独立 46 项含 29 项原定向单测、8 项原真实 Broker IT、8 项 B-1 资料更新 IT 与 1 项新增两条发送路径和同事件重发 IT。Notification 独立 16 项含 15 项实库状态/故障/并发和 1 项真实 Broker 上游重复送达；合并命令共 62 项。归档兼容 2 项及独立旧行为对照 1 项另计。原缺陷红灯加测一项、预期失败，未计入通过。各选中的新 IT 实际执行且保留 XML。候选 07 在订单定向和全仓分别复现 19 条精确锁等待及 1 条负向等待，338 项订单和 36 项网关保持。39 条路由、36 份 HTTP 黄金样本、9 个订单 MQ 契约、SENT 拒绝凭证、三调度、七项能力、无环包图和旧 OrderService 退役结构继续由原测试保护。

## 8. 变更、剩余风险与下一阶段

| 路径 | 改动 |
| --- | --- |
| `docs/design-01-phase-4.1-merchant-pilot-hardening.md` | 修改 |
| `docs/init.sql` | 修改 |
| `docs/phase-4.1b-2-merchant-pilot-hardening-report.md` | 新增 |
| `docs/sql/migrations/2026-12-27-merchant-approval-notification.sql` | 新增 |
| `ecommerce-auth/src/test/java/com/ecommerce/auth/consumer/MerchantApprovedConsumerTest.java` | 修改 |
| `ecommerce-common/src/main/java/com/ecommerce/common/dto/MerchantApprovedMessage.java` | 修改 |
| `ecommerce-merchant/src/main/java/com/ecommerce/merchant/service/impl/MerchantServiceImpl.java` | 修改 |
| `ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantApprovalCompatibilityIT.java` | 新增 |
| `ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantOutboxBaselineIT.java` | 修改 |
| `ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantOutboxRelayIT.java` | 修改 |
| `ecommerce-merchant/src/test/java/com/ecommerce/merchant/outbox/MerchantPilot.java` | 修改 |
| `ecommerce-merchant/src/test/resources/merchant-outbox-golden/merchant-approved-with-event-id.json` | 新增 |
| `ecommerce-notification/src/main/java/com/ecommerce/notification/channel/NotificationChannel.java` | 修改 |
| `ecommerce-notification/src/main/java/com/ecommerce/notification/consumer/MerchantApprovedConsumer.java` | 修改 |
| `ecommerce-notification/src/main/java/com/ecommerce/notification/entity/MerchantApprovalNotification.java` | 新增 |
| `ecommerce-notification/src/main/java/com/ecommerce/notification/mapper/MerchantApprovalNotificationMapper.java` | 新增 |
| `ecommerce-notification/src/main/java/com/ecommerce/notification/service/impl/MerchantApprovalNotifications.java` | 新增 |
| `ecommerce-notification/src/main/java/com/ecommerce/notification/service/impl/MerchantApprovalTransactions.java` | 新增 |
| `ecommerce-notification/src/main/java/com/ecommerce/notification/service/impl/NotificationServiceImpl.java` | 修改 |
| `ecommerce-notification/src/main/java/com/ecommerce/notification/service/impl/NotificationTemplates.java` | 新增 |
| `ecommerce-notification/src/test/java/com/ecommerce/notification/service/impl/MerchantApprovalBrokerIT.java` | 新增 |
| `ecommerce-notification/src/test/java/com/ecommerce/notification/service/impl/MerchantApprovalNotificationIT.java` | 新增 |
| `ecommerce-notification/src/test/java/com/ecommerce/notification/service/impl/NotificationLegacyDuplicateProbeIT.java` | 新增 |
| `ecommerce-notification/src/test/java/com/ecommerce/notification/service/impl/NotificationPilot.java` | 新增 |
| `ecommerce-notification/src/test/java/com/ecommerce/notification/service/impl/NotificationSqlTrace.java` | 新增 |
| `scripts/test-merchant-approval-compat.sh` | 新增 |
| `scripts/test-merchant-outbox-pilot.sh` | 修改 |

完整补丁统计为 27 文件，新增 2128 行、删除 47 行，含未跟踪文件，归档为 `phase41b2-workspace.diff`。

原七个 Publisher、公共 Relay/Adapter、租约和重试、候选 07 保护源与冻结资产、Topic 初始化、业务开关、CI 和根及模块 POM 保持。未连接真实开发或生产数据库、Broker、外部渠道。

实际 SDK 监听容器、消费确认/offset、重投和 DLQ 仍属 B-4。B-2 只证明隔离库、可控渠道和隔离 Broker 到实际消费者源码入口，R01-P4-01 尚不能视为全面关闭。B-3 须获独立批准后才可治理 SDK 日志和 Topic 初始化。生产开关、真实渠道、缺 ID 历史对账、目标 ACL、租约预算和单活部署验证分别等待评审。本轮未进入 B-3/B-4 或 Phase 5。

建议独立提交信息 `feat(notification): deduplicate merchant approval notifications by event identity`。变更等待人工 Review。
