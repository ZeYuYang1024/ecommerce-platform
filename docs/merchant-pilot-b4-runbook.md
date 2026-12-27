# Merchant 试点本地验收、对账与发布门槛

[本地关闭审查](phase-4.1-local-closure-review.md)已区分隔离验收与生产阻塞。部署、对账写入、重放、切换和权限授予均需目标环境授权。仓库默认旧 Publisher，Notification 默认兼容模式。

## 1. 只读快照

使用只读账户，各库分别在一致性只读快照中核查，以 UTC 记录采样时间及目标命名空间。跨库与 Broker 采样存在时间差，不能假定为同一时刻。JDBC、JVM 和 MySQL 的时区映射须先核对。排查凭证只记录事件、状态、内部关联 ID 和时间。正文、标题、收件人、原始异常和历史 `last_error` 限制访问，不导入监控平台。

```sql
-- 在 Merchant 的连接执行
-- 0 PENDING、1 SENDING、2 SENT、3 FAILED。年龄从建行算起。
WITH inventory AS (
  SELECT topic,status,created_at,next_retry_at,
         retry_count >= max_retry_count AS exhausted,
         next_retry_at <= NOW() AND retry_count < max_retry_count AS eligible
  FROM ecommerce_merchant.message_outbox
  WHERE topic IN ('merchant-approved','merchant-closed') AND status IN (0,1,3)
)
SELECT topic,status,COUNT(*) AS unfinished,SUM(exhausted) AS exhausted_rows,
       SUM(eligible) AS claimable,
       MAX(TIMESTAMPDIFF(SECOND,created_at,NOW())) AS oldest_unfinished_s,
       MAX(CASE WHEN eligible THEN TIMESTAMPDIFF(SECOND,created_at,NOW()) END) AS oldest_claimable_s,
       SUM(status=1 AND next_retry_at>NOW()) AS active_sending,
       SUM(status=1 AND next_retry_at<=NOW()) AS expired_sending,
       MIN(CASE WHEN status=1 THEN next_retry_at END) AS first_end,
       MAX(CASE WHEN status=1 THEN next_retry_at END) AS last_end
FROM inventory GROUP BY topic,status;

WITH documents AS (
  SELECT status,created_at,CASE WHEN JSON_VALID(payload_json)=1 THEN payload_json END AS doc
  FROM ecommerce_merchant.message_outbox WHERE topic='merchant-approved'
), tokens AS (
  SELECT *,JSON_EXTRACT(doc,'$.approvalEventId') AS token FROM documents
), decoded AS (
  SELECT *,JSON_UNQUOTE(token) AS v FROM tokens
), classified AS (
  SELECT status,created_at,CASE
    WHEN doc IS NULL THEN 'invalid_json'
    WHEN JSON_TYPE(doc)<>'OBJECT' THEN 'invalid_root'
    WHEN token IS NULL THEN 'missing'
    WHEN JSON_TYPE(token)='NULL' THEN 'json_null'
    WHEN JSON_TYPE(token)<>'STRING' THEN 'wrong_type'
    WHEN CHAR_LENGTH(v)=0 THEN 'empty'
    WHEN REGEXP_LIKE(v,'[^0-9]','c') OR LEFT(v,1)='0' THEN 'noncanonical'
    WHEN CHAR_LENGTH(v)>19 OR (CHAR_LENGTH(v)=19 AND
         CAST(v AS BINARY)>CAST('9223372036854775807' AS BINARY)) THEN 'overflow'
    ELSE 'valid_id' END AS category
  FROM decoded
)
SELECT status,category,COUNT(*) AS row_count_in_category,MIN(created_at) AS oldest_created_at
FROM classified GROUP BY status,category;
```

按应用同一时区的秒级 NOW() 近似扫描时刻。到期含等号，耗尽与活动/到期分类可重叠，不能相加。按组取最大年龄，无候选时年龄为空。快照只计两 Topic，实际 OutboxServiceImpl 按全表 ID 排序限批并复核原重试数、时间和状态 CAS。合法 ID 只表示格式通过，重复 JSON 键、审核真实性及身份冲突另核。缺键与 JSON null 在 DTO 都为 null，兼容走旧入口，严格拒绝。其他非法值不可降级为历史。

