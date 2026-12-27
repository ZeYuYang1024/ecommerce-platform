# 候选 01 · Phase 4.1 本地关闭审查

**原定本地开发验收通过，关闭。** 人工 Review 对 B-4 报告级验收评分 98/100。Phase 4 生产发布未完成，生产试点及 Phase 5 均未授权。本轮仅静态复核仓库与历史隔离证据，未启动服务、执行 SQL 或连接外部环境。

## 1. B-4 独立归档

写前快照：任务分支 `docs/phase-4.1-local-closure` 与本次独立工作树 `orch/t-0795d09d/dev-7d900378` 均为 `b5407c9`，主工作树 `master` 为 `970f3ea`。三处索引、工作区及未跟踪清单均为空。两版仅本文、专项设计和 Runbook 有差异。保留任务版分组 SQL 和四组证据矩阵，补入 master 的日志定位与历史标注。

共同祖先为 B-4 `c05aed315a4d241c60b81b2b5d135b23b0834d99`。提交 `test(outbox): verify merchant pilot end-to-end reliability` 唯一父为 B-3 `7df0150390153afd60d0d4669bd42062412ae59c`，其父 B-2 a9ebf26。B-3 独立 19 文件 +914/-42，B-4 16 文件 +1671/-84，两段 diff --check 通过。后者与原 phase41b4-workspace.diff 的稳定 patch-id 同为 `35223fedc10a4b2d710dd5bf683ddf2b5d876f2c`。

归档补丁与提交按文件分段比对，16 份内容逐字节一致，文件排列顺序有差异。全差异按目录核对（Java 仅 src/test）如下。

|目录|文件|
|---|---|
|docs|专项设计、B-4 报告、merchant-pilot-b4-runbook.md|
|Merchant|MerchantListenerSourceIT、MerchantOutboxLogSafetyIT、MerchantOutboxRelayIT、MerchantPilot|
|Notification|ApprovalListenerProbe、MerchantApprovalBrokerIT、MerchantApprovalListenerIT、NotificationPilot|
|Auth、Product、Seckill|MerchantApprovedListenerIT、两个各自模块的 MerchantClosedListenerIT|
|scripts|test-merchant-outbox-pilot.sh、test-merchant-pilot-listeners.sh|

无生产源码、POM、DDL、配置、依赖或 CI 差异。以下路径相对 `/tmp/ecommerce-outbox-b4.LI5U7C/`，核对退出文件、日志和 Surefire XML，未重新执行 Maven 或 Broker。

|原始证据|有效口径（测试均零失败、错误、跳过）|
|---|---|
|baseline/final-exit-status、对应九份日志、formal-test-summary.log|前后 common 140、Adapter 186、Merchant 245、Notification 140、Auth 232、Order 641、Gateway 176（模块 36）、全仓 1402、package 退出 0，reactor 不累加|
|order-xml、final-order-lock-pairs.log、lock-summary.log|Order 模块 338，定向及全仓各 19 精确等待对、1 无关等待负向。候选 07 原 39 路由、36 黄金样本、9 MQ、SENT 拒绝、三调度、七能力、无环与 OrderService 退役保护保持|
|listeners-third.log、listener-round-{2,3}.log、listener-round-{1,2,3}-xml|三轮各五类各一项，新增独立 IT 5 项，不并入 1402|
|legacy-joint-xml、offset-round-{1,2,3}.xml|联合 7 类 62 项（46+16），旧监听 12→14；保留历史同 Broker 三新组 0→2、2→4、4→6，按 msgId 核新两条|
|product/seckill-isolated.log、downstream-targeted-status|Product 251（模块 111）、Seckill 156（16）。未起夹具的旧尝试各跳过 11，不计|
|legacy-compat.xml、b3-log.xml、b3-log-evidence、b3-topic-delivery.xml、b3-topics.log、final-acceptance-status|旧 reader 2，Merchant 双日志上下文 1，Topic 脚本退出 0，内含复用收发 1，两 Topic SEND_OK 且接收。重复预置及受控拒绝不证明目标 ACL|

保留 first-listener、listeners-first/second 的建组、请求不支持和初始进度失败，以及缺 Python 退出 127。历史 “2 实得 10” 的并发时序未证实。现按队列末端预置并回读，未靠过滤历史消息凑数。

