# Phase 5 三服务隔离联调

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
