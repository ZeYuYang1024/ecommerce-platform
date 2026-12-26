# 候选方案 07 · Phase 3C 发货占用、证据核实与退款互斥

## 基线与 Phase 3B 前置核查

工作区起点为 `master`，本地 HEAD 和已知 `origin/master` 均为 `6ce7f42ef5b5dcda6aa692cfbb00ca5037b0c321`。该提交单独交付 Phase 3B，父提交为 Phase 3A 的 `87bd67f`。原有三个未跟踪项为 `.openidea/`、`docs/architecture-review-2026-12-26.html`、`docs/phase-0-order-deep-modules-report.md`。方案 01 已纳入提交 `c4cdfbb` 的 Outbox Phase 1。订单原有 Publisher 和 common Outbox 本轮沿用。

核查 `git diff 87bd67f 6ce7f42` 和 Spring 集成测试。Phase 3B 的售后主接口、Manual 和 Outcomes 指向同一事务代理。Claims 和 Events 当时是无事务适配器。AfterSaleService 保留人工退款的 `noRollbackFor`、订单与 case 的原有读法、资格查询核实副作用。确认和释放继续走未修改的 ShippingClaimMapper，履约事件仍由原 advance 处理。冻结资源及原有效行为断言保留，HTTP 继续以现有 AfterSale 和原 DTO 序列化。Phase 3B 的具体依赖与报告一致，未预提取 ShippingEvidence 或 RefundShippingInterlock。

原隔离脚本复跑得到订单 reactor 486 项（订单 265 项）、网关 reactor 90 项（网关 32 项）、全仓 1177 项，全部 0 失败、0 错误、0 跳过。订单 reactor 和全仓各观察到原有 19 次 InnoDB 锁等待。分步 package 成功。

## 原实现所有权

以提交 `6ce7f42` 的 [AfterSaleService](../ecommerce-order/src/main/java/com/ecommerce/order/service/AfterSaleService.java)、原 `service/ShippingClaimReaper.java`、[OrderFulfillmentClaims](../ecommerce-order/src/main/java/com/ecommerce/order/fulfillment/OrderFulfillmentClaims.java)、[ShippingClaimMapper](../ecommerce-order/src/main/java/com/ecommerce/order/mapper/ShippingClaimMapper.java) 和 [履约事件实现](../ecommerce-order/src/main/java/com/ecommerce/order/service/OrderFulfillmentService.java) 为准。售后完整公共入口、Feign/MQ 和原事务矩阵见 [Phase 3B 报告](phase-3b-order-deep-modules-report.md)。