## 2. 阶段关闭状态

[4.1A](design-01-phase-4.1-merchant-pilot-hardening.md) 记录原重复和状态回退。[B-1](phase-4.1b-1-merchant-pilot-hardening-report.md) 89976b5 资料字段限定更新；[B-2](phase-4.1b-2-merchant-pilot-hardening-report.md) 审核记录 ID、双向兼容、台账及故障恢复；[B-3](phase-4.1b-3-merchant-pilot-hardening-report.md) Merchant 局部日志与预置；[B-4](phase-4.1b-4-merchant-pilot-hardening-report.md) 端到端验收均已归档。

Merchant 真实审批与关停经旧→Relay→旧，发送后落库失败，119 秒仍受保护，120 秒可重发，旧 CAS 失败。同一行重发和不同 Outbox 同审批均归并。四个生产监听器经 Spring SDK 自动装配、真实 Broker 与 Hook，RemoteBrokerOffsetStore 回读进度。Auth 保持原属性及撤销绑定，新账号与绑定各一；Product 故障同时回滚商品及搜索 Outbox，恢复后每目标一条 UPSERT；Seckill 目标 2、对照 1，库存回补不增。Notification 首批四次确认、两事件两次调用，同组重启旧事件及 UNKNOWN 不重发，新事件正向通过。兼容历史两次仍写两条旧日志。

## 3. 架构冻结

沿用[主设计](design-01-outbox-relay.md)的公共 Relay、RocketMQ Adapter、TopicRegistry、PayloadReader、OutboxLease、原租约/CAS/退避。冻结 Inventory、Logistics、Merchant、Order、Payment、Product、Warehouse 七个原 Publisher、Merchant 审批状态机与 approvalEventId、候选 07 全部保护资产。Merchant Registry 仅映射 merchant-approved 和 merchant-closed，默认旧 Publisher，strict=false。Notification 专表唯一键 (source,approval_event_id,purpose)，prepare 建 READY 或 SKIPPED、claim 经 READY CAS 绑定 attemptId 和待发日志、事务外调用、finish 同次完成，三短事务不变。UNKNOWN 不自动重发。

## 4. 历史 Review Findings

|原编号|本地结论与未决边界|
|---|---|
|R01-P4-01|有 ID 重复已防护，缺 ID、渠道不明须业务处置|
|R01-P4-02|Merchant 局部通过，下游和转发未关闭|
|R01-P4-03|双 Topic 本地通过，目标路由与 ACL 未验|
|R01-P4-04|时钟、映射和耗时仍开|
|R01-P4-05|真实监听通过，进程和编排切换未验|
|R01-P4-06|四下游已固化到仓库脚本，临时目录只作证据|
|R01-P41-01|资料回退实库红绿关闭，审批状态机保持|
|R01-P41-02|READY 服务已验，可信调用阻塞|
|R01-P41-03|不明保护已验，渠道对账待签|
|R01-P41-04|构造器、存储、SDK、新旧 reader 和严格拒绝本地通过，切换待批|
|R01-P41-05|无自动清理，最大重放窗口待定|
|R01-P41-06|实库代理、独立连接和请求/阻塞连接对已验；资料陈旧读用 latch 排序，无锁等待要求|

## 5. 下游日志最小治理设计（待批）

证据取首轮各服务 XML 的 system-out。对照 listeners-third.log 行号，Auth 见 400–401，Product 见 567–568，Notification 消费入口见 821，推送见 940、960，转换及异常见 997–1010、1065，身份冲突见 1039。表中类名对应各模块同名 .java 和类 logger，N 为 com.ecommerce.notification，A 为 com.ecommerce.auth。L 为 org.apache.rocketmq.spring.support.DefaultRocketMQListenerContainer（隔离 sdk 源码 2.3.6）。F 表示仅在对应服务的 src/main/resources/logback-spring.xml 和拟增本地 ListenerLogFilter.java 注册精确事件过滤。每行同步扩展对应 ListenerIT 或 Notification 的 MerchantApprovalNotificationIT。

