# Phase 5 四服务联调与历史三服务结果

## 第二次返工 · 1de90ce

本轮新增 V13、V19、V22、V27 与最终待办检查。下文前两轮结果仅为历史证据。脚本依赖本地 ecommerce-local/rocketmq:5.5.1 镜像、Docker 内部网络创建权限、GNU timeout、Python 3.10+ 和原构建环境。每次只运行一个实例。

- V13 单独创建随机命名的 Docker internal 网络，不发布端口。该网络只有一个临时容器，内含 NameServer、broker 和 Java 17 探针。探针只发送一条真实支付 Outbox 的 order-refunded 消息，逐字节校验 broker 返回的载荷，通过标准输入交会员 JVM 实际监听器。等待账本恢复 200 且账户余额回到初值后，第一次返回 RECONSUME_LATER，第二次返回成功。断言 reconsumeTimes 依次为 0、1。此处验证真实 broker 的消费重投。订单通知或扫描也可先落账，不推断是哪条路径先完成。未接生产发布器，未覆盖 SEND_OK 后崩溃、死信或全部主题。
- V22 真实支付 17 元，暂扣 order-paid。通过支付管理 HTTP 请求人工全退，订单仍为 PENDING，实际消费售后退款请求并重复投递成功结果。确认订单到 REFUNDED 后补投迟付，核对消费和恢复各 200、奖励成长及其冲回均 0、券仍绑定。
- V27 接纳支付后发起三次独立人工退款 3、4、10 元，重复交付。累计恢复 35、82、200，奖励与成长累计冲回各 3、7、17。最终核对两端各 3 个成功号、余额复原且不放券。
- V19 使用该笔实库支付和三笔退款，在一次性库将 paid_at 和退款 created_at 分别移至 2025-01-01 23:59:59 与 01-02 00:00:00，调用真实日结 HTTP 各两次。前日支付 1 笔 17 元、退款 0，次日支付 0、退款 3 笔 17 元，重算无翻倍。仅覆盖结算取数和重算，未模拟真实时钟跨日、报价和提交跨午夜或关账后调整。
- 清零检查轮询会员 checkout_wakeup、未完成或版本落后的订单任务、checkout_payment_gap、未完成券 inbox、人工退款键及取消待补偿订单。订单 checkout_inbox 是追加证据，未按未处理队列计数。禁用发布器的历史 Outbox 不计入业务待办。

### tests

|命令|退出码|实测|
|---|---|---|
|bash scripts/checkout-v2/build.sh && FOCUS=1 python3 -u scripts/checkout-v2/run.py（扩展前）|0|复跑原四服务补偿链，旧券归还，v2 恢复 200、奖励及成长各冲回 17|
|FOCUS=1 python3 -u scripts/checkout-v2/run.py（首轮扩展）|1|会员待办 6 → 0。初版检查把已全退的两笔历史补偿标记误计为待办。依据 OrderViews.setCompensationRefundPending 的条件，改查 CANCELLED 且 payment_refund_required，另验两笔实际全退及余额|
|python3 -u scripts/checkout-v2/run.py（最终合跑）|0|四 JVM 强杀恢复、停写重开和两笔补偿回归通过。60 个不同键中 12 次先返回 503，最终全部成单。broker applied 0、1。V22、V27、V19 均通过，五组待办从 6/0/0/0/0 到 0/0/0/0/0|

调试中无网卡容器导致 RocketMQ 本地地址解析失败，改用单独 internal 网络。最初在主题注册前发送报 No route info，后改为显式建业务及重试主题并等待路由。一次 Docker 随机端口冲突退出 125，重新分配后通过。探针在最终合跑前以 build.sh 末行等价命令单独重编。未发现新的业务代码阻塞。V13 未覆盖真实服务订阅配置和重试耗尽，V19 未覆盖所有历史日期回退分支。


## 返工基线与复现

当前开发分支 27d6753 已合入任务分支 e2f7b41。只修改联调工具和本报告，业务修订来自任务分支。以下结果优先于后面的三服务历史记录。

先从 fea5233 导出旧源码并离线构建，将订单可执行包解压后的 BOOT-INF/classes 和 BOOT-INF/lib 下的 jar 作为类路径。按 impl-review.md 第 91–103 行用 jshell 执行探针，退出 0，打印 matches=false。再用旧四服务与新四服务分别实跑。命令在仓库根目录执行，REPRO_OLD 从 Git 提取固定审查提交到脚本下的 .build/old，单独使用该版迁移和 JVM。旧模式的成功表示命中缺陷。

### tests

