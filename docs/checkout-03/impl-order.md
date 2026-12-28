# 订单侧实施记录

工作基线 cebc179，业务基线 8a66990。旧缺陷 A1–A4 的复现步骤与盘点见 [impl-baseline](impl-baseline.md)。本次保留原断言。未连接共享服务，没有部署、生产迁移或开放灰度。

## 启用和回退

1. 先停旧写、排空事务与重试、核对软删占键和历史资产。按订单库既有迁移顺序完成基础表后，用具备建表权限的账号一次执行 docs/sql/migrations/2026-12-27-checkout-order.sql。脚本从未逻辑删除订单回填 HISTORICAL 和 SECKILL，适合隔离库或停写窗口。大表在线分批迁移、遗留孤儿判定和保留键段 v2_ 的碰撞盘点需另行评审。
2. checkout.v2.enabled 缺省关闭，关闭时沿用原事务和回滚补偿。开启后启用登记、旧写保护、来源反查、履约及恢复。checkout.v2.snapshot-key 须由密钥系统提供 32 随机字节的 base64url，不能在存量快照仍需解密时替换。数据库连接与 JVM 时区保持一致。订单读写及反查必须使用主库。内部接口仅限隔离网络，要求 TLS。按 [契约](impl-contract.md) 配置 checkout.v2.tokens 的 order-member 和 order-coupon 各 prepare、abort、outcome、legacy、seal，另有 order-coupon-quote、order-payment-refund、member-order-source、coupon-order-source、payment-order-source、member-order-outcome、coupon-order-outcome。每条链路独立密钥。
3. 全部桶初始关闭，桶号为正用户 ID 对 100 取余。受控运维调用 CheckoutGate.change(bucket,expectedGeneration,enable,ticket)，按桶分别提交并留痕，不提供公网开关。禁用升代后扫描关闭旧登记、终止 OPEN、全量封口，未决和缺撤销凭据阻止重开。外部仍须核实资产账与工单。首次签发后保持识别协议的二进制和开关，仅用桶闸停新写。checkout.v2.recovery=false 仅用于隔离恢复时禁止本节点后台执行，同时须从外部隔离入口和消息。
4. 公开路径均带 /api/v1 前缀。签发 POST /orders/checkout-attempts 接受 issueNonce 和 request，GET /orders/checkout-attempts/{requestId} 与 POST 同路径 /close 返回相同四字段。原 POST /orders 只有 X-Checkout-Version 为 2 才能启动已签发键。技术未知保留键，原 GET 与 POST 返回 HTTP 和业务码 503。ABORT 不会换代。

## 实现与证据

- 旧路径先登记，再锁路由和调用旧代理。独立连接池持久化可能发写标志，Feign 传递代号和认证。反查用独立线程池与主库读池。失败由扫描锁查主库，可能发写的号永久隔离并调用 seal。仅未发写可更换代号。
- 新路径在 NEVER 入口下用 TransactionTemplate 划分短事务。T1 固化加密快照和 DRIVE。回执、T2 和驱动 T3 核对意图版本与领取代号。T2 同时写订单、明细、创建 Outbox、初始财务目标及任务。T3 为所有需要的资产建立撤销。租约 15 秒，报价不超过 60 秒，登记 15 分钟。扫描按种类分线程，缺行重建，领取使用新 UUID 与递增 epoch。
- 支付、取消和售后调用 MANDATORY 财务写入。退款消息先入库，成功以支付主库凭据为准，按订单分页读取、累计排序、成功号去重并复核集合。另按支付全库游标反查，未映射或凭据不一致的成功号写入 checkout_payment_gap，需持续巡检。会员与券分别确认版本，历史放券位不会被全退覆盖。

## tests

