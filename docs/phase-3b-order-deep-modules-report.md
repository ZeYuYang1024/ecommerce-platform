# 候选方案 07 · Phase 3B 售后与履约能力边界

## 1. Git 基线及 Phase 3A 前置核查

本轮基线是独立提交 `87bd67f2ebb47b623359afe532084a272b0e8849`，父提交 `2584a17`，本地 master 与 origin/master 跟踪引用一致。开始时已跟踪文件、暂存区干净，保留原本地未跟踪文件。复核 Phase 3A diff、入口和隔离回归。OrderPaymentEvents 预读无自建事务，PaymentWrites 由唯一 OrderLifecycleImpl 提供；原支付锁读、CAS、退款标记及 Outbox 同事务，库存确认单条 SQL 无新增事务，扫描无事务且关单逐笔进入代理。Phase 3A 对售后 Controller 的生产改动仅为补偿退款入口接线。冻结黄金及旧售后、履约实现与父提交一致。 [Phase 3A 报告](phase-3a-order-deep-modules-report.md)

## 2. 历史缺陷

| 编号 | 证据与后续归属 |
|---|---|
| BUG-07-001 | 并发同指纹结算失败方在 REPEATABLE READ 下用 FOR UPDATE 读赢家后，普通明细读可使用旧快照。新事务重放可取得完整明细，后续独立评估当前读与锁风险。 |
| BUG-07-002 | Checkout 返回后外层回滚，原券回调可执行，积分释放不再经过方法体异常路径。会员 RESERVED 预留默认一小时到期，孤立预留任务默认每 60000ms 扫描，到期且订单接口返回业务码 404 时尝试释放。真实回收取决于任务、网络与会员状态，当前仅核实源码。由候选方案 03 继续治理。 |
| BUG-07-003 | 兼容 confirmPayment 的入参可不一致。状态取消息订单号，推荐关联号、买家和 SPU 取预读对象。正常 MQ 入口按同一消息订单号预读。Phase 4 退役兼容入口时再评估参数约束。 |
| BUG-07-004 | MyBatis 仅投影 spu_id 时，全 NULL 行可映射为 null 对象并在推荐遍历抛异常，支付 CAS 回滚。后续独立核查历史数据、推荐契约及支付可靠性。 |