|命令|退出码|结果|
|---|---|---|
|REPRO_OLD=1 bash scripts/checkout-v2/build.sh && REPRO_OLD=1 python3 -u scripts/checkout-v2/run.py|0|旧版三项反例命中|
|bash scripts/checkout-v2/build.sh|0|构建当前四个 JVM 和 Harness|
|FOCUS=1 python3 -u scripts/checkout-v2/run.py|0|专项初跑，旧支付先到保留待办，取消后放券，v2 全退入账|
|python3 -u scripts/checkout-v2/run.py（首次合跑）|1|测试脚本误查支付库 checkout_branch，MySQL 1146。已限定分支查询为会员和券，仍强杀四个进程|
|python3 -u scripts/checkout-v2/run.py（修正合跑）|0|原故障集 70 COMMIT、5 ABORT、余额 1120。追加旧协议与 v2 两笔支付和补偿后余额均回到 1120。|

合跑四 JVM 全部强杀并恢复。不同键 60 次有 11 次先返回 503，最终全部成单。旧单退款 REF2137302897656991744，券 910 释放。v2 退款 REF2137302923410018304，重复交付后曾读到订单 4 和会员 Conflict 待办，随后实库等到订单 5、两端同一退款号、恢复 200、奖励成长各冲回 17、券 911 可用。未断言全部待办清空。

### 交付顺序与核对依据

四个进程各连独立 schema。支付 /api/v1/payment/pay、订单来源和明细反查、支付成功证据查询均走回环 HTTP 与真实 Feign。Harness 禁用订单及支付的 broker 发布器，脚本从 message_outbox 取原始 payload_json，经标准输入交给指定 JVM 的 Spring 消费者。库存失败由测试构造 status=4 事件。支付补偿请求、支付结果和退款成功消息直接取自服务 Outbox。未启动 RocketMQ，未接外部支付渠道，未验证 broker ACK、传输顺序或 TLS。

- **P0-2** 先把 order-paid 交会员，读 PENDING 和 RESERVED 后才交订单，随后调用会员 reconcile。旧版待办为 0，接纳后仍 RESERVED，余额 2800。新版待办为 1，接纳后 CONSUMED，专项余额 2817，即 3000 减 200 加 17。
- **P1-1** 旧协议订单库存取消，先执行支付全退，订单到 REFUNDED 后才投 coupon-release。旧版券 910 状态仍为 1，新版为 0。未仅凭退款事件直接解券。
- **P0-1** v2 收款后先查消费，再造库存失败。支付原键为 compensation-refund 加冒号和单号，checkout_refund_attempt.request_key 只含单号。旧版退款 REF2137302684556988416 成功 17 元，订单仍为 4，会员消费及恢复为 200 和 0，奖励及成长各 17，冲回均 0。新版专项退款 REF2137302401718292480，重复交付后订单为 5，订单与会员 checkout_refund 均仅有该号，会员消费和恢复各 200，奖励及成长各 17 且各冲回 17。

## 历史三服务联调

基线 6a8087e 没有支付侧 v2 迁移。本轮只验证订单、会员、券，不据此放行。独立 JVM 各自启动实际 Spring Application，使用随机回环端口和真实 Feign。商品固定返回 20 元 SKU，支付查询返回空成功集。禁用 Nacos、RocketMQ 自动配置和订单 Outbox 发布器，保留实际写库和定时恢复。Harness 通过标准输入调用真实 CheckoutGate.change。HTTP 明文只限本机，直接注入测试买家头，未验证公网身份边界。一次性 Docker MySQL 8.4.13 使用 RR、上海时区、tmpfs，同实例分库，测试使用 root，不能代表生产授权隔离。

## tests

在仓库根目录使用 Java 21、Maven 4、本地已缓存依赖、unzip、Docker 和含 requests 的 Python 3。串行执行以下命令。构建复制当前源码至脚本内忽略目录，测试期间不要改动该目录。每轮新建库、随机密钥和端口。日志在 scripts/checkout-v2/.build 下按服务命名，下次运行覆盖。正常退出或断言失败均清理子进程及容器。外部强杀测试驱动后需核实残留资源。

|命令|退出码|观测|
|---|---|---|
|bash scripts/checkout-v2/build.sh|0|离线打包并编译测试启动器，未跑单测|
|python3 -u scripts/checkout-v2/run.py（首轮）|0|68 COMMIT、3 ABORT、余额 1600。停闸确认 00:54:20.463074，此前最后裁决 00:54:20.130995|

## 验收矩阵与边界

