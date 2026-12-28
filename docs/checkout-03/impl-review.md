# 收银台实现独立复核

> **最新结论见文末 bc2d478 复核。** 原两项 P0 的指定反例已通过定向复核。仍不建议开启灰度。以下首轮结论及矩阵保留作为复现基线。
审查区间为 8a66990..fea5233，含七组开发提交及合并，差异共 80 文件。按 design §2–7、verification §4/8/11 和 impl-contract 核对。**禁止开启灰度**。P0 表示资金或资产事实可持续不一致，P1 表示恢复、兼容或准入阻塞。除 tests 列明的执行结果外，以下时序均为源码推演。只修改报告，未修业务代码。

## 可达反例与修订

### P0-1 补偿全退在支付成功后被两个消费者拒绝（V12、18、23、27）

订单接纳付款后库存失败，OrderLifecycleImpl.applyInventoryCompensation 取消并请求补偿。以 O 为单号，PaymentServiceImpl.compensate:310–316 写入的原消息 idempotencyKey 为 `compensation-refund:O`，RefundLedger.record/page 存取的 COMPENSATION.requestKey 却为 `O`。首次补偿没有人工键或售后号。CheckoutLedger.matches:72–108 的原消息关联检查因此先失败，走不到下方取消校验。会员 CheckoutDriver.apply:163–177 也要求相同的错误等式。独立 Java 探针实测订单拒绝，见 tests。

支付已退，订单 finish 仅存成功 inbox，verifiedRefund 找不到关联，反扫持续报缺口。先落 SPEND 的会员不能恢复抵扣或冲回奖励，退款先到还会阻塞取消通知入账。券有独立通知，可已释放。未接纳迟付同样受影响。重发同一证据无效。

在 common 统一校验原消息和关联，COMPENSATION 要求原键等于固定前缀加单号、请求键等于单号、无人工及售后字段，并逐笔核对买家、金额、支付号、全退及订单追偿义务。兼容已存事件，回扫历史缺口。用真实支付输出直接喂订单及会员，交换取消和成功顺序，断言同一退款号只恢复一次。

### P0-2 灰度期间旧单先收到支付会永久丢确认（V08、11、12、26）

四服务开启、任一旧客户端带积分下单。会员消费 order-paid 早于订单组，会员 CheckoutDriver.route/replay:192–236 查到 LEGACY/CREATED、订单 PENDING，状态不在 1–3，跳过 confirmPayment 后仍删除 wakeup 并正常 ACK。随后订单变 PAID。CheckoutLedger.managed 只给 V2 发目标，会员 reconcile 不含无版本的旧预留，OrphanPointsReservationJob 转 inspectLegacy 又只处理 FAILED。即使 MQ 全部成功，也能留下 RESERVED、无消费和奖励。无积分旧单也漏奖励。

成功支付遇 PENDING 必须保留待办，按接纳、取消、退款凭据终结。按单持久化重试和分页复核 CREATED 旧单，含 NULL 到期预留。双消费组加屏障，先确认会员已读 PENDING 再放订单，断言最终一次消费及奖励，并跑反序和迟付。

### P1-1 新建旧协议订单取消后转全退，券释放无法取证（V13、23、26）

兼容模式新建带券 LEGACY 单，阻断券消费，让库存取消和支付补偿先完成。AfterSaleService.applyResult 将 CANCELLED 改为 REFUNDED。LegacyCoupons.release 仅在当前 CANCELLED 直接放券，其他状态查询 outcome。订单没有为 LEGACY 写 checkout_outcome，查询持续 404，券 inbox 反复重试。此例无需历史脏数据。保留拒绝仅凭 REFUNDED 放券的保护，在发布取消的本地事务为旧单写不可逆取消凭据，按单号、买家、代号、券号反查。补测仅投末版、普通售后全退不放券和 B 再用后重投 A。

### P1-2 签发可持久化无法读取的授权（V16、24、25）

