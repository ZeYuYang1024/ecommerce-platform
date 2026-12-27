# 03 专项审计 · 积分与优惠券

基线 `f331f2d`。前三节为源码与仓库 DDL 事实，第四节为据此构造的反例，第五节为建议和待验证项。未访问运行环境。核心结论是**当前只能限制单行重复变更，不能证明订单与两项资产最终一致**。尤其要区分同一订单号的不同下单尝试，以及支付已收款和订单已接受支付。

路径简写 O、M、C、P 分别将 `ecommerce-{模块}/src/main/java/com/ecommerce/{模块}/` 中的模块替换为 order、member、coupon、payment。测试前缀加 T 表示将 main 换成 test。D 为 `docs/sql/migrations/`。行号均指基线。

## 1. 订单持有的证据和补偿时点

- `O/checkout/OrderCheckoutImpl.java:99–178,182–238,241–263,488–545`。普通下单先按买家与请求号检索，验券后以券后额限制积分抵扣。带请求号的订单号取 C 加买家与请求号摘要前 31 位大写字符，无请求号另生成。订单、明细、order-created 尚未提交就调用会员 reserve，场景 ORDER_DEDUCTION，键 `reserve:<orderNo>`。校验响应码、分值和非空预留号后才保存到内存并更新订单，未检查这次 UPDATE 的影响行数。随后注册券回滚回调，以用户券实例 ID 和订单号调用 use。此时会员、券各有独立提交点。
- 同文件 233–237、547–562。方法体捕获 RuntimeException 时才按已知预留号同步释放，键 `release:<orderNo>:ORDER_CREATE_FAILED`。无号跳过，返回业务码未检查，异常只记日志。正常返回后发生的外层回滚不再经过 catch。
- 同文件 265–290 与 `O/outbox/CouponReleaseOutboxService.java:18–22`。同步激活时注册 afterCompletion，仅 STATUS_ROLLED_BACK 触发 REQUIRES_NEW 写券释放 Outbox。UNKNOWN、回调前进程死亡或入队失败均不能依赖此路径。原创建事件随订单回滚，独立补偿只有写入成功后才能靠投递恢复。
- `D/2026-06-02-order-points-reservation.sql:27,42` 与 `D/2026-11-29-order-coupon-checkout.sql:16` 增加可空预留号、使用分值和用户券 ID。回滚后无法从该订单行恢复请求指纹或两项资产引用。

## 2. 资产端的实际状态机

### 2.1 积分

以下 R 指 `M/service/impl/PointsReservationServiceImpl.java`，S 指 `M/service/impl/PointsServiceImpl.java`。

| 事务 | 成功路径 | 重放与限制 |
|---|---|---|
| reserve，R:32–85，S:304–357 | 查幂等键，正数和余额校验，按会员 id/version 扣 available 并递增版本，插入 RESERVED，默认一小时到期。锁定尚有效的 EARN 批次，增加 consumed_amount 并记占用明细。批次不足抛错回滚 | 命中须用户、订单、分值相同且仍 RESERVED、未到期或无期限，未比较 scene。并发先查均空时版本冲突或唯一冲突可失败，无本地重查转成功 |
| confirm，R:87–111,154–177，S:109–153,315–316 | 按预留号查，按 id 和 RESERVED 条件更新为 CONSUMED，consumed_points 取全额。spend 增加累计消费并写流水，不再扣可用余额，已有明细跳过再次占批次 | 已 CONSUMED 返回，其他非预订态拒绝，条件更新零行报冲突。未检查预留期限。可传流水键，默认 ORDER:订单号:SPEND，已有键会跳过 spend，须防异业务错误复用 |
| release，R:113–162，S:359–385 | 同样条件抢占到 RELEASED，锁会员并按版本回补，记录实际 released_points。仅恢复未过期明细的未恢复部分，已冲销批次不回减 consumed_amount，但该部分仍计入返回额。无明细走历史全额分支 | 已 RELEASED 返回，其他非预订态拒绝。实际定位依赖预留号，未以释放键持久化取消意图。找不到预留抛错。已过期批次可使回补为零 |

`M/controller/internal/MemberInternalController.java:27–45` 暴露三项内部操作。直接调用 R 不经过下文会员订单财务锁。另有 `M/service/impl/PointsExpiryServiceImpl.java:34–85` 默认每日 02:00 按批次独立事务处理剩余积分并写 EXPIRE。**批次过期、预留到期、订单支付超时是三个不同判据**。预留到期阻止 reserve 重放，但不会自动改变状态或禁止确认。

`D/2026-06-02-member-phase2a-init.sql:3–37` 唯一键分别是 reservation_no、idempotency_key、(order_no, scene_type)，终态仍占键。order_no 单列普通索引，明细表按预留查询也为普通索引，未见状态与到期时间组合索引。多场景同单在表结构上允许，下文按订单号 selectOne 可能多行失败，不能把单场景假设当约束。`D/2026-06-01-member-init.sql:45–59` 的流水 biz_key 唯一与预留幂等键各管一层。