```sql
-- 在 Notification 的连接执行
SELECT status, COUNT(*) AS rows_in_state,
       MAX(TIMESTAMPDIFF(SECOND,
           CASE WHEN status='READY' THEN created_at ELSE COALESCE(claimed_at, updated_at) END,
           NOW())) AS oldest_age_seconds
FROM ecommerce_notification.merchant_approval_notification
WHERE source='merchant.approved' AND purpose='MERCHANT_APPROVED'
  AND status IN ('READY', 'SENDING', 'UNKNOWN')
GROUP BY status;

SELECT n.approval_event_id, n.status, n.attempt_id, n.claimed_at, n.completed_at,
       n.claimed_by, n.claim_reason, n.error_code,
       n.notification_log_id, l.id AS matched_id, l.deleted, l.status AS log_status, l.sent_at
FROM ecommerce_notification.merchant_approval_notification n
LEFT JOIN ecommerce_notification.notification_log l ON n.notification_log_id=l.id
WHERE n.source='merchant.approved' AND n.purpose='MERCHANT_APPROVED'
  AND n.approval_event_id = ?; -- PreparedStatement 参数

SELECT COUNT(*) AS local_success_logs, MIN(l.sent_at) AS first_success, MAX(l.sent_at) AS last_success
FROM ecommerce_notification.notification_log l
JOIN ecommerce_notification.notification_template t ON t.id=l.template_id
WHERE t.template_code='MERCHANT_APPROVED' AND l.status=1 AND l.deleted=0;
```

按字符串绑定审批 ID。READY、SKIPPED 可无日志，SENDING/UNKNOWN 对应 0，SENT 对应 1，FAILED 对应 2。如应有关联却未匹配、日志已逻辑删除或状态不符，须核对同一快照及 attemptId。年龄按创建或领取计算，非 UNKNOWN 驻留时长。最后一条统计可关联当前模板的本地成功日志，混含新旧路径，模板变更可能影响结果。历史记录没有审批事件身份，不能拿它作为某条无 ID 消息补发或抑制的依据。Broker 侧使用获准的只读 `mqadmin topicRoute -n <nameserver> -t <topic>`、`consumerProgress -n <nameserver> -g <group>` 以及 `topicStatus -n <nameserver> -t '%RETRY%<group>'` 和 `'%DLQ%<group>'` 获取进度与队列边界。按实际解析后的四个组分别存档。Topic 最大 offset 是范围证据，和策略告警结合使用，不能直接当作保留区间内精确条数。

分别记录集群、组、Topic、Broker、队列、采样时间和 [minOffset,maxOffset)；核对实际可读首末时间、缺口、过期清理、重试延迟与上限、磁盘压力及保留配置。查询失败或无路由记未知。原 Topic lag 与重试、死信各自核查，禁止推进进度。台账保留至少覆盖从首次处理到最后允许重放的最长窗口（含串联重试、DLQ、Outbox 自助和人工重放），延长前先查覆盖，无上界时不清理。

## 2. READY 执行边界

生产已有 Bean `MerchantApprovalNotifications.recoverReady(eventId, operator, RecoveryReason)`。已有实库测试在真实事务代理上验证 CAS、attemptId、审计字段、只有一个竞争方进入渠道及非 READY 空操作。仓库未发现将可信运维身份绑定到该 Java 调用的现成机制。现有操作者参数校验只检查形式，不能替代鉴权。生产执行仍是阻塞项。

当前不开放生产执行。若确认存在可信平台，待审方案之一是由经过身份认证的操作平台启动 Notification 镜像的一次性受控入口。受控入口只允许当前应用上下文代理以 `NEVER` 传播调用原恢复方法。启动时禁用监听器和调度，权限按 Notification schema、渠道和单个审批工单限制。在任一调用前把工单、唯一事件 ID、可信操作者、理由枚举、前状态及时间记录到操作平台，完成后对照 claimed_by、claim_reason、attemptId、后状态及完成时间。操作者字段必须由平台签发的执行环境注入。两人审核保留查询快照和独立执行记录。方案须审批后才能增加任何生产命令、权限或审计接入。直接更新状态或 attemptId 不构成恢复。