CreateOrderRequest.userCouponId 未限制正数。传 0，CheckoutApi.issue 验证通过，RoutedCheckout.issue 先提交 REGISTERED，随后 view 构造 Source 要求券号大于 0 而失败。重放 nonce 仍失败，关闭和到期扫描进入 accept 也先构造 Source，不能终止。CheckoutGate.change 开桶检查拒绝残留 REGISTERED。应在登记前验证所有 Source 不变量，给已落异常记录提供锁内核对无意图、无订单、无分支后最小 ABORT 的修复路径。实测非法输入后路由零新增及关停重开。

### P1-3 失租窗口与同版补录（V14、27、28）

订单 CheckoutDriver.deliver 先 fence 再单独 UPDATE，仅按 intent_id、kind 写 DONE。锁内暂停跨过 lease_until 再恢复，仍可写成功，虽有行锁挡住新领取，仍违反过期回写零行。拒绝分支 verifyOpen 到 abort 也有间隔。最终写带 owner、epoch、状态、数据库当前租期及目标条件，零行回滚。分别在校验前后暂停，覆盖重建和迟到旧版通知。

会员 MemberLedger.apply:149–166 同版相等直接返回旧 Ack，早于 reconciles 和逐号写入。隔离夹具删一笔已应用的 checkout_refund 后，全扫能发现缺号，replay 却反复返回旧凭据且删除唤醒。新成功号与旧目标不一致也未在该分支核验。先核完整集合，同版只补有证明的缺行，账实不符隔离，禁止重复返分。

### P1-4 停写、回退和恢复容量（V20、21、25）

应用配置关闭会移除 RoutedCheckout、会员驱动和旧入口保护，会员 OrderPaidConsumer 重新直接 confirmPayment。若已签发后错误回滚配置，迟付可绕过裁决。券库 guarded 粘滞，支付配置 source token 后继续反查，订单反查端点却随配置消失。只用数据库分桶关闸，保留读、封口和财务任务。补持久启用标记与启动一致性检查，缺屏障的恢复库禁止接流。会员 reconcile 每轮从头扫支付再无分页读取全部在途单，持续新增或慢页可能拖延后段。需要独立游标、限时隔离、最老年龄及积压吞吐实测。

## 矩阵核对

“局部”指服务内断言或静态保护，均未完成整行验收。“反例”对应上节。“缺证”指没有本次所需故障或环境证据。

|编号|判断|已有依据与仍需验证|
|---|---|---|
|V01|局部|RoutedCheckout、drive 用 NEVER，报价与 prepare 在事务外。逐调用挂起查连接，旧链仍持事务。|
|V02|局部|outboxFailureRollsBackAndDeletedDriveRebuilds 覆盖回滚，补首明细、关联零行及资产断连。|
|V03|局部|丢 prepare 回执有替身，补真实提交后断 HTTP、空体和错身份。|
|V04|缺证|外层拒绝需经真实入口，双占后强杀并查两库。|
|V05|缺证|异常后重读决议，未断 JDBC commit 前后确认。|
|V06|局部|两端有空撤墓碑，补网络乱序和进程重启。|
|V07|局部|同键 ABORT 无新授权，券按绑定释放，补新键 B 与旧消息混投。|
|V08|反例|新预留排除旧扫描，旧 CREATED 漏确认见 P0-2。|
|V09|局部|券锁模板和绑定复价，补跨秒及真实报价并发。|
|V10|局部|会员财务锁与分支锁，补双连接最后余额、跨场景及终态竞争。|
|V11|反例|旧扫描按 id 翻页，NULL 与 CREATED 漏项，补 201 条双实例强杀。|
|V12|反例|P0-1、2，补支付早晚及部分转全退逐笔核账。|
|V13|反例|P1-1，补真实 broker 断主题、SENT 未消费及死信接管。|
|V14|反例|P1-3，补三服务各提交点强杀和旧 owner 恢复。|
|V15|缺证|补到期 80 仅回 120、余额 2920、全过期与无明细。|
|V16|反例|P1-2，补并发 nonce、改价重放和报价竞争。|
|V17|局部|网关拦内部头，客户端核同键 COMMIT 和回单，补真实鉴权、双 503、重启清车。|
|V18|反例|订单行锁和持久目标具备，P0-1，补支付窗口边界。|
|V19|缺证|T2 设置 createdAt，补跨午夜提交、支付日、退款日和补扫。|
|V20|缺证|P1-4，未测追平、同时间戳漏页及告警。|
|V21|反例|P1-4，缺备份错位恢复和长期重放。|
|V22|局部|manualBeforeAcceptance 覆盖订单侧，补真实人工全退与迟付反序及错凭据。|
|V23|反例|v2 目标保留 cancelledOnce，P0-1、P1-1 仍阻塞。|
|V24|反例|issueCloseAndFence 与技术重试局部覆盖，P1-2。|
|V25|反例|共享锁与代次可见，P1-2、4，补跨桶部分超时和两节点时间线。|
|V26|反例|独立标记池和反查池仍共用 Servlet 入口，补饱和、断路与无键强杀，见 P0-2。|
|V27|反例|会员服务内 35/82/200，订单拒纯券零元。P1-3，补真实 1900 分零实付全退。|
|V28|反例|旧 Ack 留高版待发及删 DRIVE 有用例，P1-3，补两端独立凭据。|