|来源与实证|数据分类及当前输出|预计文件与最小措施|保留诊断|红灯 → 绿灯|其他入口影响／回滚风险|
|---|---|---|---|---|---|
|N 的 L:601 INFO 实测 B4_STRICT_INVALID、B4_POISON_SYNTHETIC|原始 JSON、业务 ID，convert failed 的 str、msgType|N F 拒原事件，固定转换码替代|允许的 DTO 类型、失败计数|非法 ID 和残 JSON 原文命中→两标记零、仍重投|同服务其他 DTO 失去正文样本／回退复泄|
|L:478 WARN 实测 failedMessage=GenericMessage 含 payload；502 顺序分支静态|异常链、headers、SQL 风险，msgId/topic/reconsumeTimes 加 Throwable|四服务 F 去原参数及异常链，独立安全 logger|白名单 Topic、次数、失败类、受限关联号|转换及业务嵌套异常注标→无堆栈正文，确认结果不变|同容器其他订阅诊断缩减／回退恢复 cause|
|N.channel.AppPushChannel 实测 B4_AFTER_POISON|TO:null、标题和渲染正文含商家标识|AppPushChannel.java 改固定调用记录|APP_PUSH、调用计数|合成欢迎词命中→零且调用一次|所有推送失去内容预览／回退暴露正文|
|N.channel.SmsChannel 静态|TO、标题、内容含潜在手机号|SmsChannel.java 去三字段|SMS、调用计数|模拟号码和正文命中→零且计数保持|全部短信／回退泄号|
|N.channel.EmailChannel 静态|TO、标题、内容含邮箱|EmailChannel.java 去三字段|EMAIL、调用计数|测试邮箱主题命中→零且计数保持|全部邮件／回退暴露地址|
|N.channel.MiniProgramChannel 静态|TO、标题、内容含接收标识|MiniProgramChannel.java 去三字段|MINI_PROGRAM、调用计数|合成收件标识命中→零且计数保持|全部小程序／回退泄标识|
|A.consumer.MerchantApprovedConsumer INFO 实测|MQ merchant-approved 打印商家 ID|Auth MerchantApprovedConsumer.java 删 id 参数|事件类型、接收计数|合成 ID 命中→零，账号绑定不变|仅审批／回退可关联商家|
|Product consumer.MerchantClosedConsumer 无正文 logger，L 实测故障 WARN|原 cause 潜含 SQL 参数|Product F 同上|关停 Topic、重投数|写搜索故障注标→零且原子回滚重投|同服务其他订阅／回退漏 SQL|
|Seckill consumer.MerchantClosedConsumer 无正文 logger，L 静态风险|Mapper 异常可能携带参数，实测仅成功|Seckill F 同上|关停 Topic、错误类别|拟注入 Mapper 异常见标→零且恢复成功|同服务其他订阅／回退漏参数|
|N.consumer.MerchantApprovedConsumer 实测，service.impl.MerchantApprovalNotifications.receive 缺 ID 转 NotificationServiceImpl.send，异常静态|INFO merchantId，旧 ERROR log id 加 e，WARN 模板码|N MerchantApprovedConsumer.java、NotificationServiceImpl.java 去 ID、原异常和任意模板文本|审批类型、缺模板/失败码|旧 wire 和异常注标→零，仍走旧事务|通用 send 诊断变化／回退泄异常|
|N.service.impl.MerchantApprovalNotifications:80、100–174、224，冲突 WARN 实测，人工恢复据源码|event、actor、attempt 可关联审批与人员|MerchantApprovalNotifications.java 将关联字段限于受控审计|固定原因码、状态迁移、计数|冲突与恢复注标→普通日志零标记，独立审计仍能对账|自动与人工入口均需验证／回退重新暴露身份|
|NotificationServiceImpl、MerchantApprovalNotifications、MerchantApprovalTransactions 落库，非独立 logger；UNKNOWN 实测固定码|notification_log.error_msg 旧 e.getMessage()，新旧无渠道拼 type；台账 error_code 已固定|前两类统一无渠道及旧异常固定码，保留第三类映射，不改表|NO_MATCHING_CHANNEL、CHANNEL_NOT_SENT、CHANNEL_OUTCOME_UNKNOWN，受限审计 event/attempt|异常与恶意 type 查两列→仅批准码，状态不变|旧查询展示须评审／回退新增脏值，旧数据仍受限|