既有复现测试保留。 [Checkout 证据](phase-2-order-deep-modules-report.md) · [支付证据](phase-3a-order-deep-modules-report.md) · [会员预留到期](../ecommerce-member/src/main/java/com/ecommerce/member/service/impl/PointsReservationServiceImpl.java#L77) · [回收扫描](../ecommerce-member/src/main/java/com/ecommerce/member/consumer/OrphanPointsReservationJob.java#L23)

## 3. 实施前调用矩阵

入口以当前源码为准。REQUIRED 为方法原事务。售后 Controller 的补偿退款重试仍是 Lifecycle 能力。服务包中的测试和共享 MySQL 夹具也调用对应原公开方法，下表列出生产调用者。

| 原公开方法 | 生产入口及授权 | 事务、锁顺序、远程及副作用 |
|---|---|---|
| AfterSaleService.buyerStatus | 买家 GET，Controller 要求 user，服务按订单买家校验 | 无自建事务，普通读订单及 case。仅资格条件成立且无 case 时调用证据核实，可确认、删除占用或远程撤销 |
| apply | 买家 POST，角色与归属同上 | REQUIRED，按单号锁订单，普通读 case，重复返回原 case；必要时核实物流/仓库，回查旧 SKU 归属，唯一 order_id INSERT；无退款事件 |
| list | 平台与商家 GET，商家门面校验 merchant header | 无自建事务，平台参数 null 表示无商家过滤，商家按 case merchant_id 过滤 |
| review | 平台与商家 PUT | REQUIRED，仅锁 case；商家按 case 归属检查；PENDING 与审核备注校验后按 ID 更新。同意写 1 条退款事件，拒绝不写 |
| retryRefund | 平台 POST，要求平台角色 | REQUIRED，先非锁定读 case ID，再锁订单、锁 case；FAILED 且现有资格或 REFUNDED；增加尝试号并写 1 条退款请求 |
| requestManualRefund | 内部 POST，支付 Feign | REQUIRED，订单锁、按业务键查 Outbox、必要时锁 case；核实资格和金额；有效写订单 key 和退款请求，拒绝写 SENT 凭证并抛 E23，原 noRollbackFor |
| manualRefundState | 内部 GET，支付 Feign | 无自建事务，按 key 读拒绝和已受理两类 Outbox，顺序 REJECTED → PENDING → UNKNOWN |
| finish | AfterSaleRefundedConsumer | REQUIRED，锁订单→锁 case；订单缺失时可按结果 case ID、单号锁 case。清理匹配人工 key，累计金额、防重与 CAS，按原条件写 0 或 1 条库存释放 |
| claimShipping | 内部 PUT，物流 Feign | REQUIRED，先锁订单，校验 PAID 与库存保留，核实其他占用，再锁 case（已有人工 key 时短路）。最后按复合键插入或续期 |
| confirmShipping | 内部 PUT，物流 Feign | 无自建事务，按 order_id、shipping_no 单条 UPDATE 至 expires_at=NULL |
| releaseShipping | 内部 DELETE，物流 Feign | 无自建事务，按标识仅删未确认占用 |
| releaseCancelledShipping | 内部 cancelled DELETE，物流 Feign | 无自建事务，按标识仅删托管占用，不检查订单状态 |
| OrderFulfillmentService.advance | 交运、签收 MQ；原 delivered/wholeOrder 参数组合 | REQUIRED，按 ID 锁订单、条件推进，原库存条件下写库存消耗；REFUNDED 特例见后文 |
| ShippingClaimReaper.hasShipping / hasOtherShipping | AfterSaleService 内部资格、人工退款、结果及占用 | 无自建事务，继承来路事务或保持自动提交。按条件查有效/过期占用，必要时远程核实、撤销、确认或删 |
| ShippingClaimReaper.releaseExpired | 管理 POST，平台角色 | 无自建事务，逐条核实过期，再查已确认托管；已出库且无物流报 E25 |
| ShippingClaimReaper.cleanup | 定时入口 | 无自建事务，按到期、订单 ID、发货号排序，最多 100 条。单条 RuntimeException 记录后继续 |

售后 case 本身没有附带状态条件的 UPDATE CAS：审核、重试和结局先锁定再检查，按 ID 更新且原调用者不使用影响行数。订单状态 CAS 以及占用条件 UPDATE/DELETE 都沿用 Mapper 当前语义。Feign 错码或空数据在物流/仓配核实时抛 IllegalStateException，原定时任务按条捕获，直接请求沿用原异常传播。设计中的 CaseView 仅为未来建议，3B 沿用原实体。 [原售后服务](../ecommerce-order/src/main/java/com/ecommerce/order/service/AfterSaleService.java) · [原履约服务](../ecommerce-order/src/main/java/com/ecommerce/order/service/OrderFulfillmentService.java) · [证据核实](../ecommerce-order/src/main/java/com/ecommerce/order/service/ShippingClaimReaper.java)

## 4. 新增测试在旧实现上的结果

先保留现有生产入口，通过隔离 MySQL 启动原 Spring 代理、受控商品/物流/仓储 Feign 和独立观察者连接，运行以下定向测试。首次断言修正了 E11 文本及准备数据 SQL 与受测 SQL 的 trace 分段。旧实现通过 **109 项**，其中售后 21、履约 16、原数据库回归 72，0 失败、0 错误、0 跳过，观察 19 次锁等待。之后才修改生产接线。

```bash
scripts/test-order-phase1-mysql.sh -- mvn -B -ntp -pl ecommerce-order -am \
  -Dtest=OrderAfterSalesTest,OrderAfterSalesTransactionTest,OrderFulfillmentTest,OrderFulfillmentTransactionTest,OrderBaselineMySqlTest,OrderLifecycleTransactionTest,OrderCheckoutTransactionTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

## 5. 实际文件变更清单

O 和 T 分别表示订单模块的生产、测试 Java 包根。

| 范围 | 文件 |
|---|---|
| 接口及适配器新增 | O/aftersale/OrderAfterSales.java、O/fulfillment/{OrderFulfillment,OrderFulfillmentEvents,OrderFulfillmentClaims,ShippingClaimCleanupJob}.java |
| 生产接线 | O/controller/AfterSaleController.java、O/consumer/{AfterSaleRefundedConsumer,OrderDeliveredConsumer,ShippingDispatchedConsumer}.java |
| 既有实现边界 | O/service/AfterSaleService.java 实现原事务接口并使用 interface BuyerStatus；O/service/ShippingClaimReaper.java 将调度注册移到窄接口任务，保留 cleanup 方法体 |
| 专项测试新增 | T/aftersale/{OrderAfterSalesTest,OrderAfterSalesTransactionTest}.java、T/fulfillment/{OrderFulfillmentFixture,OrderFulfillmentTest,OrderFulfillmentTransactionTest}.java |
| 原测试适配 | T/architecture/OrderModuleBoundariesTest.java、T/baseline/OrderMySqlFixture.java、T/consumer/OrderDeliveredConsumerTest.java |
| 文档 | docs/design-07-order-deep-modules.md、本报告 |

原生产类保持原位置。OrderFulfillmentService、Mapper、DDL、业务状态枚举、旧 OrderService、冻结资源和隔离脚本保持原版本。基线测试主体保留，夹具只增加扫描及对真实 SQL、物流和仓配替身的观测。

## 6. OrderAfterSales 实际接口

OrderAfterSales 提供 buyerStatus(Long, String)、apply(Long, String, String)、list(Long merchantId, AfterSale.Status, int, int)、review(Long merchantId, Long caseId, boolean, String)、retryRefund(Long)。原 list/review 从 Controller 获得商家过滤参数，平台传 null，商家仍先校验请求归属再调用。没有增加原实现中不存在的售后查询。

Manual 提供 requestManualRefund(String, ManualRefundCommand)、manualRefundState(String, String)。Outcomes 提供 finish(OrderRefundedMessage)。根接口及两个窄接口都指向同一个 AfterSaleService Spring 代理。 [生产接口](../ecommerce-order/src/main/java/com/ecommerce/order/aftersale/OrderAfterSales.java)

## 7. OrderFulfillment 实际接口

Events 提供 dispatched(Long, boolean wholeOrder)、delivered(Long, boolean wholeOrder)。Claims 提供 claim(Long, String, Long, boolean)、confirm(Long, String)、releaseUnconfirmed(Long, String)、releaseCancelled(Long, String)、releaseExpired(Long)。ClaimCleanup 只供定时任务调用 cleanup()，不暴露资格核实方法。 [生产接口](../ecommerce-order/src/main/java/com/ecommerce/order/fulfillment/OrderFulfillment.java)

## 8. 原实现与新接口对应关系

| 新入口 | 原实际实现 |
|---|---|
| OrderAfterSales、Manual、Outcomes | AfterSaleService 直接实现，原入口注解与方法体保留 |
| Events.dispatched/delivered | OrderFulfillmentEvents 按原布尔值调用 OrderFulfillmentService.advance |
| Claims.claim/confirm/releaseUnconfirmed/releaseCancelled | OrderFulfillmentClaims 调用原 AfterSaleService 的四个不同占用方法 |
| Claims.releaseExpired | OrderFulfillmentClaims 调用原 ShippingClaimReaper.releaseExpired |
| ClaimCleanup.cleanup | ShippingClaimReaper 原循环，调度注册移到 ShippingClaimCleanupJob |

两个履约适配器无事务声明，不接管原调用链的事务。现有售后、履约、证据算法没有第二套实现。

## 9. 消费者、Controller、调度接线

AfterSaleController 调用 OrderAfterSales、Manual、Claims；补偿退款重试继续调用 OrderLifecycle。AfterSaleRefundedConsumer → Outcomes，ShippingDispatchedConsumer 和 OrderDeliveredConsumer → Events。ShippingClaimCleanupJob → ClaimCleanup，保留原 `${after-sale.shipping-claim-cleanup-ms:60000}` 和 Mapper 中 LIMIT 100，应用仍只有一处该任务注册。

支付 Feign requestManualRefund/manualRefundState 仍走 POST /api/v1/internal/orders/{orderNo}/manual-refunds 和 GET 同前缀的 /{requestId}。物流 Feign claimShipping、confirmShipping、releaseShipping、releaseCancelledShipping 保留原 /api/v1/internal/orders/{id}/shipping-claim 下的 PUT/DELETE。商品 SKU、物流汇总、仓储撤销 Feign 仍由旧实现按原时点调用。 [售后 Controller](../ecommerce-order/src/main/java/com/ecommerce/order/controller/AfterSaleController.java)

## 10. 原事务所有权

| 入口 | Phase 3B 所有者与属性 |
|---|---|
| 申请、审核、退款重试、退款结局、首次占用 | AfterSaleService 原公共 REQUIRED 方法 |
| 人工退款 | AfterSaleService 原 REQUIRED + noRollbackFor=RejectedManualRefund |
| 买家资格、管理列表、人工状态 | AfterSaleService 原无自建事务方法 |
| 确认、两个直接释放 | AfterSaleService 原无自建事务单句 SQL |
| 交运、签收 | OrderFulfillmentService.advance 原公共 REQUIRED，经无事务 Events 适配器 |
| 过期证据核实、人工释放、定时清理 | ShippingClaimReaper 原无自建事务方法，按调用场景使用原连接 |

Spring 实测三个售后接口指向同一原代理，履约 advance 仍实际代理。Claims 与 Events 适配器没有覆盖性事务。证据核实的实例方法没有 readOnly 属性。

## 11. 原锁顺序与真实 SQL

专项测试在独立 MySQL 观测到以下 SQL，省略投影。

```text
申请、占用 : tx=true SELECT ... FROM order WHERE ... FOR UPDATE
重试、结果 : tx=true SELECT ... FROM order WHERE order_no=? FOR UPDATE
             tx=true SELECT ... FROM order_after_sale WHERE order_id=? FOR UPDATE
审核       : tx=true SELECT ... FROM order_after_sale WHERE id=? FOR UPDATE
             tx=true UPDATE order_after_sale SET ... WHERE id=?
发货确认   : UPDATE order_shipping_claim SET expires_at=NULL WHERE order_id=? AND shipping_no=?
未确认释放 : DELETE ... WHERE order_id=? AND shipping_no=? AND expires_at IS NOT NULL
```

重试、人工退款和结果的两次锁读由同一连接执行。重复审核的两个连接只锁 case，不新增订单锁。退款结果路径还验证订单状态按原 CAS 更新 1 行。正常确认/释放是各自自动提交；确认与删除竞争用真实调用方事务保持确认锁，另一连接实际等待后 DELETE 命中 0。

## 12. 售后申请、审核与重试

买家错误角色 E07、错误归属与缺单 E01、状态不可申请 E10 均保留。申请金额按剩余额度，重复申请保留首次备注和记录，独立连接插重复 order_id 得到唯一键异常。历史未记录 SKU 可回查商家，已记录平台 null 保留，混合订单进入平台队列。

平台与商家分别经过原 Controller、商家整单与 case 归属差异保留。拒绝要求备注，重复审核 E11。并发审核赢家将 PENDING 更新为 REFUNDING、尝试号 1、写一条退款请求；失败方无二次更新。退款失败后以当前剩余金额重试，尝试号 2，清理失败原因，原退款号语义保留。审核/重试插 Outbox 后注入错误均回滚。

## 13. 人工退款拒绝记录真实提交

隔离 MySQL 中，发起超额退款获得 E23，事务结束后独立 DataSource 查到拒绝凭证 status=2（SENT）。重复同一请求仍返回 E23，仅一条凭证，无订单人工 key。实际 loadPendingBatch 无待发送记录。保留的黄金 Publisher 测试也确认这类凭证没有 wire 发送。另验证待支付全额捕获的原例外、重复业务键、不合格金额、已有售后 E24，以及占用时拒绝和发货后人工全退。

## 14. 退款结果处理

成功、失败、错 case ID、旧尝试、缺订单、重复结果均通过实际消费入口回归。失败只影响当前尝试；旧尝试的匹配成功仍可完成原订单，保持旧行为。退款号与累计金额保留，缺订单时仅原匹配 case 可写成功说明，不释放库存。普通全退按原 CAS 更新订单并写最多一次库存释放；人工发货后全退仍不释放库存。真实 Outbox INSERT 后注入异常，可从独立连接看到原订单金额/状态、case 及事件全部回滚，再处理成功。

## 15. 发货占用、确认与释放

首次按 order_id/shipping_no 插入，重复只续期且保留 shipping_id 和 managed，已确认时保持 expires_at NULL。不同有效 shippingNo、未确认库存、取消/退款订单、售后或人工退款的原限制保留。未确认释放只删 expires_at 非 NULL，取消用的释放只删 managed=true，原条件由 Mapper 生效。确认后的普通释放为 0。定时与人工清理分开核实。

履约交运与签收保持原 PAID → SHIPPED/COMPLETED、SHIPPED → COMPLETED 条件。全单签收可在交运前到达，部分签收在 PAID 时无操作。重复已完成的普通通知不再写库存消耗；旧 REFUNDED 且库存已保留的全单通知可每次再写消耗，已做专项兼容测试，后续另行评估。全单缺库存抛原异常，库存消耗写入后故障可使状态回滚。

## 16. 物流证据及副作用

真实 SQL 与受控 Feign 同时核对。资格无自建事务，证据不可用时抛原 IllegalStateException 并保留占用；仓配撤销可行时删过期占用，仓配拒绝表示已出库时确认并保护。发现真实物流时确认并短路仓配请求。人工检查已确认托管且出库无物流仍报 E25。申请在订单锁事务内发出同一核证请求，trace 证明删占用与插 case 同连接；资格查询的相同持久化副作用仍在事务外。

## 17. 真实 MySQL 并发竞争

14 条已有等待路径全部延续，包括占用与买家申请、占用与人工退款的双方向竞争。新增五项都由独立连接观察 InnoDB data_lock_waits 后才释放 latch，按真实行数与落库结果验收。

| 新增竞争 | 持久化结果 |
|---|---|
| 重复售后申请 | 同订单锁，两请求得到原 case，INSERT 影响 1 行，无事件 |
| 重复审核 | 同 case 锁，唯一更新 1 行，唯一退款请求，输方 E11 |
| 重复退款结果 | 两事务均按订单→case 锁定，订单 CAS 1、库存释放 1 |
| 重复占用 | 同订单锁，1 条复合键记录，续期保留原 shipping_id、managed |
| 确认与未确认释放 | 确认事务持锁，独立 DELETE 等待后影响 0 行，已确认保护保留 |

## 18. HTTP、MQ 与 Feign 契约

Spring MVC 39 条路由与基线对照，36 份冻结 HTTP JSON 完整比较。支付、物流 Feign 客户端路径与参数、MQ 原三个消费者 topic/group/DTO 保持。冻结的 9 个产出 topic 及原本地存储与 wire 转换用例全部执行，实际生产网络联调留待独立环境。

## 19. CaseView

保留 AfterSale 及原状态枚举、分页。BuyerStatus 记录转为接口类型，字段名称、类型和 Jackson 配置沿用。黄金及新 HTTP 测试验证 Long 字符串、refundAttempt 数字、枚举字符串、application:null、merchantId:null、秒级日期、Page 字段与旧错误信封。后续若提出 CaseView，按设计 §8.2 单独可验证后评审。

## 20. Phase 3C 临时依赖

- OrderFulfillmentClaims → AfterSaleService 原占用方法。与售后申请、退款共用原锁序和原服务，Phase 3C 才评估搬迁。
- OrderFulfillmentClaims → ShippingClaimReaper 原人工过期释放接口。
- AfterSaleService → ShippingClaimReaper 原 hasShipping / hasOtherShipping。保持原查询及副作用。
- OrderFulfillmentEvents → OrderFulfillmentService.advance 原事务所有者。这是 3B 事件适配，后续可随履约内部维护，无需为 3C 抽取证据。

Reaper 直接调用原 Mapper 与 Feign，无返回售后或履约门面依赖。ClaimCleanup 只暴露既有清理，未抽取 ShippingEvidence 或 RefundShippingInterlock。

## 21. Spring 装配及架构检查

Spring 实际验证一份售后原代理提供核心、Manual、Outcomes，一份原履约事务 Bean 提供 advance，适配器无事务代理；Claims、Events、ClaimCleanup 各唯一。测试禁用循环引用，检查资格读方法无事务属性及原审核/占用/履约 REQUIRED。字节码边界确认 Controller、三个消费者、调度使用窄接口，未注入 Mapper 或 Feign。只允许上述 Phase 3B 过渡依赖，原架构检查继续执行。

## 22. 全部测试及构建结果

复用原脚本，在同一真实隔离 MySQL 实例上依次执行。

```bash
scripts/test-order-phase1-mysql.sh -- bash -e -c '
  mvn -B -ntp -pl ecommerce-order -am test
  mvn -B -ntp -pl ecommerce-gateway -am test
  mvn -B -ntp -fae clean test
  mvn -B -ntp -Dmaven.test.skip=true package
'
```

| 命令 | 实际结果 |
|---|---|
| 订单 reactor | **486 项通过**，订单模块 **265**；原订单 MySQL 72 项及新增 MySQL 37 项执行，19 次锁等待 |
| 网关 reactor | **90 项通过**，网关模块 32 项 |
| 全仓 clean test | **1177 项通过**，19 次锁等待 |
| 分步 package | **BUILD SUCCESS**，按命令约定跳过测试执行 |

三次正式测试均为 **0 失败、0 错误、0 跳过**。从订单 226 与全仓 1138 起，净增 39 项：旧实现已通过的 37 项新增用例、1 项 Spring 装配和原事务所有者验证、1 项字节码边界检查。迁移后定向回归 **135 项通过**。正式测试日志位于本机 `/tmp/ecommerce-order-3b.IrJF2W`。

## 23. 未执行项及技术债

真实网关网络、跨服务 Feign、Broker 投递重试、JDBC 提交失败窗口仍待独立联调；本轮完成本地契约及隔离 SQL/事务证据。四项历史缺陷保持原实现与既有复现测试。保留已知单次 clean verify 的 Saga 类路径问题，使用原 CI 分步命令，Saga 用例实际运行。隔离 MySQL 尚未作为强制 CI 门槛。

## 24. Phase 3B 独立回滚

以 87bd67f 为基线回退 §5 的生产接线、接口、适配器和任务注册，恢复 Reaper 原注解，把消费者与控制器接回旧 Bean。新增行为测试可切回已验证的旧读取/事件入口，再执行相同隔离命令。应用层回滚无需迁移表、消息或已有记录。

## 25. Git diff --stat

比较基线为 87bd67f。以下使用临时索引统计本阶段未跟踪文件，保留真实暂存区为空。

```text
 docs/design-07-order-deep-modules.md                                     |  45 ++-
 docs/phase-3b-order-deep-modules-report.md                               | 243 +++++++++++++++
 .../src/main/java/com/ecommerce/order/aftersale/OrderAfterSales.java     |  32 ++
 .../java/com/ecommerce/order/consumer/AfterSaleRefundedConsumer.java     |   6 +-
 .../main/java/com/ecommerce/order/consumer/OrderDeliveredConsumer.java   |   6 +-
 .../java/com/ecommerce/order/consumer/ShippingDispatchedConsumer.java    |   6 +-
 .../main/java/com/ecommerce/order/controller/AfterSaleController.java    |  25 +-
 .../src/main/java/com/ecommerce/order/fulfillment/OrderFulfillment.java  |  25 ++
 .../java/com/ecommerce/order/fulfillment/OrderFulfillmentClaims.java     |  40 +++
 .../java/com/ecommerce/order/fulfillment/OrderFulfillmentEvents.java     |  23 ++
 .../java/com/ecommerce/order/fulfillment/ShippingClaimCleanupJob.java    |  17 ++
 .../src/main/java/com/ecommerce/order/service/AfterSaleService.java      |  13 +-
 .../src/main/java/com/ecommerce/order/service/ShippingClaimReaper.java   |   6 +-
 .../src/test/java/com/ecommerce/order/aftersale/OrderAfterSalesTest.java | 117 ++++++++
 .../com/ecommerce/order/aftersale/OrderAfterSalesTransactionTest.java    | 566 +++++++++++++++++++++++++++++++++++
 .../java/com/ecommerce/order/architecture/OrderModuleBoundariesTest.java |  31 ++
 .../src/test/java/com/ecommerce/order/baseline/OrderMySqlFixture.java    |  26 +-
 .../java/com/ecommerce/order/consumer/OrderDeliveredConsumerTest.java    |   5 +-
 .../java/com/ecommerce/order/fulfillment/OrderFulfillmentFixture.java    |  11 +
 .../test/java/com/ecommerce/order/fulfillment/OrderFulfillmentTest.java  |  49 +++
 .../com/ecommerce/order/fulfillment/OrderFulfillmentTransactionTest.java | 391 ++++++++++++++++++++++++
 21 files changed, 1623 insertions(+), 60 deletions(-)
```

## 26. Phase 3C 前置条件

等待本阶段人工 Code Review 与独立实施授权。后续以已验证的锁序、四组退款/占用互斥、19 次 MySQL 锁等待、远程副作用和 noRollbackFor 证据为基线，单独评估证据查验与退款互斥内部边界。保留原人工与资格语义及既有四项缺陷。