## tests

在 HEAD 的临时 git archive 副本使用 JDK 21，Docker MySQL 只绑定回环随机端口。未连接共享服务或部署。各模块补跑使用各自副本和独立容器。

|命令|退出码|结果|
|---|---|---|
|bash scripts/test-order-phase1-mysql.sh -- mvn -o -B -ntp test|0|23 模块 BUILD SUCCESS，87 秒。Surefire XML 合计 1444，失败和错误均 0，跳过 30，以下四组补齐。|
|bash ecommerce-order/test-checkout.sh -Dtest=CheckoutV2MySqlTest -Dsurefire.failIfNoSpecifiedTests=false|0|12/12|
|bash ecommerce-coupon/test-checkout-mysql.sh -Dtest=CouponCheckoutMySqlTest -Dsurefire.failIfNoSpecifiedTests=false|0|10/10|
|bash ecommerce-member/test-checkout-mysql.sh|0|MemberLedgerTest.lifecycle 1/1，模块构建成功。|
|按 impl-payment.md 的 tests 初始化 mysql:8.4 payment_test，以容器 ID 取随机 PAYMENT_TEST_PORT，mvn -o -pl ecommerce-payment -am test -Dtest=RefundLedgerMySqlTest -Dsurefire.failIfNoSpecifiedTests=false|0|7/7|
|node --test ecommerce-web/tests/checkoutAttempt.test.mjs ecommerce-miniprogram/tests/checkout-recovery.test.mjs|0|92 项，89 通过，3 项共享网关测试按隔离要求跳过。|
|jshell --class-path "$cp" -|0|取订单 Surefire XML 中 java.class.path 作为 cp，以下探针打印 matches=false，复现 P0-1。退出码仅表示探针运行成功。|

探针使用 CheckoutV2 嵌套类型、common.dto.OrderRefundedMessage、order.entity.Order、order.settlement.CheckoutLedger、Jackson 3 JsonMapper 和 JDK 标准类型。传空 JDBC 用于定位提前拒绝，若进入取消核验会访问数据库，本次未进入。

```java
var j=JsonMapper.builder().build();
var m=new OrderRefundedMessage("R","O",7L,BigDecimal.TEN,"FULL","SUCCESS",
    LocalDateTime.now(),"compensation-refund:O");
m.setCumulativeRefundAmount(BigDecimal.TEN);
var a=new Association("O",null,null,null,"COMPENSATION");
var e=new RefundEvidence("P","R","O",7L,BigDecimal.TEN,BigDecimal.TEN,BigDecimal.TEN,
    RefundType.FULL,"SUCCESS",Instant.now(),List.of(a),j.writeValueAsString(m));
var o=new Order();
o.setUserId(7L);
o.setTotalAmount(BigDecimal.TEN);
o.setOrderNo("O");
o.setPaymentRefundRequired(true);
System.out.println("matches="+new CheckoutLedger(null,j).matches(o,e,a));
```