沿用 B-3 在格式化前按 logger、模板和参数结构拦截，替代 logger 不回入，未知形态在对应危险事件内只记固定码。无 Topic 的转换事件不猜组。安全输出故障仍拒原文且不改异常传播。逐行在隔离环境先留红灯，再扫 stdout/stderr、文件、客户端及异常链，验证 Appender 故障不改变 ACK、回滚或 CAS，输出无标记、保留正向计数、无关 WARN/ERROR 仍可见，目标另查 Collector、归档、外部配置和权限。业务表正文与受限审计不能转入普通日志。回滚前停切并限制输出，不能靠关闭全部告警兜底。

## 6. DLQ 证据补强

首轮 listener-round-1-xml 中 MerchantApprovalListenerIT，组 notification-b4-a00cd9e8-8ded-4a6d-9ef0-734e63ed0682-merchant-approved。对照测试 174–202 行发送次序、按 body 断言与 notification-listener-evidence.log 的 NOTIFICATION_ACK。下表仅列同轮 msgId 后八位便于定位，原始全值见 XML。四条均以同一回调 ID 观察三次 RECONSUME_LATER，初投 0、重投 1 和 2。重试队列位置不能当作 DLQ 位置。

|类别|主 offset / ID 尾部|两次重试 offset|逐条死信证据|
|---|---|---|---|
|严格缺 ID|11 / 07810007|1、5|缺原 ID 到死信 ID 和队列位置|
|非法 ID|12 / 07820008|2、6|缺原 ID 到死信 ID 和队列位置|
|同审批不同商家|13 / 07830009|3、7|缺原 ID 到死信 ID 和队列位置|
|非法 JSON|14 / 0784000A|4、8|缺原 ID 到死信 ID 和队列位置|

合法对照 15 / 0784000B 首次 CONSUME_SUCCESS，提交 16，证明后续可消费，未证明在死信落地后才成功。三轮主进度均 4→5→7→8→11→16。ApprovalListenerProbe:175–185 对 %DLQ% 加组名的队列 0 仅检查 producer.maxOffset == 4，输出 count=4。可支持隔离死信路径判断，不能推出 min=0、实际保留四条或逐条归属。

|服务及首轮 XML|已见|仍缺|
|---|---|---|
|Notification|上述三轮及另一次回滚重投成功|min、实际可读区间、每条死信关联、保留时间|
|Auth|主 1 首败，重投 1 成功，主提交 4|无耗尽样本，DLQ min/max、区间、逐条关联均缺|
|Product|主 0 首败，重投 1 成功，主提交 4|无耗尽样本，DLQ min/max、区间、逐条关联均缺|
|Seckill|四次成功，主提交 4|无失败重投与耗尽样本，DLQ min/max、区间、逐条关联均缺|

原沙箱已回收。若批准，只在隔离 ListenerIT 和 Probe 补采缺项。新 Broker 记录各组各队列前后 min/max、时间和清理策略；Notification 复用原四类，其他三组若要求耗尽证明，各用一个适用的持续失败合成样本和后续正向对照，不套用 Notification 身份规则。应用消费必须经真实监听、Hook、重投、OffsetStore 和独立库断言。另由只读核查端在 [min,max) 逐位置查可读元数据，不提交 offset、不重放、不直调消费者。核对发送清单与原始 ID 属性、唯一键或受限合成标识，记录组、队列、死信 ID、位置、分类、实际重投数及首末可读时间。缺口、重复、属性缺失或非一一匹配留为未证，不按顺序猜。沙箱两次重投与短延迟不可外推。

## 7. Runbook 只读核查

[规程第 1 节](merchant-pilot-b4-runbook.md) 对照 OutboxStatus、OutboxServiceImpl、MerchantApprovedMessage.setApprovalEventId/requireApprovalEventId、MerchantApprovalTransactions 和 Mapper。原查询缺非法类型、格式、溢出和实际可领取口径。现先保护 TEXT JSON 解析，再分根类型、缺键、null、非字符串、空串、ASCII 正十进制与 Long 上界。状态 0/1/3 到期且未耗尽才候选，2 排除。分开观察活动、到期、耗尽、最老未完成及候选年龄。台账按 source、purpose、字符串 ID 查，左连日志主键，保留缺行和删除信号。历史成功聚合不证明单条发送。Broker 保留与重试须独立取证。