|命令|退出码|结果|
|---|---|---|
|scripts/test-order-phase1-mysql.sh -- mvn -o -B -ntp -pl ecommerce-order -am test|0|恢复中断后复跑基线，订单 342 项全部通过|
|bash ecommerce-order/test-checkout.sh -Dtest=CheckoutV2MySqlTest -Dsurefire.failIfNoSpecifiedTests=false|1 → 0|夹具的 reset、eq 与 Mockito 同名，改用完整限定名。逐批扩到 11 项全部通过|
|bash ecommerce-order/test-checkout.sh|0|首轮新增 6 项时订单 348 项通过，扩至 11 项后 353 项通过，架构和历史样本无改动|
|bash ecommerce-order/test-checkout.sh（最终）|0|含反向扫描未映射成功号隔离，订单 354 项含新增 12 项，common 144 项、inventory 66 项、payment 98 项，共 662 项，失败、错误、跳过均为 0|

脚本复用隔离脚本的回环随机端口和 guard，在临时 Docker MySQL 26.10.0.1 上加载迁移。用实际 Spring 代理、MyBatis、Outbox、MockMvc 和独立观察连接。出站服务用测试替身。覆盖同 nonce、关闭迟到、无协商双 503、内部无令牌拒绝、外层事务拒绝、积分提交及取消、首次 prepare 丢应答后停写和双端空撤、旧写发包标志及封口、创建事件写后回滚及任务删除重建、通知旧版回执、人工先全退、分次退款和纯券零元拒绝。

## 未覆盖

本报告不构成阶段放行。未验证真实跨服务、网关、TLS、RocketMQ、旧线程池饱和、JDBC 提交断连、进程强杀、多节点竞争、跨午夜结算或吞吐上限。旧路由反查仍经过公共 Servlet 连接器，独立线程从异步处理开始。退款反查未实测真实支付分页游标、跨服务重放或积压性能。没有生产密钥轮换、快照治理清理期限或自动差额修复。停写重开所需外部对账与多桶审批需由运维完成。

## 独立审查返工

在同步分支 b857147（订单原提交 563e75c）上先复现，再修复。仅涉及订单端。

- P0-1 沿用支付旧消息，补偿必须同时满足 COMPENSATION、请求键等于单号、原消息键等于 compensation-refund: 加单号、无人工键/售后号/尝试、全退、订单已取消且存在追偿义务。核对当前关联、原消息、买家和金额。沿用支付主库成功记录及同号重放支付号比对。测试用按支付原格式构造的凭据，覆盖迟付及先接纳后库存取消、裸单号拒绝和成功重投。
- P1-1 对 LEGACY 带券单在原取消事务插入 checkout_legacy_cancel。现有 outcome 读取按单号、买家、写入代号和券号联查，不创建 v2 财务任务。只认可真实取消记录，普通售后全退不会生成此凭据。已经 REFUNDED 且缺少历史取消凭据的存量记录仍需单独核查。
- P1-2 登记之前验证 Source，非法券号不占 nonce。旧异常登记由关闭或过期扫描锁内修复。确认 REGISTERED、无 T1 分支摘要、无订单、意图和任务后清除非法券号并记零掩码 ABORT。判定依赖只有 T1 后才可发起分支的协议前提。
- P1-3 任务终结 SQL 复核 owner、epoch、RUNNING、数据库租期和相应水位。驱动失租导致同事务裁决回滚，截止扫描保留独立抢占路径。测试通过 JDBC 写入前在同事务令租约过期，确定性复现校验后到最终 SQL 之间的窗口。
- P1-4 首次启用写入 checkout_activation。配置回退、已知表缺失、桶不全或已受理登记缺意图会阻断启动。恢复时仍须外部隔离并跨库核账。整库退回从未启用的备份时本地标志也会丢失，不能单靠本库证明安全。旧版已迁移库需另行受控补建本次 SQL 末尾新增两表，已启用库核账后恢复真实启用标记，不能重跑整份建表脚本。

### tests

|命令|退出码|结果|
|---|---|---|
|jshell --class-path "$cp" -（按 impl-review.md 的原始探针，cp 来自订单 Surefire XML）|0|修复前打印 matches=false，确认原消息被拒|
|bash ecommerce-order/test-checkout.sh -Dtest=CheckoutV2MySqlTest -Dsurefire.failIfNoSpecifiedTests=false|1|修复前 16 项，3 失败 1 错误。过期回执水位误升 1，非法券登记残留 1 行，启动保护不存在，旧单全退后反查空结果|
|同上（修复后第一轮）|0|18 项通过，含非法存量修复和原前缀补偿全退|
|bash ecommerce-order/test-checkout.sh（最终）|0|隔离 MySQL，订单 363 项全部通过，含专项 21 项。common 144、inventory 66 全通过。payment 105 项中 7 项 RefundLedgerMySqlTest 缺支付专用环境而跳过，所有模块零失败和错误|

