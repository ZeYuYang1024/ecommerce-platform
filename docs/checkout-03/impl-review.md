# 收银台实现独立复核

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