| 原方法和入口 | 原事务、读取和副作用 | 本阶段所有权 |
| --- | --- | --- |
| AfterSaleService.buyerStatus ← 买家资格。eligible | 无自建事务。普通读订单、case。无 case 且状态允许时核实占用。确认和删除可能独立提交，远程撤销可能成功。保持业务码和原异常。 | AfterSaleService 负责资格，委托 ShippingEvidence |
| AfterSaleService.apply ← 售后申请。eligible | REQUIRED。订单 FOR UPDATE 后普通读 case。既有 case 优先返回，合资格时核实占用并插入 case，无 Outbox。 | AfterSaleService |
| AfterSaleService.requestManualRefund ← 人工退款内部入口。hasManualRefundRecord、eligible | REQUIRED 且 RejectedManualRefund 不回滚。订单锁→拒绝/已受理凭证→退款 key→必要 case 当前读→原金额及资格计算。证据可调用仓储，原 E23 记 SENT，原 E24 阻止进行中退款。受理写原退款 Outbox。 | AfterSaleService。退款 key 和 case 互斥判断复用 RefundShippingInterlock |
| AfterSaleService.review、retry ← 平台/商家审核、售后重试 | 原 REQUIRED。审核只锁 case，重试先普通读 case 定位，再锁订单及 case。沿用权限、更新和退款 Outbox 原子性。 | AfterSaleService |
| AfterSaleService.finish ← AfterSaleRefundedConsumer | REQUIRED。先锁订单，后锁 case。缺订单按消息条件锁 case。保留退款 key 匹配、迟到成功和原出库证据核实，原有库存释放 Outbox 同事务。 | AfterSaleService。必要时调用 ShippingEvidence |
| AfterSaleService.claimShipping ← Claims 适配器及发货内部 HTTP | REQUIRED。按 ID 锁订单→PAID（E05）→库存保留（E18）→核实其他占用（E06）→人工退款 key 短路／锁 case 并判断 PENDING 或 REFUNDING（E13）→复合键插入或续期。不写 Outbox。 | OrderFulfillment.Claims。证据和互斥分别委托 |
| AfterSaleService.confirmShipping / releaseShipping / releaseCancelledShipping | 无自建事务、无需读订单或 case。各走单条 SQL。确认置 NULL，普通释放要求非 NULL，取消释放要求 managed=true。 | OrderFulfillment.Claims |
| Reaper.hasShipping / hasOtherShipping ← 资格、人工退款、退款结局及 claim | 继承调用方边界。先查有效占用，过期按 expires_at、shipping_no 排序。全单检查遇到一条证据可立即确认并返回。其他占用检查始终排除当前号码并保留遍历和最终检查。 | ShippingEvidence 两个各自独立的有副作用方法 |
| Reaper.releaseExpired / cleanup / reconcile / verifyShipment / requireData | 人工释放和定时清理均无自建事务。前者扫本单过期及已确认托管占用，后者按原排序最多 100 条并单条捕获异常。先物流，再按托管条件撤销仓储。空值及业务非 200 失败。原 E25、条件确认、删除影响行数与异常行为保留。 | ShippingEvidence 实现，同时承担 ClaimCleanup，原 Scheduler 调用 ClaimCleanup |
| OrderFulfillmentService.advance ← 派送和签收 MQ | 独立原 REQUIRED，订单锁后按原规则 CAS 与写库存 Outbox。 | 原 Events 适配器与原事务实现 |

涉及远程撤销的本地写入仍随本地事务提交或回滚，仓储调用结果不受该本地事务控制。原无自建事务的查询和清理可独立提交各次本地更新。

## 历史缺陷与已有行为