## 3. UNKNOWN 与长期 SENDING

| 渠道权威证据 | 处置流程 |
| --- | --- |
| 已知未调用 | 找到具体 attemptId 的调用前证据，并独立确认旧执行者已退出且不会恢复。保留原状态和工单，提交可证安全释放的单项授权 |
| 已知成功 | 保留渠道带发送时间和请求标识的证据，核对本地 log。若原相同 attemptId 的持久化恢复仍可执行，只恢复结果写入。人工结果写入需单独批准 |
| 已知明确失败 | 保留渠道失败且无副作用证据。本地 FAILED 保留原语义；任何额外补发须另行批准 |
| 无法确认结果 | 保留 SENDING 或 UNKNOWN、attemptId 和原通知行。记录时间、处置人、审批依据，按 SLA 升级 |
| 旧执行者可能仍在运行 | 先隔离并核对对应进程、连接与渠道边界。数据库 CAS 只保护状态写入，不能停止既有执行者继续调用渠道 |

超过阈值只告警，不能把 UNKNOWN 或 SENDING 改回 READY。四个当前渠道是日志实现，测试证据是应用调用和数据库结果。任何生产渠道替换都须独立评估其幂等键、权威结果查询和超时窗口。

## 4. 缺 ID 的历史消息

上线次序为目标扩展 DDL、兼容消费者、保留审批身份的新生产者、完成历史处置、按批准开启严格模式、最后才评估打开 Relay。两个可选开关都保留当前默认值。逐个核对待发送、FAILED、活动及到期 SENDING、原 Broker lag、重试、DLQ、允许的人工重放窗口和本地已成功日志。对已有审批 ID 的消息留存事件台账。缺 ID 的消息进入批准的保留、隔离或人工对账流程，无权威映射就保留不明。禁止按商家 ID、时间或内容指纹猜测审批身份，禁止自动补发历史成功通知。严格模式的隔离 DLQ 演练支持确定该流程，生产保留期、监控和处置权限须另行签署。

## 5. 切换、告警与反向切换

先确认目标平台的全停与防自动拉起机制。若平台支持，可采用 Recreate，或 scale to 0 后部署再 scale up。记录旧实例全停、在途发送和最晚活动租约。等待 120 秒租约的原到期时刻，启动一个新 Relay 副本，确认批次 20、固定延迟 5000 ms，与旧调度在目标环境互斥。验收到期记录恢复、两条 Topic 正常、台账未重置、SENT 未复活。用目标故障演练验证反向切换时先全停新 Relay，清点在途发送并等待原租约自然到期，再启动兼容版本旧 Publisher，保留同一 Broker、消费组、数据库和扩展台账。保留仍携带审批 ID 和安全日志的旧发布器版本。

监控需同时覆盖待发送、FAILED、SENDING 活动与到期、耗尽、最老年龄、批次 `retryableFailed`/`permanentlyFailed`/`leaseLost`/`stateUpdateErrors`、四组消费 lag、重试／DLQ、台账 READY/SENDING/UNKNOWN。出现重复渠道调用、敏感标记、无法解释的状态残余、非预期 DLQ 或时钟越界即停止试点并开工单。告警阈值、样本量及 SLA 由目标业务批准。建议至少 72 小时且含代表性高峰，低流量延长至满足批准样本。未获得流量、权限和监控数据时不填写目标达标值。

目标各节点测量相对基准最大误差 `S`。用同构故障条件下单条消息从领取到完成 CAS 的保守上界 `D`，涵盖转换、SDK 发送和重试、数据库及调度暂停。安全要求保持 `D + 2S + 1s < 120s` 且有余量。局部单元测试闹钟、平均批次耗时和服务器默认超时都不能替代这个量测。