回归保留默认旧路径及基线缺陷复现断言。未执行真实跨 JVM、TLS、RocketMQ、网关、JDBC 断连或进程强杀。修订后优先串联支付原始输出与两端入账，再以双消费组和旧客户端复跑，保留原消息、关联、订单版本、资金流水和券绑定证据。

## 返工复审 · b6521b3

与任务分支 e2f7b41 的 tree 均为 cba237a97eb6c42e4df721afaa3510e06ce2d3db。先在 fea5233 的隔离构建副本按上方原探针复跑，输出 `matches=false`，再核对 df34925、7d08822、1293007 和本轮实测。仅对 P0-1 独立重跑旧版探针，其他旧版失败参考各服务报告。本轮独立运行修后测试。以下覆盖首轮对应判断，不将替身联测计为完整财务验收。

|首轮项|修订核对与现判|
|---|---|
|P0-1|支付保留原 JSON 和请求键，RefundLedgerMySqlTest 验证原文、分页及重放。CheckoutLedger.matches 核原前缀、单号、追偿、FULL 与取消，会员 CheckoutDriver.association 核原前缀和取消全退。正反探针一致，订单 compensationRequiresOriginalPrefix 两种接纳顺序均通过。指定错键关闭。|
|P0-2|会员 replay 遇 PENDING 在删除前返回。旧 RESERVED 扫描不再依赖到期时间，1–3 核数量后确认，4 取消，5 拉全退凭据。无积分旧单依赖待办中的支付消息。MemberLedgerTest.lifecycle 通过，原提前消费路径关闭。未验证真实双消费组和首次消息完全丢失。|
|P1-1|订单取消同事务写 checkout_legacy_cancel，反查按单号、用户、代号及券号连接 CREATED。legacyCancelSurvivesRefund 验证末态仍可查，满足 LegacyCoupons.release 读取字段。新建 LEGACY 取证缺口关闭。HISTORICAL 及升级前已取消转全退的单无自动补证，仍需隔离。|
|P1-2|签发先验券号和 Source，存量坏登记锁内排除主单、意图、任务和分支摘要后作 INVALID_COUPON 最小终止。invalidCouponCannotPoisonNonce 和 repairPoisonedRegistration 通过。|
|P1-3|finishDrive 和 deliver 最终 SQL 复核 owner、epoch、RUNNING 和数据库租期，通知另限版本。expiredAckAfterFence、expiredRejectionCannotAbort、olderAckLeavesNewerRevisionPending 通过。会员同版先核集合、补缺号和复核财务汇总再回执。原反例关闭，跨进程失租与账实损坏演练仍缺。|
|P1-4|订单、会员、支付增加持久启用保护。会员五路持久游标、独立退款调度及超时改善积压恢复。局部关闭，仍有下述启动与容量风险。|

### 接口、部署和恢复阻塞