下表只记录实际覆盖的子场景。每次 check 等待后台 COMMIT，再按单号查订单、明细、outcome、order-created 各一行，核实金额，17 元样本检查双 HELD，最后同键 POST 两次比单号。负载组单独按签发前缀计数。

|编号|注入与判定|
|---|---|
|V02、V05|wire.py 仅代理订单 JDBC，识别含 order-created 的 Outbox INSERT 后的 COM_QUERY COMMIT。转发前断连接见 HTTP 和业务码 503、OPEN，后台重驱。另一轮读到 MySQL OK 才断开，订单返回双 200、COMMIT。两笔均通过 check。未逐行断连接。|
|V03、V08|会员 prepare 返回后由独立连接读 HELD，延迟 3 秒丢包，约 2 秒双 503，恢复成单。未造孤儿扫描 404。|
|V04、V14|券应答扣在中继，独立连接见双 HELD、OPEN，依次 SIGKILL 订单、券、会员，确认买家连接断开及库连接归零，原库原配置重启三个 JVM。不发买家重试直到定时任务成单。未测双订单实例同时接管。|
|V06、V07、V21、V25|桶 1 代 2 持有登记和在途券 prepare，停闸升至 3，新签发被拒。等登记和 OPEN 均 ABORT、两项 UNDO 均 DONE 且有凭据后放行旧包。重开代 4，原键各重放两次拒绝，新键占券后再投旧 prepare，绑定仍属新单。未测多桶部分失败、跨备份恢复。|
|V15、V18、V23|首单 200 分中只将 80 分配明细置过期，买家取消后双 RELEASED，余额 2920。另一笔取消后复用券，再投旧 prepare 不改新归属。未测支付竞争、取消转全退。|
|V16、V17、V24|同 nonce 重放、并发签发、未协商 POST 与旧 GET 双 503、异主查询拒绝、异参 40010020、关闭重放与迟到提交。未过真实网关和客户端。|
|V20、V10|12 线程同键 48 次 POST，再并发 60 个不同 nonce 的无资产签发及提交。记录响应分布、耗时并等待 60 个 COMMIT。见订单日志 DeadlockLoserDataAccessException，后台有重试负担。小样本不能推断吞吐上限或长积压追平能力。未争最后余额。|
|V27|1900 分加 1 元券实付 0，冻结后余额 1020，取消回到 2920。纯券 20 元返回 40010007、ABORT、零 mask。未执行支付退款。|

未执行 V01 事务探针、V11 多页孤儿、V12 财务乱序、V13 真实 MQ 重投、V19 跨日结算、V22 人工全退。支付接入后仍需验证 V12、V18、V19、V22、V23、V27 的成功凭据及账本，含 3、4、10 元累计恢复和零元 FULL SUCCESS。

## 扩展轮结果与复现

同一命令 python3 -u scripts/checkout-v2/run.py 退出 0。70 COMMIT、5 ABORT，另有旧路径两单，会员余额 1120。停闸确认 05:30:05.070950，之前最后裁决 05:30:04.717547。会员应答超时 2.04 秒。以上为单轮观测，调度先后会影响耗时和响应分布。

- V09 两次报价在中继屏障会合再同时放行，券 909 的两个授权分别返回 503 和 200。最终一个 ABORT、一个 COMMIT，券绑定胜者，净扣 200。未覆盖模板变更。
- V28 删除胜者已确认的 NOTIFY_MEMBER，恢复扫描重建，DONE、有凭据、确认版本等于目标且余额未再变。未验证旧租约写回和多版推进。
- V26 有键及无键旧请求均双 200，独立确认 CREATED 和用户券归属。未杀在旧发包标记前后。
- 同键 48 次耗时 325 ms，1 次 200、47 次 503。不同键 60 次共 835 ms，55 次 200、5 次 503。签发加提交的 p50、p95、最大值分别约 166、186、271 ms。仅反映前台返回，后台追平另行等待。

**主审关注死锁。** 复跑上述脚本，在 scripts/checkout-v2/.build 下执行 grep -nE 'Deadlock|CannotAcquireLockException' order.log member.log。扩展轮 05:30:01 订单 CheckoutRecovery.repair 为 OPEN 执行 INSERT INTO checkout_work ... SELECT ... NOT EXISTS 时死锁，本轮调度任务异常返回。05:30:07 争券时会员 INSERT INTO checkout_branch 初始 REJECTED 行也遇死锁，订单驱动记录 InternalServerError。受时序影响，不保证每次命中。两处都有后续恢复证据，建议复核锁序和持续负载下的扫描饥饿风险。本次没有修改服务实现。