未运行真实支付与券服务、MQ 跨进程联调、错位备份恢复、吞吐与长时间积压演练。测试中的旧券释放验证到现有接口返回的 Outcome 字段，未执行券库 B 单复用。启动保护测试直接执行同一检查函数，未启动生产容器。仍禁止据此开启灰度。

## 第二轮复审返工 · 接口、部署和恢复

基线 7e95066。先在独立 Docker MySQL 上加反例，再修改业务代码。三 JVM 脚本在 ecommerce-order/target 下的隔离归档运行，仅将订单源码替换为工作区版本，不修改共享脚本。

### 启动及升级

- 开启 v2 时校验订单实际使用的各项凭据，缺失、格式无效或重复均拒绝启动。会员和券各需 order 发出的 prepare、abort、outcome、seal、legacy，以及发往 order 的 source、outcome。另需 order-coupon-quote、order-payment-refund。最新四服务部署强制要求 payment-order-source，缺失时订单服务拒绝启动。保持 run.py 原属性名。快照密钥须能解码为 32 字节，存在历史快照时另取一份实际解密。此检查依赖单一部署密钥。启动校验不证明远端配置匹配，放量前须在隔离网络逐方向实测认证，尤其封口与撤销，关闸时也必须保留执行器及密钥。
- 仅 docs/init.sql 的旧库缺 client_request_id，默认关闭时先检查列存在性。正式新装按 scripts/test-order-phase1-mysql.sh 的基础迁移顺序执行，必须含 2026-11-28-checkout-operations、订单券、退款、秒杀与 Outbox 迁移，然后一次执行 docs/sql/migrations/2026-12-27-checkout-order.sql。禁止在已装首版的库重放整份 DDL。
- 首版升级只适用于已证明原先从未安装 activation 和 legacy_cancel 的库。先备份、停入口、按桶禁用升代、保持旧执行器排空，核对主单、路由、意图、通知、资产分支及支付退款集合，确认无 REGISTERED、LEGACY_READY 或 OPEN 后停执行器。经审批在同一 MySQL 会话设置 @checkout_ticket 为实际工单号、@checkout_active 为经外部记录证实的历史启用位，再执行 SOURCE ecommerce-order/upgrade-checkout-v1.sql。需建表及存储过程权限。使用遇错即停的批处理客户端，禁止 --force。脚本拒绝无依据的标记，记录审核工单与执行账号。DDL 独立提交，失败后核查表和过程残留再处理，不自动覆盖。已有两表的上一版只需部署新版程序。错位备份不能运行升级脚本来伪造历史。
- 启动时双向核实订单、路由、意图和 outcome，缺失或归属不符拒启。未接入远端主库比对，灾备恢复仍须线下核实所有服务的恢复点。启用后保持 checkout.v2.enabled=true，仅通过桶闸停新写。

### 任务和退款

五类任务分别按 intent_id 记进程内游标，每次只读最多 100 行，扫完回头，重启从头扫描。缺任务时按源记录短事务锁内复核，跳过被锁记录并按唯一键写 VALUES。按类型与单项捕获异常，避免阻断到期裁决。最老 OPEN 超过 60 秒记录告警。T2 依靠意图互斥和订单唯一约束，避免插入前对不存在的订单做间隙锁读，T3 仍锁读核实无单。

人工与售后要求原事件键严格等于 payment-refund:单号:退款号，同时核对来源、请求键、尝试、买家、金额。补偿仍要求 compensation-refund:单号。已落账成功号重放时也核对原消息，避免篡改后被当作有效重放。

### tests