1. **P1，启动可用不保证可恢复。** CheckoutStartupGuard 检表、桶及部分意图关系，未逐项验证出站密钥。LegacyScope.token 到首次调用才取值。若缺 order-member-abort 而 prepare 正常，双资产中积分已占、券拒绝，UNDO_POINTS 无法发出。券服务关闭配置会撤掉 BranchController，库中 guarded 仍阻止旧写。启用前逐方向做真实认证探活，尤其撤销、封口和两端反查。停写只关桶，保留服务、密钥及快照解密能力。
2. **P1，迁移与回退。** 订单默认关闭且无 checkout 表时仍查询 client_request_id，需先装 2026-11-28-checkout-operations；仅 docs/init.sql 无该列。已装首版的库不能重跑整份订单 DDL。仅追加 activation 默认 false 遇已有 V2/LEGACY 会拒启，须先排空、核对并审计初始化。会员按升级段加列与游标，支付迁移须显式选支付库。禁止复制空标记掩盖错位备份。删掉已提交单的 route 而保留主单、意图和 active 时，订单启动检查从 route 出发无法发现该缺行。恢复前必须双向核主单、路由、意图、分支和退款集合。
3. **P1，V20 实测死锁。** 订单日志 CheckoutRecovery.repair:142 对 OPEN 执行 INSERT SELECT NOT EXISTS 遇 MySQL 死锁，当前 decisions 中后续修复和超时处理会跳过。另见 12 条 DRIVE 死锁告警。本轮最终追平，不能由此保证持续负载下不饥饿。建议按主键分批查缺、短事务条件插入，按任务类型隔离失败并监测最老未决年龄。会员 scanOrders 四路仍串行，单笔远程调用可跨过两秒软预算。旧 REFUNDED 反查每次从第一页最多十页，超过上限须有持久续扫或人工告警。
4. **P1，非补偿凭据仍有校验差异。** CheckoutLedger.matches 对人工请求允许 requestKey 等于 manualRefundKey 即通过键检查，未要求原 idempotencyKey 为 payment-refund:单号:退款号，会员 association 要求该格式。保留真实人工键、金额及买家但破坏原消息键，订单可能先推进，会员拒绝。正常生产者生成正确格式，此为异常凭据路径。统一 origin、原键和尝试校验，补错键测试。

### 本轮 tests

使用临时 git archive 副本和各自随机回环端口 MySQL，未修改业务代码。实库命令及支付初始化沿用上方 tests。

|命令|退出码|结果|
|---|---|---|
|jshell --class-path "$cp" -，首轮原样|0|旧版 matches=false。|
|jshell --class-path "$cp:../member/ecommerce-member/target/classes" -|0|将原探针末行改为覆写 lock 返回 CANCELLED_AFTER_PAY、fullSuccess=true、成功号 R 的目标，同时反射调用会员 association。原键两端 true，改原键为 O 并重建 evidence 后均 false。这里只替代订单锁读。|
|bash ecommerce-order/test-checkout.sh -Dtest=CheckoutV2MySqlTest -Dsurefire.failIfNoSpecifiedTests=false|0|21 项通过，含参数化两种顺序。|
|bash ecommerce-member/test-checkout-mysql.sh|0|会员 25 项通过，含生命周期实库测试。|
|带 PAYMENT_TEST_PORT 的 mvn -o -pl ecommerce-payment -am test -Dtest=RefundLedgerMySqlTest -Dsurefire.failIfNoSpecifiedTests=false|0|11 项通过。|
|bash ecommerce-coupon/test-checkout-mysql.sh -Dtest=CouponCheckoutMySqlTest -Dsurefire.failIfNoSpecifiedTests=false|0|10 项通过。|
|bash scripts/checkout-v2/build.sh && python3 -u scripts/checkout-v2/run.py|0|订单、会员、券三个 JVM 启动及 SIGKILL 恢复。支付与商品使用中继替身，禁用 MQ。最终 70 COMMIT、5 ABORT、余额 1120，有键和无键旧单均成功。|
|支付启动探针，java --class-path 'BOOT-INF/classes:BOOT-INF/lib/*' --source 21，内存源|0|解包本轮支付 jar，用 SpringApplication(PaymentApplication.class)，禁用发现、MQ 自动配置并移除 paymentOutboxPublisher，独立三密钥，随机回环端口。以订单令牌 GET /internal/checkout/v2/refunds 得 HTTP 200、code 200、空 items、null 游标。先前两次 JShell 受控制台和类加载影响，stdin 源不可 seek，改用内存文件成功。|
|bash scripts/test-order-phase1-mysql.sh -- mvn -o -B -ntp test|0|23 模块 BUILD SUCCESS，176 秒，Surefire XML 1456 项，零失败、零错误。跳过订单 20、券 10、会员 1、支付 11，均由上列专库重跑。订单启用后参数化展开为 21 项。|

