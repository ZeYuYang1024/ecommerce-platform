# Phase 4 支付退款凭据

## 改动与接入

先在支付主库执行 `docs/sql/migrations/2026-12-27-checkout-payment.sql`。新增三张 InnoDB 表，原表、旧事件字段保持不变。默认 `checkout.v2.enabled=false` 且无令牌、未启用过时沿用旧路径。启用并配置 `checkout.v2.tokens.payment-order-source` 和两枚读取令牌后，支付、人工退款申请、售后和补偿执行前均在事务外查订单 Source，核对单号、买家，V2 仅认 COMMIT，其他来源仅认 CREATED。未知或不匹配中止，MQ 可重试。已接入后关闭准入仍须保留来源令牌、读令牌和订单来源服务。令牌通过部署环境独立注入，禁止写入仓库。

支付行 FOR UPDATE 串行退款，TransactionTemplate 覆盖退款、支付状态、凭据、关联、Outbox。成功按 refund_no 唯一存首份事实和原消息。重用全退时优先找已存 FULL，冲突回滚。请求按来源、请求键、结果区分，失败不进成功流。售后重试用新尝试号，人工按原键幂等，补偿业务失败保存后抛错供重试，技术故障整体回滚。Outbox 被清理后相同人工请求不会再扣款。

|来源|requestKey|refundAttempt|
|---|---|---|
|MANUAL|原 manualRefundKey 即单号加冒号加请求 ID|旧消息 0 在关联中为 null|
|AFTER_SALE|原 outcomeKey，正尝试号为售后 ID 加冒号加尝试号|正数原值，历史 0 对应 null|
|COMPENSATION|订单号|null|

GET `/internal/checkout/v2/refunds` 直连支付服务，唯一 X-Checkout-Token 匹配 `checkout.v2.tokens.order-payment-refund` 或 `checkout.v2.tokens.member-payment-refund`，否则 403。可选 orderNo、cursor、limit，默认 100，最大 500。单条 SQL 按最新成功关联 ID 升序分页，末页 nextCursor 为空。复用同一退款号新增关联后可再次出现，按 refundNo 去重并保留全部关联。自增号分配顺序不保证提交顺序，调用方需重叠增量及周期全扫。

## tests

在仓库根目录执行，测试仅使用一次性回环随机端口数据库。测试会清空该隔离库的五张业务夹具表及启用标记。

```bash
docker run -d --rm --name checkout-payment-a20e609b -p 127.0.0.1::3306 -e MYSQL_ALLOW_EMPTY_PASSWORD=yes -e MYSQL_DATABASE=payment_test mysql:8.4
until docker exec checkout-payment-a20e609b mysql -uroot payment_test -e 'select 1' 2>/dev/null; do sleep 1; done
(sed -n '313,344p' docs/init.sql; cat docs/sql/migrations/{2026-05-28-transactional-outbox,2026-12-27-checkout-payment}.sql) | docker exec -i checkout-payment-a20e609b mysql -uroot payment_test
PAYMENT_TEST_PORT=$(docker port checkout-payment-a20e609b 3306 | cut -d: -f2) mvn -o -pl ecommerce-payment -am test
docker stop checkout-payment-a20e609b
```

|命令|退出码|结果|
|---|---:|---|
|基线 mvn -o -pl ecommerce-payment -am test|0|支付 98 项通过|
|上述初始化及再次执行支付迁移|0|MySQL 8.4.13，REPEATABLE-READ，时区 SYSTEM，五张表可读，迁移可重跑|
|带 PAYMENT_TEST_PORT 的 mvn -o -pl ecommerce-payment -am test -Dtest=RefundLedgerMySqlTest -Dsurefire.failIfNoSpecifiedTests=false|1|优化后新插入校验发现 BigDecimal.equals 对 3 和 3.00 判冲突，改为 compareTo 并保留精度校验|
|带 PAYMENT_TEST_PORT 的 mvn -o -pl ecommerce-payment -am test|0|首轮支付 105 项全部通过，含 7 项实库。common 132 项中 11 项专属 Outbox 库测试跳过，其余通过|

实库使用 Spring 事务代理、DataSourceTransactionManager、真实 MyBatis Plus Mapper 及 OutboxServiceImpl。触发器拒写 Outbox 后退款、凭据、关联均为零，支付状态仍为 1，解除后零元 FULL 成功。两并发相同请求仅一笔退款、一份凭据、一条消息。17 元分 3、4、10 退完，第二笔累计 7，末笔三来源关联，重复补偿不增退款，手动调整 ID 顺序仍命中 FULL，原消息与 Outbox 一致。另测收款后人工先全退、失败转成功、清理消息后幂等、OPEN 与异主拒绝、分页边界、缺失及重复令牌。小样本 EXPLAIN 显示关联排重使用 ix_refund，不能外推生产容量。

## 联调缺口

订单来源和支付快照用替身，鉴权用模拟 Servlet 请求直调控制器。未运行跨 JVM Feign、RocketMQ、网关或 TLS 隔离、订单 finish、会员入账及跨日结算，不能据此放量。历史退款未自动回填，切流前需按原 Outbox 和支付退款流水核对补录，缺原消息或归属不明须隔离。未连接共享服务或部署。

## 返工 P1-4 与 P0-1

启用前重跑本服务迁移。首次创建 checkout_payment_gate 时已有凭据或尝试即置 guarded=1，空库首次启用时由 RefundLedger 构造器持久化，迁移重跑不重置。启用后只通过订单数据库关闸，支付配置必须保持开启且三枚令牌有效、互异。关闭配置、残留令牌、部分表丢失、标记行丢失、已有事实却标记关闭均拒绝启动。旧库完全没有三张表且不配置令牌和开关时仍可启动，因此整库恢复至迁移前且同时丢失配置无法单靠本库识别，恢复时须外部隔离并核对备份位点。

### tests

|命令|退出码|证据|
|---|---:|---|
|按 impl-review.md 第 91–103 行运行 jshell --class-path "$cp" -，cp 取订单 Surefire XML|0|修前打印 matches=false，原键与请求键不是同一字段|
|带 PAYMENT_TEST_PORT 执行 mvn -o -pl ecommerce-payment -am test -Dtest=RefundLedgerMySqlTest -Dsurefire.failIfNoSpecifiedTests=false|1|修前 8 项中 cannotDowngradeAfterActivation 失败，关闭配置没有拒绝启动|
|同上，加入启动检查、真实补偿输出和重放测试|0|10 项通过|
|带 PAYMENT_TEST_PORT 执行 mvn -o -pl ecommerce-payment -am test|0|支付 109 项通过含实库 11 项，common 132 项跳过 11 项，零失败|

实际补偿写入的 Outbox JSON 与分页原文相同。首次 COMPENSATION 原键为 compensation-refund:A，关联请求键为 A，人工、售后及尝试字段为空。标记 SENT 后重放，分页 JSON 往返仍为同一份原凭据，一笔退款、一条关联。另用 HISTORICAL/CREATED 来源验证迟付补偿。保留既有生产者契约，订单与会员需按评审修订各自校验。本次未执行两端真实消费或历史批量回填。
清空隔离库两张凭据表并重建标记表，再跑上述定向 Maven 命令，退出码 0，11 项通过。SELECT guarded FROM checkout_payment_gate 在首次启用前为 0，回归后为 1。