| 记录 | 证据与边界 |
| --- | --- |
| BUG-07-001 | REPEATABLE READ 下并发结算唯一键失败方能当前读取得订单，普通明细仍可能使用旧快照。Phase 2 冻结并发用例保留。 |
| BUG-07-002 | Checkout 正常返回后由外层回滚，优惠券走同步回调，原积分释放只覆盖其方法体异常。会员 [PointsReservationServiceImpl](../ecommerce-member/src/main/java/com/ecommerce/member/service/impl/PointsReservationServiceImpl.java#L77) 预留默认一小时。[OrphanPointsReservationJob](../ecommerce-member/src/main/java/com/ecommerce/member/consumer/OrphanPointsReservationJob.java#L23) 默认 60000ms，只在查单业务 404 时尝试释放。实际回收依赖任务、网络和状态，未验证最终释放。 |
| BUG-07-003 | 旧 confirmPayment 允许传入不同的预读订单。状态按消息定位，推荐使用预读对象。正常消息入口按同一消息号预读。 |
| BUG-07-004 | 仅投影 spu_id 且全部为 NULL 时，MyBatis 可返回 null 对象，推荐遍历抛异常，原支付更新回滚。 |
| BUG-07-005 | 原 REFUNDED 且库存已保留分支处理全单履约时可重复写库存消耗 Outbox。原真实订单测试 `refundedReservedOrderKeepsOriginalRepeatedConsumptionBehavior` 观察到两行，无订单状态 CAS。两行记录可以各自进入发布流程。未验证真实 Broker 的投递，也未观察到实际库存重复扣减。 |

[库存处理](../ecommerce-inventory/src/main/java/com/ecommerce/inventory/service/impl/InventoryMessageServiceImpl.java#L104) 在库存事务内通过 `inventory_order_lock` 串行化订单号，先检查消费主题是否已完成，再要求已处理预留创建且没有取消完成记录。以 topic 和 orderNo 记录处理状态，重复键直接返回。DDL 中的 [唯一键](sql/migrations/2026-05-28-inventory-event-log.sql#L9) 与订单锁表配合。之后才调用 [StockServiceImpl.consume](../ecommerce-inventory/src/main/java/com/ecommerce/inventory/service/impl/StockServiceImpl.java#L171)，用 locked_stock 和 total_stock 最低余额条件更新实际数量，再标记完成。已释放订单由取消日志拒绝。库存单元测试 `handleConsumptionShouldFinalizeOnlyConfirmedStockAndIgnoreReplay` 验证两次调用只向两个 SKU 各调用一次 consume。该测试使用替身，结合源码证明了重放防线，未验证真实跨服务重复投递或库存数量。

售后退款结局的原匹配成功路径可接受某些迟到成功结果，失败仍按当前尝试过滤。原 `releaseCancelled` 只按订单、发货号及托管条件删行。物流调用在仓储同意取消后从 CANCELLING 转入 RELEASING_CLAIM 再调用，未增加订单状态检查。沿用这些行为及现有测试。

## 三个切片及基线测试

| 关卡 | 结果 |
| --- | --- |
| 3C-1 测试原 ShippingClaimReaper | 15 项实库证据专项通过。第一次运行有 1 项夹具失败，跨用例共享的仓储替身保留历史调用。修复只清除该用例开始验证前的调用记录，原顺序、次数和数据断言保留。 |
| 3C-1 提取 ShippingEvidence 后 | 143 项定向通过，19 次锁等待。 |
| 3C-2 测试原互斥代码 | 7 项实库互斥专项通过。用例在提取 RefundShippingInterlock 之前执行。 |
| 3C-2 提取 RefundShippingInterlock 后 | 150 项定向通过，19 次锁等待，四组原双向占用/退款竞争通过。 |
| 3C-3 迁移占用所有权后 | 151 项定向通过，19 次锁等待。新增的 1 项为字节码边界检查。 |

各通过关卡均为 0 失败、0 错误、0 跳过。定向关卡命令与选择范围如下，3C-1 的组合不包含 ShippingRefundInterlockTest。

~~~bash
scripts/test-order-phase1-mysql.sh -- mvn -B -ntp -pl ecommerce-order -am \
  -Dtest=OrderBaselineMySqlTest,OrderCheckoutTransactionTest,OrderLifecycleTransactionTest,OrderAfterSalesTransactionTest,OrderFulfillmentTransactionTest,ShippingEvidenceTransactionTest,ShippingRefundInterlockTest,OrderFulfillmentTest,AfterSaleServiceTest,ShippingEvidenceTest,OrderModuleBoundariesTest \
  -Dsurefire.failIfNoSpecifiedTests=false clean test
~~~

使用脚本启动的一次性 MySQL，镜像标签为 mysql:26.10.0.1，SELECT VERSION() 返回 26.10.0。脚本载入项目 DDL 和原迁移，用临时账号和 sandbox token 验证 MySQL 来源，并清理容器。Spring 测试启用真实 MyBatis 和实际事务代理。独立观察连接核对提交与回滚，latch 及 performance_schema.data_lock_waits 协调原竞争。环境变量由脚本设置，含 ORDER_PHASE1_MYSQL_PORT、ORDER_PHASE1_MYSQL_USER、ORDER_PHASE1_MYSQL_PASSWORD、ORDER_PHASE1_MYSQL_TOKEN 以及独立 Outbox 测试库对应变量。

## 实际所有权和运行证据

### ShippingEvidence

接口为 reconcileClaimsAndCheckShipping(Long)、reconcileClaimsAndCheckOtherShipping(Long, String)、releaseExpired(Long)。原 Reaper 算法迁入包内 ShippingEvidenceService，后者同时提供唯一 ClaimCleanup。核实端无事务注解。买家资格独立提交原条件确认或删除，原申请、人工退款、退款重试、结果和占用路径继续在各自已有事务内调用。人工过期释放和定时入口均沿用无自建事务。人工入口还核实确认后的托管记录，定时入口只按到期、订单 ID、发货号排序取 100 条，单条异常后继续。保留调度键 after-sale.shipping-claim-cleanup-ms 和默认 60000ms。

- 既有测试验证已有物流时确认占用且跳过仓储，仓储同意时删除，拒绝时确认保护，已确认托管且仓库已出库但无物流报 E25。
- 新增测试验证物流异常、非 200、空响应、空数据和缺行，仓储异常、非 200、空响应和空数据，以及托管缺 shippingId。每条错误路径继续抛出原异常并保留占用，非托管路径跳过仓储。
- 有效占用查询保持 expires_at IS NULL OR expires_at > NOW()，过期查询保持 expires_at <= NOW()。实测未来占用短路、人工释放只处理到期记录、相同到期时刻按发货号处理，并通过受控仓储按 101、102、103 观察调用顺序。当前发货号在其他占用检查中跳过，重复占用时续期且保留 shipping_id。
- 观察连接在过期列表读完后移走目标记录。存在物流时 confirmExpired 实际影响 0 行，原资格仍返回不可申请。无证据时 releaseExpired 实际影响 0 行，最终普通读决定可申请。条件 SQL 及最终分支沿用。
- 申请在同一连接内执行订单 FOR UPDATE、过期占用 DELETE 和 case INSERT。DELETE 和 INSERT 各影响 1 行，插入后注入异常，独立连接看见原过期占用及零 case。受控仓储仍记录 1 次撤销调用。这个用例证明本地事务无法撤回已发出的调用，仓储服务的真实持久化结果未做网络联调。

### RefundShippingInterlock 与占用事务

[退款互斥](../ecommerce-order/src/main/java/com/ecommerce/order/aftersale/interop/RefundShippingInterlock.java) 仅暴露 blocksShipping(Long orderId, String manualRefundKey)。调用方持有订单锁。有 key 时返回冲突，否则原 CASE FOR UPDATE 读取 PENDING 或 REFUNDING。该组件只依赖 AfterSaleMapper，沿用调用方连接，无远程调用、状态写入或 Outbox 写入。

[占用实现](../ecommerce-order/src/main/java/com/ecommerce/order/fulfillment/OrderFulfillmentClaims.java) 的 claim 持有原 REQUIRED。代理下 SQL trace 顺序为订单 WHERE id = ? FOR UPDATE，随后 existsOtherForOrder、findExpiredForOrder、再次 existsOtherForOrder，必要时 case WHERE order_id = ? FOR UPDATE，最后插入或续期。同一事务的 SQL 使用同一连接。已存在人工退款 key 时非命中占用分支共 4 条 SQL，跳过 case 和 claim。已存在其他有效占用时 E06 优先，只执行订单锁和有效占用检查。证据失败发生在 case 锁之前，保留原异常和业务键。PENDING、REFUNDING 阻止占用并返回 E13。REJECTED、FAILED 允许，按原顺序锁 case。人工退款存在不同 key 时 E24 保持原短路，无 case 锁或事件。

一次实际 Claims 插入的 SQL trace 摘要（连接标识为测试 JDBC 对象，用于识别一次事务内的复用）。

~~~text
tx=true conn=77d0a492 OrderMapper.selectList WHERE deleted=0 AND (id = ?) FOR UPDATE
tx=true conn=77d0a492 ShippingClaimMapper.existsOtherForOrder
tx=true conn=77d0a492 ShippingClaimMapper.findExpiredForOrder WHERE order_id = ? AND expires_at <= NOW() ORDER BY expires_at, shipping_no
tx=true conn=77d0a492 ShippingClaimMapper.existsOtherForOrder
tx=true conn=77d0a492 AfterSaleMapper.selectList WHERE (order_id = ?) FOR UPDATE
tx=true conn=77d0a492 ShippingClaimMapper.claim
conn=77d0a492 ShippingClaimMapper.claim=1
~~~

确认 SQL 按复合键置 expires_at=NULL。未确认释放仍要求 expires_at IS NOT NULL，取消释放仍要求 managed=TRUE。原占用 INSERT 的 ON DUPLICATE KEY UPDATE 只续期，保护已确认的 NULL 和原 shipping_id、managed。上述三个直接操作无自建事务，原确认与释放竞争仍观察到确认影响 1 行、等待后的释放影响 0 行。

| 原双向竞争 | 最终结果 |
| --- | --- |
| 发货占用先于售后 | 占用 1 行，售后申请 E10，无 case、无事件 |
| 售后先于发货占用 | case 1 行，占用 E13，没有占用 |
| 发货占用先于人工退款 | 占用 1 行，人工退款 E23，拒绝凭证 1 行 |
| 人工退款先于发货占用 | 原退款 key、1 条退款请求，发货占用 E13 |

三次提取后的定向回归均保留四条竞争和完整 19 条锁等待。人工超额退款专项执行两次同键请求，均返回 40010023。独立连接看到唯一 manual-refund-rejected 行，状态 2（SENT），退款业务键未写入，原 Publisher 查询不纳入该行。AfterSaleService.requestManualRefund 的 REQUIRED + noRollbackFor=RejectedManualRefund 仍由原 Spring 代理执行。

## 变更文件与契约

以下生产路径相对 ecommerce-order/src/main/java/com/ecommerce/order，测试路径相对 ecommerce-order/src/test/java/com/ecommerce/order。

| 范围 | 文件 | 变更 |
| --- | --- | --- |
| 生产 | aftersale/interop/RefundShippingInterlock.java | 新增，按原顺序检查退款 key 和锁读 case |
| 生产 | fulfillment/evidence/ShippingEvidence.java | 新增，明确有副作用的证据 API |
| 生产 | service/ShippingClaimReaper.java → fulfillment/evidence/ShippingEvidenceService.java | 实现迁移与重命名，原生产类移除 |
| 生产 | fulfillment/OrderFulfillmentClaims.java | 原适配器成为占用所有者 |
| 生产 | service/AfterSaleService.java | 去除占用持久化的四个方法，接入证据与互斥能力 |
| 测试 | fulfillment/ShippingEvidenceTransactionTest.java、fulfillment/ShippingRefundInterlockTest.java | 新增 15 + 7 项真实 MySQL 用例 |
| 测试 | service/ShippingClaimReaperTest.java → fulfillment/evidence/ShippingEvidenceTest.java | 原 4 项证据单测迁移 |
| 测试 | fulfillment/evidence/ShippingEvidenceFixture.java | 提供原调度测试使用的包内真实证据实现 |
| 测试 | fulfillment/OrderFulfillmentTest.java、service/AfterSaleServiceTest.java | 原 REFUNDING 互斥单测随职责迁移，调度测试继续验证原配置和错误后继续 |
| 测试 | aftersale/OrderAfterSalesTransactionTest.java、baseline/OrderBaselineMySqlTest.java、baseline/OrderMySqlFixture.java | 保留原断言，更新事务所有者和四个竞争的实际 Claims 入口，扩展 Feign 响应夹具 |
| 测试 | architecture/OrderModuleBoundariesTest.java | 新增内部依赖方向检查 |
| 文档 | design-07-order-deep-modules.md、phase-3c-order-deep-modules-report.md | 同步实施、验收及风险 |

Spring 测试证实一份售后事务代理继续提供主接口、Manual 和 Outcomes，Claims 上只有 claim 具备事务属性，Events 仍通过旧 advance 事务代理，证据及互斥均未自建事务。字节码检查限制 Claims 只使用售后发布的互斥能力，AfterSaleService 通过 ShippingEvidence 使用履约核证，未形成循环。调度、Controller、消费者接线沿用 Phase 3B 的窄接口。Java 生产、测试、SPI 和调度引用已检查，原 ShippingClaimReaper 类已无运行入口。

39 条 HTTP 路由、36 份冻结 HTTP 样本、9 个 MQ topic 的既有存储与 wire 样本在正式套件执行。路径、参数、权限、错误码、Feign 路径、消息 topic/group/payload 和原 AfterSale 响应类型由原入口及冻结契约保持。当前仍保留 OrderService 的 25 个声明及原使用方。另按 Java token 对照原核证、占用和售后业务方法，除协作接线、互斥谓词的提取和方法名调整外，原方法体保持一致。

## 正式验收

~~~bash
scripts/test-order-phase1-mysql.sh -- bash -e -c '
  mvn -B -ntp -pl ecommerce-order -am test
  mvn -B -ntp -pl ecommerce-gateway -am test
  mvn -B -ntp -fae clean test
  mvn -B -ntp -Dmaven.test.skip=true package
'
~~~

| 命令 | Phase 3B | Phase 3C |
| --- | ---: | ---: |
| 订单 reactor | 486（订单 265） | 509（订单 288） |
| 网关 reactor | 90 | 90 |
| 全仓 clean test | 1177 | 1200 |
| 分步 package | BUILD SUCCESS | BUILD SUCCESS |

三次正式测试均为 **0 失败、0 错误、0 跳过**。订单 reactor 和全仓各记录 19 次原真实 InnoDB 锁等待。净增 23 项，证据 15、互斥 7、字节码约束 1。原 Reaper 4 项单测和原 REFUNDING 互斥单测仅迁移，原代理核验更新所有者后继续执行。package 按 CI 原命令跳过测试编译和执行，由前一独立步骤承担测试。

阶段日志目录为本机 /tmp/ecommerce-order-3c.FPAB8c，包含 baseline-*、evidence-old-rerun.log、evidence-gate.log、interlock-old.log、interlock-gate.log、claims-gate.log 和 final-*，以及第一次夹具失败的 evidence-old.log。**Phase 3C 实施验收通过，等待人工 Code Review。**

## 独立回滚和未验证项

本阶段以 6ce7f42 为独立回滚点。可整体撤销本报告列出的 Phase 3C 代码、测试与设计增量，恢复 AfterSaleService 负责原占用方法、原 ShippingClaimReaper 负责核实和清理、Claims 恢复无事务适配器。回滚后用同一隔离脚本重跑 3B 基线，并核对 19 条锁等待及冻结契约。无迁移脚本或业务数据回补步骤。

真实网关网络、实际跨服务 Feign 与 Broker 联调，以及远程执行但应答丢失、JDBC 提交失败等窗口仍未执行。库存幂等有源码和替身测试，实际库存数量未做跨服务重放验证。已知单次 clean verify 的 Saga 类路径问题沿用 CI 分步构建。隔离 MySQL 套件尚未成为 CI 强制门槛。

进入 Phase 4 需要 Phase 3C 人工 Code Review、独立提交及另行授权。届时以本阶段冻结契约、阶段前后一致的 19 条锁等待、原拒绝凭证和真实代理为复跑基线，另行清点旧 OrderService、Outbox 运维路径和现有测试调用。

## Git 工作区与 diff --stat

HEAD 仍为 6ce7f42，索引为空。原三个未跟踪项没有纳入本阶段。下列统计用临时索引纳入新增文件并识别移动，实际索引未写入。变更仅涉及本报告列出的订单生产代码、测试和两份文档。

~~~text
 docs/design-07-order-deep-modules.md                                   |  39 +++---
 docs/phase-3c-order-deep-modules-report.md                             | 181 +++++++++++++++++++++++++
 .../com/ecommerce/order/aftersale/interop/RefundShippingInterlock.java |  33 +++++
 .../java/com/ecommerce/order/fulfillment/OrderFulfillmentClaims.java   |  49 +++++--
 .../com/ecommerce/order/fulfillment/evidence/ShippingEvidence.java     |  19 +++
 .../evidence/ShippingEvidenceService.java}                             |  55 +++++---
 .../src/main/java/com/ecommerce/order/service/AfterSaleService.java    |  53 ++------
 .../com/ecommerce/order/aftersale/OrderAfterSalesTransactionTest.java  |  27 ++--
 .../com/ecommerce/order/architecture/OrderModuleBoundariesTest.java    |  25 ++++
 .../test/java/com/ecommerce/order/baseline/OrderBaselineMySqlTest.java |   9 +-
 .../src/test/java/com/ecommerce/order/baseline/OrderMySqlFixture.java  |  12 +-
 .../java/com/ecommerce/order/fulfillment/OrderFulfillmentTest.java     |  48 ++++++-
 .../ecommerce/order/fulfillment/ShippingEvidenceTransactionTest.java   | 237 +++++++++++++++++++++++++++++++++
 .../com/ecommerce/order/fulfillment/ShippingRefundInterlockTest.java   | 157 ++++++++++++++++++++++
 .../ecommerce/order/fulfillment/evidence/ShippingEvidenceFixture.java  |  17 +++
 .../evidence/ShippingEvidenceTest.java}                                |  40 +++---
 .../test/java/com/ecommerce/order/service/AfterSaleServiceTest.java    |  30 ++---
 17 files changed, 892 insertions(+), 139 deletions(-)
~~~