**历史实验（仅据任务版 `b5407c9` 第 7 节转述，未复跑）。** 当时使用断网临时 MySQL 8.4.13，空库加载 docs/init.sql 模板和日志表、2026-05-28-transactional-outbox.sql 与 2026-12-27-merchant-approval-notification.sql。合成数据准备后在 READ ONLY 事务执行全部五条 SELECT（参数用字符串 '1'）。17 条 SENDING 中活动 1、到期 16、耗尽 1、候选 15。非法 JSON、非对象、缺键、null、空串各 1，类型错 4、非规范 4、合法 2（含最大值）、溢出 2。Notification 空表验证列及语法，未模拟目标存量。旧记录称临时容器已移除。该实验不计入 B-4 验收或本轮测试。

## 8. READY 可信执行比较

MerchantApprovalNotifications.recoverReady(event,operator,reason) 类级 NEVER，校验合法 ID、1–80 位限定字符且非 rocketmq、READY_AFTER_ROLLBACK 或 READY_AFTER_PROCESS_STOP。查无事件记录并抛错，非 READY 不发送，竞争沿用原 claim CAS、attemptId 和 finish。格式检查无法证明身份。

|选项|可行条件与结论|
|---|---|
|A 已有可信运维平台一次性命令|若目标确有身份签发、工单授权、隔离启动和独立审计，可优先复用。仓库未证实这些设施|
|B 受控应用启动|经批准增加 Notification 专用一次性启动，禁 Web、监听、调度，最小上下文调用原 Spring 代理后退出。仍需外部身份绑定、隔离验证和凭据边界，裸命令行 operator 不可信|
|C 暂无生产入口|当前采用。保留阻塞，只读告警及工单升级，READY 可能继续积压|

A/B 均须无外层事务地调用原 Spring 代理，拟由两人审核，核对 claimed_by、claim_reason。均须验证单工单单事件、可信操作者、理由、时间、前后状态、attemptId 与独立结果审计。拒绝伪造、越权及审计不可用，竞争/重复执行只容一方调用。中断先查库，未知不重试渠道。无新增 HTTP、Worker 或自建权限模型。

## 9. UNKNOWN 与历史业务决策

需业务、渠道与数据负责人批准以下取舍。

1. 定义调用成功、明确未发、超时的权威凭据、查询期限与升级 SLA。四个渠道仅日志模拟，无真实外部送达证明。旧执行者仍可能调用，数据库 CAS 无法阻止；无证维持 SENDING/UNKNOWN，超时仅告警。只有证明确未进入且旧执行者不能恢复才可另审释放。
2. 已成功只允许同 attemptId 恢复结果持久化。现有 finish 异常后仅同次仍 SENDING 可重试写入，UNKNOWN 无通用恢复入口。明确失败保留 FAILED，补偿另批。
3. 决定缺 ID 隔离、历史成功去向、积压清点和严格模式切点。不猜审批、不自动补发。先扩表、兼容消费者、带 ID 生产者，再处置历史与审批严格切换。
4. 批准最大重放窗口和台账留存、访问及归档责任。窗口延长先验证覆盖，不自动清理。

## 10. 原 18 项生产门槛分类

“本地”列仅列已验证部分，缺项以未验表示。“仓库”列为仍需治理或补证，“业务”列为待批准决定。“—”表示未识别额外项目。阻塞按各自阶段判定，未把观察期当成启动前已完成事项。

