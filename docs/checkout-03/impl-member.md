# 会员分支与财务账本

## 启用与兼容

默认关闭。先执行会员初始化、phase2a、commerce-consistency 与 fulfillment-refund-integrity 的会员部分，再一次性执行 `docs/sql/migrations/2026-12-27-checkout-member.sql`。旧预订的 checkout_key 保持 NULL。先排空旧写和无代号在途调用。仅在内网和 TLS 已隔离、网关无内部路由、全量旧实例升级、订单反查专池可用后设置 `checkout.v2.enabled=true`。停止新增流量应在订单端进行，已有 v2 单仍需保持会员分流开启。停新增只操作订单数据库分桶。会员已启用后，关闭应用开关但保留来源令牌仍运行驱动。移除凭据导致启动失败，严禁删除持久标记。

使用 `checkout.v2.tokens.` 下的 order-member-prepare、order-member-abort、order-member-get、order-member-outcome、order-member-seal、order-member-legacy、member-order-source、member-order-outcome、member-payment-refund。逐操作注入不同随机密钥。默认服务发现 ecommerce-order 和 ecommerce-payment，支持 checkout.v2.order-url、checkout.v2.payment-url。旧预订要求代号、本人、ORDER_DEDUCTION、reserve:{orderNo} 和 READY 对应摘要。开启后旧 confirm、release、refund-compensations 直接拒绝，失败由 seal 处理，生命周期走来源核对后的事件。

## 行为与证据

- 订单财务行串行同单写。分支校验完整身份和分配总量。新预订没有一小时失效时间，兼容扫描额外限定 checkout_key IS NULL。仅对已留代号且反查 FAILED 的旧预订执行封口。404、查不到代号或不匹配均不释放。
- 释放入口共享锁读取 checkout_release_gate。止损时在会员主库提交 `UPDATE checkout_release_gate SET enabled=0 WHERE id=1`，独占锁等已进入的事务结束。确认提交才可视作本库禁放。恢复前按订单权威事实核查待办。
- 三类事件先存 checkout_wakeup。v2 以最新 COMMIT 目标及支付成功全集为准，核对原消息、关联、支付号、累计和全退。缺笔拒绝整版，补齐后同版可重试。checkout_refund 以成功号唯一，落账与水位同事务。唤醒行在提交后删除，中断重放用账本回执去重。支付及本地扫描独立调度，默认间隔 10 秒，游标落库。
- 复查可按 order_no 查 checkout_branch、member_order_finance、checkout_refund、points_reservation，按 reservation_id 查 points_consume_detail，按 source_id 查积分和成长流水。释放失效差额为 RELEASED 预订的 reserved_points 减 released_points。退款沿用 reverseSpend 生成新返还批次。

## tests

|命令|退出码|结果|
|---|---|---|
|mvn -o -pl ecommerce-member -am test（改动前）|0|会员 24 项通过|
|bash ecommerce-member/test-checkout-mysql.sh|0|MySQL 8.4.13，回环随机端口、独立 tmpfs、REPEATABLE READ。会员 25 项通过，common 132 项中跳过 11 项已有 Outbox 集成测试|

真实 Spring 代理、MyBatis 与 JDBC，无测试外层事务。用户 701 初始 3000 分，80 和 2920 两批，预订 200 后 2800。17 元订单成功退 3、4、10 元，累计恢复 35、82、200，奖励和成长各入账 17、冲回 17。零实付人工先全退消费和恢复各 1900。覆盖空撤、异参、拒绝后封口、缺证重试、无积分高版取消、旧代号封口、闸锁、失效明细、重复头拒绝。模拟订单与支付客户端，漏通知后扫描补入成功号 miss，取消后全退恢复一次。特意不给另一单 N 配置来源，扫描记录待核查且继续处理其他订单。
触发器在扣余额后拒绝写 points_consume_detail，断言余额、分支与预订整笔回滚。两个线程各用独立连接同时预订 race，返回相同回执，仅扣 100，撤销后余额复原。

## 验证边界

没有连接共享服务或部署。未实测跨 JVM Feign、RocketMQ、公网隔离、独立反查池饱和、进程崩溃和真实渠道关联键。支付全扫及本地扫描尚未做大数据量压测。从未启用且未配置来源令牌的实例沿用旧路径。此处仅提供会员侧证据，不代表跨服务灰度通过。

## 独立复核返工

基线 02a28d8。先只加 MemberLedgerTest.lifecycle 的复现步骤。原始补偿键 compensation-refund:O，关联键 O，无售后或人工字段。旧支付先读 CREATED/PENDING。已应用的 miss 单删 checkout_refund 再运行 reconcile。检查持久屏障表。修复前 assertAll 的四项预期 1，实际均为 0。P1-4 的前置复现检查标记缺失，配置回退及吞吐单独做修后验证。

- P0-1 会员按原消息区分补偿与普通退款前缀。补偿要求取消、全退、关联单号及无售后字段。已消费 200、已奖励 17 后收到补偿并重投，恢复 200、奖励冲回 17、成长净额 0。把前缀删掉会拒绝。
- P0-2 旧支付在 PENDING 保留待办，已支付重投只计一次。旧预订单独按单号扫 RESERVED，包括 expired_at 为空的单。已付补确认，取消释放，已退款等待支付成功凭据。测试包含无积分早到后接纳、重复、空到期预订和取消。
- P1-3 同版核验全集、逐号归属和原账本流水后才返回首次 Ack，缺行同事务补写，空证据拒绝，余额不变。
- P1-4 已执行第一版迁移的库仅追加执行 SQL 中 Upgrade existing checkout installations 起的部分。checkout_guard.active 首次启用持久化，恢复库禁止重置。成员服务启动检查凭据、释放闸和扫描表，移除令牌或删除闸行的测试均拒绝启动。全新库且无任何迁移及配置无法区分历史全丢，备份恢复需外部核对。保护配置不可随应用开关移除。
- checkout_scan 分 refund、event、branch、legacy、finance 保存游标、累计扫描数和更新时间。支付独立调度器，每轮一页。本地每路最多 100 单，2 秒后不再开始新单，单次 Feign 连接和读超时分别 1 和 2 秒，单单凭据拉取有跨页时间限制。日志记录待办数和最老秒数。隔离实测 201 条 60 秒旧待办，模拟订单 ABORT，连续三轮尝试 100、100、1，剩余 101、1、0，最老 60、61、0 秒。直接调用扫描耗时 811 ms，不含调度间隔，不能作为生产容量。

### tests

|命令|退出码|结果|
|---|---|---|
|bash ecommerce-member/test-checkout-mysql.sh（只加复现）|1|四项复现断言同时失败|
|bash ecommerce-member/test-checkout-mysql.sh（修后及扩充回归）|0|MySQL 8.4.13 RR，会员 25 项全过，common 132 项跳过 11，零失败|
|git diff --cached --check|0|暂存差异无空白错误|

订单和支付使用模拟客户端及支付代码同形消息。未直接运行支付生产者、双 MQ 组、跨 JVM 慢页或双实例灾备演练。测试中的配置回退直接调用启动检查与条件判定。未开启灰度。