### 2.2 券

- `C/service/impl/CouponServiceImpl.java:346–381,410–435`。verify 读用户券归属、未用状态、非负总额和模板可用期，商家券按商家小计验证门槛并封顶折扣。无占位。模板开始时刻可用，结束时刻不可用。
- 同文件 383–401 与 `C/mapper/UserCouponMapper.java:11–13`。use 直接将 0 改为 1，绑定订单号和 used_at，没有支付后再确认阶段。已用同单返回，异单拒绝。首次使用重查模板可用性，未重算归属、金额、商家、门槛或折扣。SQL 只带 id 和 status=0。更新零行后普通重读试图识别同单，若使用可重复读快照可能仍读到旧值，需实库验证。
- 同文件 403–408 与 `C/mapper/UserCouponMapper.java:15–17`。release 缺参数直接返回，只将相同 id、状态 1、相同订单号的券清为 0 并清空绑定与时间，忽略影响行数。释放后可重新核销，实际可用仍取决于模板，列表也会动态计算状态（307–343）。无历史尝试号或已撤销记录。
- `docs/init.sql:420–433` 用户券主键为实例 id，order_no 可空且无唯一键。未发现 C 下针对已用券查单、自动解绑定的调度路径。模板过期不清孤儿绑定。

## 3. 谁决定确认、取消及恢复

1. **收款和接单。** `P/service/impl/PaymentServiceImpl.java:99–111` 写 order-paid。订单组 `O/consumer/OrderPaidConsumer.java:12–23` 经 `O/lifecycle/OrderPaymentEvents.java:25–40` 分流。按 `O/lifecycle/OrderLifecycleImpl.java:118–137`，已取消则请求补偿退款，超时收款可转取消并发取消与退款，正常才尝试 PENDING → PAID。会员组 `M/consumer/OrderPaidConsumer.java:16–33` 独立消费，只检查消息 PAID，查单失败抛错，成功未核对快照状态。两组无先后保证。
2. **会员记账。** `M/service/MemberOrderPaymentService.java:24–57` 的 confirmPayment 和 cancel 都先按订单号对财务行做插入或重复键更新（`M/mapper/MemberOrderFinanceMapper.java:13–23`，`D/2026-11-28-commerce-consistency.sql:35–38` 主键）。支付遇已全退返回，否则仅确认 RESERVED，缺预留或已释放仍可按实付整数元发积分、成长并结算待处理部分退款。未核对快照 pointsUsed 与预留用户、金额。取消只释放 RESERVED，无预留时未记录禁止以后预订的决定。
3. **订单取消。** `O/lifecycle/OrderLifecycleImpl.java:45–95,128–134,174–226` 各取消路径调用 publishCancellation，在订单事务写 order-cancelled，有券再写 coupon-release。前者由 `M/consumer/OrderCancelledConsumer.java:12–19` 按订单号 cancel，后者由 `C/consumer/CouponReleaseListener.java:9–23` 调用 release（主题见 `ecommerce-common/src/main/java/com/ecommerce/common/dto/CouponReleaseMessage.java:15`）。两个主题可分别延迟或失败。订单回滚回调只写券释放，不产生正常取消事件。
4. **退款。** `M/service/impl/RefundCompensationServiceImpl.java:54–96,130–186` 对非 RELEASED 的预留可先确认 RESERVED，再按累计应返减已返冲回，标记 PARTIAL_REFUNDED 或 REFUNDED，并处理奖励冲回。已消费后 cancel 不替代退款。仅发起补偿退款不能证明退款及会员冲回已完成，也不能据此认定券已退。
5. **孤儿扫描。** `M/MemberApplication.java:11` 启用调度。`M/consumer/OrphanPointsReservationJob.java:23–42` 默认固定延迟 60000 ms，每轮取一次 now，按正 id 升序每页 100 条取到期 RESERVED，逐条查单，只有非空响应业务码 404 才按订单号 cancel。异常逐条告警，下一轮从头再查。空响应、其他码、200 任意订单状态都不释放，NULL 到期不入选。`O/controller/OrderInternalController.java:40–44` 和 `O/internalapi/OrderInternalApiImpl.java:75–90` 普通查询无行返回 Result.fail(404)，有行含状态和积分信息，无预留号。HTTP 异常不等于此业务码。一小时加一分钟不是恢复上界。

## 4. 反例时序与重启后的落点（静态推断）

A、B 表示下单尝试，X 为订单号。以下用提交、暂停、丢响应作为可复现的故障注入点，不代表线上已发生。