|编号及原门槛|本地|仓库|业务|必须依赖目标环境|实际阻塞|
|---|---|---|---|---|---|
|1 通知重复|有 ID 竞争、资料修复|可信 READY 入口选型|历史及未知处置|扩展 DDL、真实模板渠道和恢复权限|试点|
|2 SDK 日志|Merchant 通过，下游红灯|第 5 节|分类与留存|Collector、归档、访问验证|试点|
|3 Topic/ACL|双路由预置收发|—|授权范围|禁自动创建、队列权限、真实 ACL|试点|
|4 消费装配|四真实容器|—|—|镜像、组、订阅、队列分配|试点|
|5 确认重投|第 6 节矩阵|逐条 DLQ 补证|死信处置|实际重试、offset、保留|试点|
|6 时钟|未验目标|—|超限停切规则|各节点 NTP 源、偏差及告警|切换|
|7 JVM/MySQL/JDBC|隔离实库|—|—|固定偏移、会话与连接时区、双实例 DATETIME 秒界 CAS|切换|
|8 单条耗时|未测目标 D|—|故障负载范围|峰值和故障上界|切换|
|9 秒级安全|119/120 秒及旧 CAS|—|余量|测 D、S、截断和回拨|切换|
|10 调度|单调度装配|—|—|有效批 20、延迟 5000 ms、租约 120 s|切换|
|11 发布策略|同 JVM 上下文|—|发布窗口|独立进程及编排先停后启|切换|
|12 旧实例全停|旧上下文关闭|—|—|全实例、活跃任务和在途发送清单|切换|
|13 租约自然到期|隔离时钟|—|—|核最晚到期并等待，禁止重置|切换|
|14 单副本 Relay|唯一调度及注入|—|副本限制|单活、双 Topic、历史恢复|切换|
|15 监控告警|只读 SQL 静态核对|安全诊断|阈值与值守|积压、年龄、批次错误、lag、UNKNOWN 和告警演练|试点|
|16 反向切换|同 JVM 回旧|—|回滚授权|全停新，再启带 ID、CAS 修复旧版，保组和台账|试点|
|17 观察及量化|无生产样本|—|SLA、数量、时长|代表峰值、双 Topic、受控恢复|试点前批标准，放量前验结果|
|18 Phase 5|本地开发关闭|前项治理|单独迁移授权|签署前项和观察结果|Phase 5|

消费者各有独立测试进程，发布器只在同 JVM 换 Spring 上下文并显式触发调度。独立应用进程的退出、接管和反向演练未证；生产编排仍须证明无重叠及自动拉起干扰。D 用单调时钟从领取前至完成 CAS 返回的单条保守上界，含转换、SDK 重试、数据库、暂停。S 取每节点对同一基准的最大误差含不确定度。必须有余量地满足 `D + 2S + 1s < 120s`，本地平均值不能证明安全。

## 11. 目标环境所需信息

请决策方在发布评审前提供部署形态、启动与全停机制、版本和副本清单、可信操作身份来源与审计能力、工单和最小权限边界。还需 Broker 命名空间、拓扑与实际组配置、ACL 证据、重试/清理策略、数据库版本、DDL 与时钟映射、外部日志覆盖及转发链、模板与渠道查询能力、历史库存与最大重放期限、峰值流量和 SLA。只交脱敏证据，不预设 Kubernetes、堡垒机或企业身份平台。

## 12. 建议最小后续范围

人工批准后先按第 5 节逐服务做红绿回归，按第 6 节仅扩隔离证据。取得目标信息后单独决定 READY A/B，未满足继续 C。再申请同构进程演练和目标核验。建议观察至少 72 小时，低流量延长；样本内重复调用、泄漏、未解释缺失或未知均为零，带 ID 样本全量可追溯，恢复满足批准 SLA。仅为拟议标准。

## 13. 本轮明确不实施

仅三份文档。不设 B-5，不改生产 Java、SDK、POM、DDL、配置、CI、公共组件、其他 Publisher、测试或历史无关缺陷。不做全局日志关闭、通用治理平台、状态 SQL 修复、重放、部署、切换或 Git 归档。

## 14. Phase 5 前置条件

**不具备。** 本地验收不能解除第 1–16 项目标阻塞。第 17 项无批准样本及观察记录，第 18 项无独立授权。

## 15. 剩余风险及责任边界

建议下游服务负责人承担日志与回归，Notification 和业务共同核签 READY、未知与历史对账，消息运维提供四组死信、保留和 ACL 证据，数据与安全负责人签署留存和访问，部署负责人证明时钟预算、单活和回退，发布负责人汇总签署。重复调用、敏感标记、意外 DLQ、无法解释的状态或预算越界应立即停切、保留受限证据并升级。责任分配待确认。原始日志包含合成敏感字段，须限制访问。本轮止于人工 Review。
