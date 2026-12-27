# 候选 01 · Phase 4.1 本地关闭与发布准备评审

**本地通过，人工评分 98/100。Phase 4 生产发布仍阻塞，试点与 Phase 5 均未授权。** 本文复核已归档证据，未重新运行集成、连接环境或执行 SQL。

## 1. B-4 独立归档

按任务材料，主工作区起点为干净 master，任务分支为 `docs/closure-review-t-ccee146d`。本次独立工作树实际分支 `orch/t-ccee146d/dev-c08755b5`，写前 git status -sb 仅分支行，索引、工作区、未跟踪均空。HEAD 为 `c05aed315a4d241c60b81b2b5d135b23b0834d99`（test(outbox): verify merchant pilot end-to-end reliability），直接父为独立 B-3 `7df0150390153afd60d0d4669bd42062412ae59c`（fix(outbox): harden merchant pilot logging and topic provisioning）。

证据根 E 为 `/tmp/ecommerce-outbox-b4.LI5U7C/`。父子差异与 E/phase41b4-workspace.diff 的 stable patch-id 均为 `35223fedc10a4b2d710dd5bf683ddf2b5d876f2c`，diff --check 通过，16 文件 +1671/-84。逐文件对应 [B-4 文件表](phase-4.1b-4-merchant-pilot-hardening-report.md#文件回滚及验收结论)：

- MerchantListenerSourceIT、MerchantOutboxLogSafetyIT、MerchantOutboxRelayIT、MerchantPilot 验证源事件、装配和隔离。
- MerchantApprovedListenerIT（Auth）、MerchantClosedListenerIT（Product、Seckill 各一）验证消费。ApprovalListenerProbe、MerchantApprovalBrokerIT、MerchantApprovalListenerIT、NotificationPilot 验证通知监听与历史隔离。以上均为 src/test。
- test-merchant-outbox-pilot.sh、test-merchant-pilot-listeners.sh 两个隔离脚本，专项设计、B-4 报告、Runbook 三篇文档。生产源码、POM、依赖、配置、DDL、CI 均无差异。

|原始证据（相对 E）|核查结果|
|---|---|
|baseline-exit-status、final-exit-status、formal-test-summary.log|前后九步均通过。common 140、adapter 186、merchant 245、notification 140、auth 232、order 641、gateway 176、all 1402、package 成功。按 reactor 计，不能相加，失败/错误/跳过均零|
|listener-round-{1,2,3}-xml、listeners-third-status、final-acceptance-status|三轮各五个独立 IT 各一项，15 份 XML 全绿。第一轮正式结果取修正后记录，保留 first-listener 等早期失败|
|legacy-joint-xml、legacy-compat.xml、offset-round-status 及对应汇总|原联合 62，旧版兼容 2，历史隔离三轮各 1 均通过|
|downstream-targeted-status、product-isolated.log、seckill-isolated.log、formal-test-summary.log|Product 111、Seckill 16 定向与默认均绿。b3-log、b3-topics 各 1 通过，见 b3-log.xml、b3-topic-delivery.xml|
|final-order.log、final-gateway.log、lock-summary.log、B-4 正式验收表|Order 模块 338、Gateway 36。前后 order/all 各 19 精确等待对和 1 无关负例。候选 07 的 39 路由、36 HTTP 样本、9 MQ 契约、SENT 拒绝、三调度、七能力、无环及 OrderService 退役保护保持|

## 2. 阶段关闭状态

[主设计 §8–10](design-01-outbox-relay.md) 的 Merchant 可选迁移在本地完成加固。[专项设计](design-01-phase-4.1-merchant-pilot-hardening.md) 的规划及历史报告中的“待实施”按当时基线阅读。

- [B-1 §3–4](phase-4.1b-1-merchant-pilot-hardening-report.md) 89976b5，实库复现并修复资料更新覆盖审批状态。
- [B-2 §3–6](phase-4.1b-2-merchant-pilot-hardening-report.md) a9ebf26，事件身份、持久幂等、竞争、恢复与兼容完成。
- [B-3 §2–4](phase-4.1b-3-merchant-pilot-hardening-report.md) 完成 Merchant 应用及 shaded Client 日志、两 Topic 幂等预置。
- [B-4 D1–D10](phase-4.1b-4-merchant-pilot-hardening-report.md) 完成真实生产者、Broker、四 SDK 容器及 OffsetStore 验证。Auth 账号和角色绑定、Product 商品与搜索 Outbox 同事务回滚、Seckill 状态和商家隔离、Notification 同事件去重及同组重启正向对照通过。测试从固定起点核对物理 ID，保留历史 2/10 失败，未断言当时线程交错。

## 3. 架构冻结

按主设计 §1–7、专项 §6 及 OutboxServiceImpl.loadPendingBatch/markSending，冻结公共 DefaultOutboxRelay、RocketMQ Adapter、TopicRegistry、PayloadReader、OutboxLease、原租约、CAS 和退避。Inventory、Logistics、Merchant、Order、Payment、Product、Warehouse 七个原 OutboxPublisher 全留，Merchant 默认旧路径，仅映射 merchant-approved / merchant-closed。候选 07 全部保护资产冻结。

保留 Merchant 审批状态机及审批事件 ID，不能用 Outbox 行号代替。MerchantApprovalNotifications 与 MerchantApprovalTransactions 保留专用台账唯一键 (source, approval_event_id, purpose)，三短事务分别准备、READY CAS 领取并绑定 attemptId、按同次尝试完成。渠道调用在事务外。默认兼容，UNKNOWN 不自动重发。

## 4. 历史 Review Findings

|专项 §2 编号|关闭依据及剩余边界|
|---|---|
|R01-P4-01|原重复两次调用见 B-2 §2。带 ID 竞争已收敛，B-4 D5/D7 显示旧无 ID 仍可重复|
|R01-P4-02|B-3 §2 关闭 Merchant 超时泄漏，新增下游风险见 §5|
|R01-P4-03|B-3 §3 补 merchant-closed，目标 ACL 未签|
|R01-P4-04|时钟和耗时仍开放，见 §10 第 6–9 项|
|R01-P4-05|B-4 实际 ACK 和重投补齐直调缺口，部署演练仍缺|
|R01-P4-06|两脚本与五 IT 已入仓，临时探针退出验收依赖|
|R01-P41-01|B-1 §3 旧 SQL 红灯保留，字段白名单绿灯|
|R01-P41-02|B-2 §5 READY 服务已验，可信调用阻塞|
|R01-P41-03|B-4 D10 不明结果保持，权威对账待批|
|R01-P41-04|B-2 §3 双向兼容及 B-4 D7–9 严格拒绝已验，切换未批|
|R01-P41-05|扩展台账保留，重放窗口未签|
|R01-P41-06|B-2 §6 代理、独立连接与竞争证据保留，精确锁对保护见 §1|

## 5. 下游日志最小治理设计（待批）

行号 L 指 E/listeners-third.log。容器指 org.apache.rocketmq.spring.support.DefaultRocketMQListenerContainer（Spring SDK 2.3.6）。文件按模块和类名定位。沿用 B-3 局部方案，拟在各受影响应用 logback-spring.xml 绑定专用过滤器，仅匹配源 logger、级别、模板与参数结构，安全事件走不同 logger，不传 Throwable、原参数或正文。测试捕获应用、独立 Client 文件及异步输出，断言替代诊断仍在、Appender 失败不改变 ACK、回滚或 CAS。未实测项先构造合成红灯。

|项|实际证据|来源|分类|当前输出|局部方案|保留字段|预计文件|红灯 → 绿灯|其他入口影响|回滚风险|
|---|---|---|---|---|---|---|---|---|---|---|
|1 转换|L997、1065|通知容器 INFO 601|载荷、身份|str、msgType|拦 convert failed，丢 str|类型白名单、转换码|Notification 日志配置及局部过滤器|非法 ID、poison 可见 → 标记消失仍失败|同容器其他 DTO 少原文|恢复泄漏|
|2 异常|L998、1010|容器 WARN 478/502|异常链、消息|消费失败附 cause、GenericMessage|按消费失败模板重建，不展开异常|Topic、重投次数、类别、受控消息 ID|同上及 ApprovalListenerProbe 测试|嵌套 marker 可见 → 无栈正文且重投 0/1/2|其他订阅少堆栈，分别回归|cause 再泄漏|
|3 App|L940、960，收件人为 null|AppPushChannel INFO 14|身份、内容|TO、标题、正文含商家号|只记模拟调用|渠道、logId|AppPushChannel.java|合成正文出现 → 只剩调用记录|所有 App 模板失去预览|正文重现|
|4 SMS|源码同构，未见实发|SmsChannel INFO 14|手机号、内容|TO、标题、正文|删除模板参数和目标|SMS、logId|SmsChannel.java|假号码与验证码可见 → 两者不可见|所有短信入口改诊断|号码泄漏|
|5 邮件|仅源码|EmailChannel INFO 14|地址、私信|TO、标题、正文|去地址及主题正文|EMAIL、logId|EmailChannel.java|假邮箱与主题可见 → 均消失|其他邮件模板无预览|地址重现|
|6 小程序|仅源码|MiniProgramChannel INFO 14|用户标识、内容|TO、标题、正文|仅记模拟调用|渠道、logId|MiniProgramChannel.java|假标识与正文可见 → 均消失|所有小程序模板需回归|标识重现|
|7 Auth|L400–401|auth.consumer.MerchantApprovedConsumer INFO 26|内部商家身份|merchantId|去原 ID|Topic、接收阶段|Auth MerchantApprovedConsumer.java|合成号出现 → 消失且绑定仍成功|不改通知服务|恢复身份暴露|
|8 关停|L567–568 Product 故障，Seckill 仅潜在|两 MerchantClosedConsumer 无正文 logger，容器 WARN|异常、业务数据|原 cause|两应用分别按第 2 项过滤|应用、Topic、次数、类别|Product/Seckill 各自日志配置及过滤器|各注入带标记异常 → 无标记仍回滚重投|各自其他订阅需测，通知不变|异常再泄漏|
|9 兼容|D7 两日志，异常风险据源码|notification.consumer.MerchantApprovedConsumer:24、MerchantApprovalNotifications:63、NotificationServiceImpl:45/67|身份、模板、异常|商家号、模板码、原异常|去 ID、模板仅允许枚举、异常换固定码|logId、阶段、失败码|通知 Consumer、NotificationServiceImpl.java|旧消息渠道抛标记 → 无标记且旧语义保持|共享 send 全模板回归|旧异常链复现|
|10 持久化|D10 安全，旧路径源码风险|NotificationServiceImpl:69/76、MerchantApprovalTransactions:113|持久错误|旧 error_msg 写异常消息或拼类型，新 error_code 与日志为固定码|仅收紧旧写入，保留新映射|关联键、状态、CHANNEL_OUTCOME_UNKNOWN|NotificationServiceImpl.java、台账回归测试|旧异常入库 → 两表无标记且 UNKNOWN 不重发|旧查询改按码，历史行仍敏感|旧版本再写明文|

四渠道均为日志模拟，保留调用返回语义，禁止将日志解释为送达。回退前暂停试点并限制旧日志、数据库及转发访问，不能靠全局关闭 WARN/ERROR 解决。

## 6. DLQ 证据边界及补强

E/notification-listener-evidence.log 的严格组与 MerchantApprovalListenerIT:173–183 发送顺序对应。下表 ID 为该组原 id 唯一后缀，完整值见同文件。每行三次均 RECONSUME_LATER，reconsumeTimes 依次 0、1、2。重试 offset 属重试队列。

|分类|原 offset|id 后缀|两次重试 offset|死信实体|
|---|---:|---|---|---|
|缺 ID|11|07810007|1、5|未读|
|非法 ID|12|07820008|2、6|未读|
|身份冲突|13|07830009|3、7|未读|
|非法 JSON|14|0784000A|4、8|未读|

合法 15（0784000B）CONSUME_SUCCESS，提交 16，成功可早于重试完成。ApprovalListenerProbe:175–185 打印 count=4 来自 maxOffset。无 min、实际保留区间及逐条死信属性，不能断言 [0,4) 或四条仍在。

获批后优先对原隔离组只读取各 Broker/队列 min、max、时间及保留策略，在 [min,max) 按物理位置只读查元数据，核对空洞、原 Topic、origin 消息 ID、唯一键、重投次数与上表全 ID 一一对应，身份缺失则记录未证。若已销毁或过期，仅在新隔离组复跑严格四例和合法对照，记录前后边界及关联。管理端不提交进度、不重放，消费断言仍取真实监听器。

## 7. Runbook 只读 SQL 核查

[规程 §1](merchant-pilot-b4-runbook.md) 的缺失查询合并缺键和 JSON null，另计非法 JSON，未覆盖所有非法 ID。按 [Outbox DDL](sql/migrations/2026-05-28-transactional-outbox.sql) 的非空 TEXT、MerchantApprovedMessage.setApprovalEventId/requireApprovalEventId 静态核对。以下为 MySQL 8 只读候选，需隔离数据验证。先确认只读账户、UTC 映射及一致快照。第一步把非法输入替换为安全对象后才提取，第二步分类型，第三步按 ASCII 和等长二进制比较，不把未验证值转整数。

```sql
WITH raw_rows AS (
 SELECT status, JSON_VALID(payload_json) AS ok,
        IF(JSON_VALID(payload_json),payload_json,'{}') AS doc
 FROM ecommerce_merchant.message_outbox WHERE topic='merchant-approved'
), fields AS (
 SELECT status,ok,JSON_TYPE(doc) AS root_type,
        JSON_EXTRACT(doc,'$.approvalEventId') AS v FROM raw_rows
), decoded AS (
 SELECT *,JSON_UNQUOTE(v) AS s FROM fields
), classified AS (
 SELECT status,CASE
 WHEN ok=0 THEN 'bad_json'
 WHEN root_type<>'OBJECT' THEN 'bad_root'
 WHEN v IS NULL THEN 'missing'
 WHEN JSON_TYPE(v)='NULL' THEN 'json_null'
 WHEN JSON_TYPE(v)<>'STRING' THEN 'wrong_type'
 WHEN CHAR_LENGTH(s)=0 THEN 'empty'
 WHEN REGEXP_LIKE(s,'[^0-9]','c') OR LEFT(s,1)='0' THEN 'noncanonical'
 WHEN CHAR_LENGTH(s)>19 OR (CHAR_LENGTH(s)=19 AND
      CAST(s AS BINARY)>CAST('9223372036854775807' AS BINARY)) THEN 'overflow'
 ELSE 'valid_id' END AS category FROM decoded
)
SELECT status,category,COUNT(*) AS n FROM classified GROUP BY status,category;
```

缺键和 null 兼容处理不代表其他非法值可降级。重复 JSON 键在解析中可能被折叠，异常样本另做受限 wire 核验。按 OutboxServiceImpl:65–91，0 PENDING、1 SENDING、3 FAILED 纳入待处理，2 SENT 排除。以下统计限定试点 Topic，实际公共扫描不限制 Topic，最终领取以 CAS 为准。

```sql
SELECT status,COUNT(*) AS pending_total,
 SUM(next_retry_at<=NOW() AND retry_count<max_retry_count) AS eligible,
 SUM(status=1 AND next_retry_at>NOW()) AS active_sending,
 SUM(status=1 AND next_retry_at<=NOW()) AS expired_sending,
 SUM(retry_count>=max_retry_count) AS exhausted,
 TIMESTAMPDIFF(SECOND,MIN(created_at),NOW()) AS oldest_pending_s,
 TIMESTAMPDIFF(SECOND,MIN(CASE WHEN next_retry_at<=NOW()
   AND retry_count<max_retry_count THEN created_at END),NOW()) AS oldest_eligible_s
FROM ecommerce_merchant.message_outbox
WHERE topic IN ('merchant-approved','merchant-closed') AND status IN (0,1,3)
GROUP BY status;
```

到期、耗尽可重叠，不相加。按 [台账 DDL](sql/migrations/2026-12-27-merchant-approval-notification.sql) 沿用规程 Notification 三条查询。固定 merchant.approved / MERCHANT_APPROVED，READY 从 created_at、SENDING/UNKNOWN 从 claimed_at 缺失回落 updated_at 计龄，表示领取以来年龄。按字符串绑定单个 approval_event_id，以 notification_log_id LEFT JOIN notification_log.id，核对 attempt_id、claimed_at、completed_at、error_code、log_status、sent_at，缺关联按状态调查。模板聚合 status=1、deleted=0 仅是历史本地成功总量，不能证明单条发送。

四个实际组分别留 topicRoute、consumerProgress、%RETRY% 与 %DLQ% 的 topicStatus，记录每队列快照时间、最早/最新可读时间、清理策略、重试间隔和上限，按 §6 核保留窗口，不能用 offset 差替代时长。

## 8. READY 可信执行比较

MerchantApprovalNotifications:29、89 起的 recoverReady(event, operator, RecoveryReason) 已有 NEVER，operator 格式不能证明身份。所有可执行方案都须经原 Spring 代理、无外层事务、单事件 READY CAS、新 attemptId，非 READY 不调用渠道。

|方案|可行性与限制|
|---|---|
|A 已有可信平台一次命令|若目标已有身份签发、工单授权及独立审计，可优先复用。仓库无此绑定，不能信任任意命令参数|
|B 受控应用启动|可设计同镜像一次启动，禁监听与调度，核验可信注入、最小数据库与渠道权限、退出及防重复启动。仓库尚无该入口，启动本身不解决鉴权|
|C 暂无生产入口|当前选择。保留只读排查和阻塞，待 §11 信息确认|

拟双人审核单事件、理由和前态，外部留工单、签发人、时间，事后核 claimed_by、claim_reason、attemptId 和结果。中断先查状态。禁止直改状态或 attemptId。

## 9. UNKNOWN 及历史业务决策

依规程 §3–4，业务须批准以下事项：

1. 指定渠道权威凭证、对账责任人、升级 SLA 和副作用容忍度。长期 SENDING 仅告警，旧执行者可能继续调用，先隔离核实退出。已知未调用且无法恢复执行才提交单项释放审批。
2. 确认成功仅按原 attemptId 恢复结果持久化。明确失败保留 FAILED，额外补发单批。无证保留 UNKNOWN 或 SENDING，不能按超时重置、自动重发。
3. 批准无 ID 存量隔离、保留或人工对账及严格模式时点。扩展 DDL → 兼容消费 → 带 ID 生产 → 清点 Outbox、lag、重试、死信和人工重放 → 批准严格 → 再评估 Relay。禁止猜测身份、自动补发历史成功通知。
4. 批准台账访问及覆盖最大端到端重放窗口的留存期，窗口延长先查覆盖，不自动清理。

## 10. 原 18 项生产门槛分类

沿用 B-4 同序。L 本地已验证，R 仓库内仍需治理，B 业务决策待批准，E 必须依赖目标环境，X 实际生产阻塞。L 仅指中列。第 18 项单独限制下一阶段。

|原项|本地证据|分类及未满足条件|
|---|---|---|
|1 通知副作用|B-2 §6、D5/10|L R B E X 可信恢复、DDL、历史、留存与对账|
|2 SDK 日志安全|B-3 §2|L R E X 下游 §5、转发和权限|
|3 Topic 和 ACL|B-3 §3|L E X 目标路由、队列及生产消费权限|
|4 消费者装配|B-4 四容器|L E X 镜像、唯一订阅和实际组|
|5 ACK、重投和 DLQ|D8/9|L R B E X §6 逐条补证、保留及处置|
|6 NTP|仅隔离时钟|E X 基准、最大偏差 S 与告警|
|7 JVM、MySQL、JDBC|Guard UTC|L E X 各节点 DATETIME 秒边界往返|
|8 单条最大耗时 D|仅受控故障|E X 同构故障上界|
|9 租约安全式|秒级 CAS|E X 严格不等式与余量|
|10 调度参数|20 条、5000 ms、120 s|L E X 有效配置和覆盖值|
|11 单活策略|同 JVM 互斥|L E X 独立进程及编排演练|
|12 旧实例全停|上下文顺序关闭|L E X 全实例、旁路调度、在途清点|
|13 自然到期|活动租约拒绝重试|L E X 记录最晚原租约自然到期|
|14 新 Relay 单副本|双 Topic 单调度|L E X 确认单副本及旧状态延续|
|15 监控告警|规程 §5 设计|B E X 平台、阈值、值班和 SLA|
|16 反向切换|新停旧启，SENT 未复活|L E X 目标故障回退演练|
|17 观察及样本|无目标样本|B E X 试点前批标准，放量前验至少 72 小时含高峰，低流量延长|
|18 Phase 5|本地阶段关闭|B E X 试点达标后独立授权，非试点启动条件|

## 11. 目标环境所需信息

请部署方提供实际进程管理方式、镜像及覆盖配置、停止与防重启机制、实例清单、可信身份来源、一次命令能力、工单与审计系统、权限边界。需 DBA 提供版本、DDL、时区、保留及访问策略，MQ 方提供集群命名空间、四组、路由、ACL、重试及清理配置。另需渠道查询能力、日志采集链和访问名单、真实流量分布、高峰、样本与 SLA 批准人。未假设任何编排平台。

按规程 §5 实测各节点相对基准最大误差 S，D 取领取到完成 CAS 的单条保守上界，包含转换、SDK 重试、网络、数据库等待及调度暂停。要求 **D + 2S + 1s < 120s** 且有余量，禁止用本地平均耗时推算。

## 12. 最小后续范围（待审批）

仅建议先补 §5 局部红绿测试和日志收敛、§6 只读死信证据、§7 隔离边界样例。确认目标能力后单审 §8。发布端目前只做同 JVM 两 Spring 上下文顺序切换，四个独立下游测试 JVM 不证明发布进程切换。另验独立发布进程全停再启，再在实际编排演练先全停、等待原租约到期、启单副本及反向切换。回退保留带 ID、安全日志的旧发布路径、原库、台账、Broker 和组。

## 13. 明确不实施

不开 B-5、不重构、不改 Java、SDK、公共层、Publisher、DDL、POM、配置或 CI，不修无关问题。不建通用日志平台、Worker、公开 HTTP 或权限模型。不执行环境操作、重放、数据修复、发布或 Git 写入。

## 14. Phase 5 前置条件

**尚不具备。** 本地关闭只满足开发验收。目标门槛签署、试点显式授权、实际观察达标和独立人工决策仍缺，不能据评分推进。

## 15. 剩余风险及责任边界

建议应用负责人负责泄漏回归与恢复服务，MQ/DBA 负责保留窗口、关联证据及数据权限，运维负责时钟、单活、监控和回退，业务与安全负责人批准历史、未知结果、审计和 SLA。监控最老待处理、耗尽、活动及到期租约、批次失败/丢租约/状态更新错误、四组 lag、重试死信和三态积压。重复调用、敏感标记、异常死信、不明残余或时钟越界即停试点、留证升级。原始日志含合成敏感字段，限制访问。以上责任待确认，停在人工 Review。
