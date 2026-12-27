# 会员分支与财务账本

## 启用与兼容

默认关闭。先执行会员初始化、phase2a、commerce-consistency 与 fulfillment-refund-integrity 的会员部分，再一次性执行 `docs/sql/migrations/2026-12-27-checkout-member.sql`。旧预订的 checkout_key 保持 NULL。先排空旧写和无代号在途调用。仅在内网和 TLS 已隔离、网关无内部路由、全量旧实例升级、订单反查专池可用后设置 `checkout.v2.enabled=true`。停止新增流量应在订单端进行，已有 v2 单仍需保持会员分流开启。直接回退到旧消费者会丢失来源保护。

使用 `checkout.v2.tokens.` 下的 order-member-prepare、order-member-abort、order-member-get、order-member-outcome、order-member-seal、order-member-legacy、member-order-source、member-order-outcome、member-payment-refund。逐操作注入不同随机密钥。默认服务发现 ecommerce-order 和 ecommerce-payment，支持 checkout.v2.order-url、checkout.v2.payment-url。旧预订要求代号、本人、ORDER_DEDUCTION、reserve:{orderNo} 和 READY 对应摘要。开启后旧 confirm、release、refund-compensations 直接拒绝，失败由 seal 处理，生命周期走来源核对后的事件。

## 行为与证据

- 订单财务行串行同单写。分支校验完整身份和分配总量。新预订没有一小时失效时间，兼容扫描额外限定 checkout_key IS NULL。仅对已留代号且反查 FAILED 的旧预订执行封口。404、查不到代号或不匹配均不释放。
- 释放入口共享锁读取 checkout_release_gate。止损时在会员主库提交 `UPDATE checkout_release_gate SET enabled=0 WHERE id=1`，独占锁等已进入的事务结束。确认提交才可视作本库禁放。恢复前按订单权威事实核查待办。
- 三类事件先存 checkout_wakeup。v2 以最新 COMMIT 目标及支付成功全集为准，核对原消息、关联、支付号、累计和全退。缺笔拒绝整版，补齐后同版可重试。checkout_refund 以成功号唯一，落账与水位同事务。唤醒行在提交后删除，中断重放用账本回执去重。每轮重扫支付分页及本地待办、未终结账本与冻结分支，默认间隔 60 秒。
- 复查可按 order_no 查 checkout_branch、member_order_finance、checkout_refund、points_reservation，按 reservation_id 查 points_consume_detail，按 source_id 查积分和成长流水。释放失效差额为 RELEASED 预订的 reserved_points 减 released_points。退款沿用 reverseSpend 生成新返还批次。

## tests

|命令|退出码|结果|
|---|---|---|
|mvn -o -pl ecommerce-member -am test（改动前）|0|会员 24 项通过|
|bash ecommerce-member/test-checkout-mysql.sh|0|MySQL 8.4.13，回环随机端口、独立 tmpfs、REPEATABLE READ。会员 25 项通过，common 132 项中跳过 11 项已有 Outbox 集成测试|

真实 Spring 代理、MyBatis 与 JDBC，无测试外层事务。用户 701 初始 3000 分，80 和 2920 两批，预订 200 后 2800。17 元订单成功退 3、4、10 元，累计恢复 35、82、200，奖励和成长各入账 17、冲回 17。零实付人工先全退消费和恢复各 1900。覆盖空撤、异参、拒绝后封口、缺证重试、无积分高版取消、旧代号封口、闸锁、失效明细、重复头拒绝。模拟订单与支付客户端，漏通知后扫描补入成功号 miss，取消后全退恢复一次。特意不给另一单 N 配置来源，扫描记录待核查且继续处理其他订单。
触发器在扣余额后拒绝写 points_consume_detail，断言余额、分支与预订整笔回滚。两个线程各用独立连接同时预订 race，返回相同回执，仅扣 100，撤销后余额复原。

## 验证边界

没有连接共享服务或部署。未实测跨 JVM Feign、RocketMQ、公网隔离、独立反查池饱和、进程崩溃和真实渠道关联键。支付全扫及本地扫描尚未做大数据量压测。开关关闭沿用旧路径，不能用于已有新单时的回滚。此处仅提供会员侧证据，不代表跨服务灰度通过。
