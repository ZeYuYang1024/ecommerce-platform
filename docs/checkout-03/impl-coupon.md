# 券服务实施与验证

基于 `cebc179` 的共用协议。旧基线中，核销只按券号和可用状态更新，释放只按券号和单号更新，未保留旧尝试的永久封口。旧 HTTP 和 MQ 都能到达这两个操作。历史 23 项测试全部保留，原服务单测补入未迁移库的 JDBC 夹具。

## 上线前置与运行方式

1. 在隔离环境先执行 `docs/init.sql` 和已有商家列迁移 `2026-05-17-merchant-marketing-tenant-columns.sql`，再执行 `docs/sql/migrations/2026-12-27-checkout-coupon.sql`。新表使用 MySQL 8+ 的二进制排序规则，订单号长度随原表为 32。迁移可重跑，不改现有券行。原 DATETIME 按 `checkout.v2.coupon-zone` 解读，默认 Asia/Shanghai。核销时间来自 MySQL UTC_TIMESTAMP，精度与原表一致。无到期日的报价截止设为 UTC 9999 年末，订单侧仍须取本地期限。
2. 默认 `checkout.v2.enabled=false`。切换前排空旧事务和消费者，全量部署兼容版本，在受保护网络配置 TLS 和订单服务发现，也可用 `checkout.v2.order-url` 指定内网服务。按 `checkout.v2.tokens.order-coupon-<op>` 分别注入 quote、prepare、abort、get、outcome、legacy、seal，按 `checkout.v2.tokens.coupon-order-<op>` 配置 source、outcome。仅内网直连，禁止开放内部路径。旧 verify 不写资产，保留原读协议。
3. 启用时持久设置 checkout_coupon_gate.guarded，关闭开关不会自动撤掉屏障。已切换库须维持兼容服务运行，停止新流量由订单侧控制。旧直写由服务层拦截，HTTP 写要求唯一令牌和代号，MQ 先落 checkout_coupon_inbox。旧 READY 反查、FAILED 封口、取消核实均在本地事务外。订单号唯一锁同时检查代号、用户、资源与摘要。旧单 CREATED 使用订单会员快照校验买家及明确取消，已转退款须另有权威取消历史。来源未知、缺证或网络失败持续待查。旧消息遇 v2 不操作资产。
4. 止损时在券主库事务中更新 checkout_coupon_gate 的 id=1 行，将 release_enabled 置 0，待独占写提交后确认。放券事务先持共享锁，已入场者会先完成。恢复前核账。监控 checkout_coupon_inbox 的 PENDING、attempts、next_try，按 checkout_branch 的 state、updated_at 及 resource_id 反查当前归属。旧进程没有这些保护，禁止带写回退。

## 判据与结果

- 真实 Spring 事务代理与 MySQL RR，模板和用户券锁内重算，比较规则、金额及覆盖范围。三线程 A/B/A 竞争只有一个 HELD，同键凭据一致。异键同订单冲突。报价后改门槛、到期、伪造优惠、错主及纯券零元被拒绝。REJECTED 封为 ABORTED 时保留原因。先撤后占不重开。
- 核销后分支写入前触发 SQL 异常，独立连接读到券未绑定且分支数为 0。人为串单后撤销冲突，原 HELD 不变。关闭释放闸时撤销失败。对 COMMIT 后的目标仅按 releaseCoupon 放券，版本与凭据同事务落库。只送取消转全退末版，B 再占后重投 A 末版及低版，B 保持绑定。未取消人工全退保留券。
- READY 写后封口及空封口均阻止迟到 READY。未知消息落待办，可据取消事实恢复。旧同号消息不能释放 v2，旧取消重放不碰 B。验证重复令牌、错误操作、缺代号拒绝。真实 Tomcat 随机回环端口、Druid、Feign 和本地模拟订单 HTTP 实测报价、prepare 与旧 use，未连接共享服务。

## tests

|命令|退出码|结果|
|---|---:|---|
|mvn -o -pl ecommerce-coupon -am test（基线）|0|券 23 项通过|
|mvn -o -pl ecommerce-coupon -am test（初次改后）|1|未给旧单测的 JdbcTemplate 模拟表计数，补未迁移库夹具|
|ecommerce-coupon/test-checkout-mysql.sh（首次）|1|隔离账号因 binlog 无法创建故障注入触发器，仅在一次性容器禁用 binlog 后重跑|
|ecommerce-coupon/test-checkout-mysql.sh（修正后、加 HTTP 后）|0|券分别 29、30 项通过|
|ecommerce-coupon/test-checkout-mysql.sh（最终）|0|券 33 项通过，含 10 项实库测试，无跳过。common 132 项，跳过既有 Outbox 11 项，无失败|

复跑脚本创建独立 mysql:26.10.0.1 容器，随机回环端口、临时凭据、专库账号和随机 guard，退出即销毁。实测服务器 26.10.0，REPEATABLE-READ，time_zone=SYSTEM。先插旧券再重复执行迁移两遍，输出建表结构。Surefire 证据在 ecommerce-coupon/target/surefire-reports，本地构建产物不提交。

## 联调缺口

未接真实订单数据库、RocketMQ、服务发现或 TLS，未演练跨进程崩溃、发布切流和历史孤儿修复。订单侧须保证 abort 凭据仅发给已提交 ABORT，outcome 仅源于 COMMIT。若旧订单已变 REFUNDED 且缺少历史取消凭据，券端无法从退款推断取消，保留待查，需订单侧提供历史取消证明。脚本覆盖服务内回归，不代表全链路验收通过。