| 编号 | 最小顺序 | 结果与现有恢复边界 |
|---|---|---|
| A1 | 会员提交 → reserve 响应丢失或校验失败 → 订单回滚 | 无预留号，catch 无法释放。会员重启可重扫，需到期、能查到业务 404 且 cancel 成功。若同请求重试前已释放，同键终态拒绝再次 reserve |
| A2 | 两端均提交 → place 正常返回 → 外层回滚，或订单进程在本地提交前死亡 | 外层明确回滚可写独立券补偿，积分依赖扫描。进程死亡且订单最终回滚时两项同步清理均可缺失，券无已知自动恢复。若数据库实际已提交，应先查订单，不能凭调用超时释放 |
| A3 | use 已提交但响应丢失 → 回滚 → 券补偿写入失败或成功 | 失败只留日志。成功且最终消费可清同单券，重复消费通常零行。若请求仍在途中，先消费 release 零行返回，再到达 use，则无订单却有已用券，即使消息已成功消费 |
| A4 | A 的 use 未执行就失败，回滚已排队释放 → B 用相同买家和请求号重新验券，核销 X 并提交 → A 的 release 到达 | X 相同，旧释放清掉有效绑定，可再给另一单使用。若 B 是不同订单号，旧释放条件保护 B。若 A 已核销未释放，B 通常先被 verify 拦住，不能以 use 同单幂等推导整链重试成功 |
| A5 | A 预订成功丢响应并回滚 → B 到期前同键复用预留，订单尚未提交 → 跨到期扫描读 404 → B 提交 → 扫描执行 cancel | 查单与释放之间无共同锁，已存在的抵扣订单可能对应 RELEASED，随后支付跳过扣分。需要人为跨越期限或控制时钟。若 B 改为不用积分却复用 X，旧预留还可能因 200 留存并被支付按 X 误确认 |
| A6 | 订单已取消但取消消息未达，或已支付而会员消费一直失败 → 到期扫描读 200 | RESERVED 可长期存在，重启和重复扫描均不按已存在订单的状态修复。券释放消息失败也须独立追踪。仅查 Outbox SENT 无法断言资产变更 |
| A7 | 会员先见 PAID 并确认 → 订单判迟付取消 → cancel 到达，或先 cancel 释放再收到 PAID | 前者已消费不释放，依赖退款冲回。后者仍可能发奖励，直到有效退款处理。若已全退，财务标记挡住迟到支付。财务锁只串行执行，无法决定收款是否应被订单接受 |
| A8 | 两单同时 verify 同券 → 先后 use，或 verify 后模板门槛变化但仍有效 | 不同单最多一个条件更新成功，败方若已扣可用分还要补偿。模板变价未绑定校验版本，即使核销成功也不能证明折扣与当时规则一致 |
| A9 | 直接 confirm 与 release 同读 RESERVED → 一方先提交，或 cancel 查无预留后迟到 reserve | 同一预留仅一个条件更新获胜，败方冲突或重读终态拒绝。先取消后首次预订没有终态行保护，可新建 RESERVED。后者是接口乱序风险，正常已提交订单的取消流程不能单独证明该顺序可达 |

## 5. 验证门槛与设计输入

**现有证据边界。** `TO/checkout/OrderCheckoutTransactionTest.java:501` 固化 BUG-07-002，见 `docs/phase-4.1-order-deep-modules-closure-report.md`。可证明外层回滚回调差异，不能证明远端最终恢复。`TM/service/impl/PointsReservationServiceImplTest.java:48–105`、`TM/service/impl/RefundCompensationServiceImplTest.java:66–150`、`TC/service/impl/CouponServiceImplTest.java:44–76,137–159,200` 有预订、确认、释放、退款、核销和商家范围用例。模拟依赖不能证明 SQL 并发可见性、真实批次账或崩溃后投递。

**待验收，以下均未执行。**

- 对 A1–A9 以独立连接和远端提交屏障控制时序。记录买家、请求号、订单号、尝试、预留号、券实例、业务键、消息标识及每次影响行数。重启订单、会员、券和投递进程，分别重放原消息与同业务新消息。核对实际 DDL、隔离级别、调度开关和失败消息处置。
- 积分按会员基线隔离其他入账。预订 N 后可用减少 N、明细占用合计 N，确认只增加一次累计消费与一条 SPEND。释放回补等于有效未恢复额，单测混合到期、全过期、历史无明细和已冲销批次。退款按累计目标验差额，重复不增加。查验同单多场景、过期边界、超过 100 行与多实例并扫。
- 券检查 id、status、order_no、used_at 和对应订单折扣。分别阻塞首次 use 与旧 release，验证失败尝试不能复活、旧释放不能清新绑定。成功订单两端必须与该次资产快照一致，失败订单不得残留可执行的迟到写。
- 建议在首次远程写前持久化可查询的尝试与资产意图。按尝试区分重放和新授权，资产端原子记录撤销并拒绝迟到写，释放须校验当前绑定代次。现有同单场景唯一键、订单级流水键与旧券消息仅含二元组都需兼容评审，单改幂等键不够。
- 对账需双向覆盖缺单、已取消、已接受支付、退款中及资产缺失。查询失败或仍可能提交时保留待核对状态，依据持久终态和绑定证据再修复。历史缺代次或相互矛盾的记录隔离人工核对。按最老未决时长、冲突数、修复结果与消费失败告警，恢复时限须实测后定义。