**矩阵增量。** V03、05、06、07、14、15、16、17、21、24、25、26、28 新增真实进程或网络证据。提交前断线返回双 503、OPEN 后恢复，提交后断线双 200、COMMIT。会员超时 2.06 秒，部分过期余额 2920，重建通知有凭据。V09 争券返回 200 与 40010007。V20 同键 48 次仅一个 200，60 个不同键首轮 48 次 200、12 次 503，后续追平。V25 关闸确认 05:39:32.646610，前一裁决 05:39:32.619407。V27 纯券零元 ABORT。其余沿用首轮缺口。支付独立 HTTP 探活未串入三服务退款链，尚缺真实 MQ、网关、TLS、跨日结算、跨库恢复及持续积压证明。维持关闸。

## 第三轮独立复核 · bc2d478

复审提交 dedf663 与任务分支 4bf3262 的 Git tree 同为 639c2393a230d9c5d8732692b1ca865e7ac3ea57，含 d6e6c90 四服务脚本。前文两轮报告保留作历史对照。只在临时目录导出源码，数据库均为 Docker 回环随机端口，无共享服务、部署或业务代码改动。

### 先复现，再核对四项 P1

从 bc2d478^ 导出两份旧实现。一份原样跑，另一份仅在临时测试副本使用 bc2d478 的 CheckoutV2MySqlTest.java。旧套件 21 项全过，新增断言命中 3 失败、1 错误。下表按第二轮“接口、部署和恢复阻塞”顺序列出，不沿用首轮编号。

|项|旧版独立复现|修订与剩余边界|
|---|---|---|
|1 启动鉴权|missingAbortCredentialBlocksRestart 缺积分撤销密钥仍能启动。|CheckoutStartupGuard.credentials 检查必需方向的格式与重复值，解码快照密钥，有存量时解密一份样本。指定缺撤销密钥问题已修。**四服务部署仍有缺口**，订单允许缺 payment-order-source。用构建产物 JShell 调用 credentials，缺此项返回成功，再移除 order-member-abort 则拒绝。若只在订单侧漏配前者，支付自身可有合法密钥，但订单 CheckoutInternal.allowed 不匹配，来源查询 403，支付及补偿被阻断。四服务应强制该项，三服务替身例外应显式配置。正常配置跑通不能证明缺配可检测。|
|2 迁移与恢复|lostRouteBlocksRestart 删除已提交单的路由，旧版 verify 未抛异常。|新增主单、路由、意图、outcome 双向存在性及部分身份检查。旧库关闭配置时先查列。升级脚本校验停闸、未决项、工单和历史启用位，独立留审计。缺路由与原先无升级路径的指定问题已修。仍未核全量快照、outcome JSON 内容或跨库一致性。全量丢失且无本地痕迹须依赖外部恢复清单。升级脚本仅适用于已确认未装两张新表的首版，不能自动补历史取消凭据。|
|3 恢复死锁|repairFailureCannotSkipExpiry 注入 CannotAcquireLockException，旧扫描直接抛出，未进入到期处理。|CheckoutRecovery.repair 分五类游标，每次读 100 条，缺行按源记录短事务复核，跳过锁定行，再按唯一键写入。异常按类别与单项隔离。CheckoutDriver 的 T2 去掉插单前缺行锁读，仍依赖意图互斥与唯一约束。注入异常与真实并发分别评价，游标重启归零、长期锁定及积压上限仍需压测。|
|4 退款原键|rejectWrongOriginalKey 把人工原键替换为合法请求键，旧版首次错误接纳。|CheckoutLedger.matches 对非补偿原键严格比对 payment-refund:单号:退款号，核人工或售后来源、请求键和尝试；verifyReplay 比较原消息。指定人工错键首投及重放已有断言。正常售后用正尝试号，会员 association 仍可接受无尝试号的历史格式，订单要求非空，勿将历史数据直接混入新协议。|

### 最终 tests 与实库证据

下表的订单专项命令为 `bash ecommerce-order/test-checkout.sh -Dtest=CheckoutV2MySqlTest -Dsurefire.failIfNoSpecifiedTests=false`。全仓与各专库用不同副本和容器。脚本验收以最终断言及退出码为准。