|命令|退出码|实测|
|---|---|---|
|bash ecommerce-order/test-checkout.sh -Dtest=CheckoutV2MySqlTest -Dsurefire.failIfNoSpecifiedTests=false（修复前）|1|25 项中 3 失败、1 错误。缺 abort 令牌和已成单路由仍能启动，人工错键未拒绝，模拟修复死锁中断到期处理|
|bash scripts/checkout-v2/build.sh && python3 -u scripts/checkout-v2/run.py（修复前）|0|MySQL 8.4.13，60 个不同键首轮 49 个 200、11 个 503，订单日志 11 行含 deadlock，最终 70 COMMIT、5 ABORT|
|同上（修复后首轮）|0|60 个不同键首轮全部 200，订单日志无 deadlock，最终 70 COMMIT、5 ABORT，余额 1120|
|bash ecommerce-order/test-upgrade-checkout.sh|0|MySQL 26.10.0.1，已有 LEGACY 时初始化 0 按预期报 SQLSTATE 45000，审核初始化 1 成功，核实审计表|
|bash ecommerce-order/test-checkout.sh -Dtest=CheckoutV2MySqlTest -Dsurefire.failIfNoSpecifiedTests=false（修复后首轮）|0|25 项通过，四个反例转绿|
|bash ecommerce-order/test-checkout.sh（最终）|0|订单 368 项全部通过，含 26 项专项，覆盖 201 条跨页重建与退款原键首次和重放篡改。common 144、inventory 66 全通过。payment 109 项中专库 11 项跳过，合计通过 676，失败和错误为 0|
|bash scripts/checkout-v2/build.sh && python3 -u scripts/checkout-v2/run.py（含快照启动探针）|0|48 次同键首轮 1 个 200、47 个 503，60 个不同键首轮全部 200，订单日志无 deadlock。SIGKILL 重启、提交断线、旧有键及无键通过，最终 70 COMMIT、5 ABORT，余额 1120|

三 JVM 脚本使用真实订单、会员、券服务，支付和商品为中继替身。退款重放原文一致性新增断言由最终订单实库套件覆盖。当前未证明真实支付与订单的认证连通、全部方向令牌探活、MQ、TLS、跨库错位恢复或持续高负载下的追平上限。两次小规模复跑未见死锁不等于无死锁保证。保留灰度关闭。

## 四服务启动令牌返工

基线 31b43b2。按最新审查先从订单 Surefire 报告提取 classpath，在 JShell 调用 CheckoutStartupGuard.credentials。注入各方向独立随机令牌和 32 字节快照密钥，每次仅移除一个令牌。修复前缺 payment-order-source 仍通过，缺 order-member-abort 则拒绝。

已删除三服务中继例外。checkout.v2.enabled=true 时必须配置 checkout.v2.tokens.payment-order-source，沿用现有格式及密钥复用检查。测试夹具新增独立随机令牌。新增 missingPaymentSourceCredentialBlocksRestart 用独立 Spring 环境复制完整夹具，只省略该属性，断言启动失败且根因准确指向该凭据。默认关闭行为不变。

### tests

|命令|退出码|实测|
|---|---|---|
|jshell --class-path "$cp" -（修复前）|0|原版打印 payment-order-source allowed，成功复现缺配放行|
|bash ecommerce-order/test-checkout.sh|0|隔离 MySQL，订单 369 项全部通过，含 27 项收银台专项。common 144、inventory 66 全通过，payment 109 项中 11 项支付专库测试跳过|
|jshell --class-path "$cp" -（修复后）|0|分别移除 payment-order-source 和 order-member-abort，均按对应属性名拒绝|
|bash scripts/checkout-v2/build.sh && python3 -u scripts/checkout-v2/run.py|0|使用 31b43b2 归档加本次订单源码，在 ecommerce-order/target/four-fix 运行未修改的四服务脚本。MySQL 8.4.13，四 JVM 启动及强杀恢复，60 个不同键首轮全部 200，旧单和 v2 支付补偿通过，人工先全退及分次退 3、4、10 元通过，累计恢复 35、82、200，跨日结算复核通过，最终五项 pending 均为 0|

实测使用真实支付 JVM，未接外部支付渠道。缺配验证在 Spring 容器启动阶段完成，不发送支付请求。未验证线上 TLS、网关与持续负载，保持关闸。