|命令或步骤|退出码|结果|
|---|---|---|
|订单专项，bc2d478^ 原样|0|21 项通过。|
|订单专项，bc2d478^ 仅换新版测试|1|26 项中 3 失败、1 错误，四项对应上表。|
|订单专项，合并后|0|26 项全过，含 201 条缺任务三次扫描、修复失败后仍终止登记和错键重放。|
|bash ecommerce-order/test-upgrade-checkout.sh|0|MySQL 26.10，含 LEGACY 的库以 inactive 升级收到预期 SQLSTATE 45000，改为已启用后成功并核对审计工单。|
|jshell --class-path 'ecommerce-order/target/classes:BOOT-INF/lib/*' -|0|在四服务构建目录以 StandardEnvironment 注入其余独立随机令牌和 32 字节快照密钥，反射调用 credentials，两项结果见上表第 1 项。未以错误配置实际发送支付请求。|
|bash scripts/checkout-v2/build.sh && python3 -u scripts/checkout-v2/run.py|0|MySQL 8.4.13 RR，四个 JVM 均启动、强杀和重启。常规集 70 COMMIT、5 ABORT、余额 1120，追加两笔财务用例均完成。|
|bash ecommerce-member/test-checkout-mysql.sh|0|会员 25 项全过。|
|bash ecommerce-coupon/test-checkout-mysql.sh -Dtest=CouponCheckoutMySqlTest -Dsurefire.failIfNoSpecifiedTests=false|0|券 10 项全过。|
|按 impl-payment.md 初始建库，带 PAYMENT_TEST_PORT 执行 mvn -o -pl ecommerce-payment -am test -Dtest=RefundLedgerMySqlTest -Dsurefire.failIfNoSpecifiedTests=false|0|支付 11 项全过。|
|bash scripts/test-order-phase1-mysql.sh -- mvn -o -B -ntp test，首次|1|Docker 随机端口 32842 已占用，未进入 Maven，换新容器重跑。|
|bash scripts/test-order-phase1-mysql.sh -- mvn -o -B -ntp test，重跑|0|23 模块 BUILD SUCCESS，168 秒。Surefire XML 共 1461 项，失败和错误均为 0，跳过订单 25、券 10、会员 1、支付 11。四类均在上列专库执行，订单参数化展开后为 26 项。|

**四 JVM 实测。** V05 提交前断线双 503、OPEN 后恢复，提交后断线双 200、COMMIT。会员超时 2.22 秒，部分过期余额 2920，纯券零元 ABORT。V20 同键 48 次首轮 1 个 200 和 47 个 503，不同键 60 次首轮全部 200，p95 约 310 ms。四份服务日志按 deadlock 和 CannotAcquireLockException 忽略大小写检索，均为 0。V25 停闸确认 10:35:07.763171，最后裁决 10:35:07.680599。争券一胜一拒，删除通知后重建成功。

V12、18、23、26 追加财务核对。旧单先交会员，状态 PENDING、预留 RESERVED、待办 1，订单接纳后 CONSUMED，余额 937。退款 REF2137376826387992576 成功后订单状态 5，迟投释放使券 910 可用，余额 1120。v2 退款 REF2137376861011972096 重投后曾读到状态 4 和恢复 0，随后脚本等到状态 5、订单及会员同一成功号、消费和恢复各 200、奖励及成长各 17 并各冲回 17，券 911 可用，余额回到 1120。

**结论与未验边界。** 第二轮四个具体反例均已由红转绿。四服务部署仍须强制核验 payment-order-source 并逐向探活，维持关闸。真实支付 JVM 已接入，前轮关于支付替身的限制在本次补偿路径解除。脚本采用原始 Outbox JSON 经 Harness 直交 Spring 消费者，库存失败为构造事件。未验证真实 RocketMQ、外部支付渠道、TLS、网关、全部待办清空、人工与售后退款四端全链、跨日结算、错位备份恢复或持续高负载下的追平能力。单轮未见死锁不证明无死锁。
