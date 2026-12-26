# 候选方案 07 · Phase 2 Checkout 实施与验收报告

Phase 2 将普通下单、结算恢复和购物车清理迁入 Checkout，秒杀消费者通过独立的秒杀输入接口使用同模块中的既有创建逻辑。新增专项用例先在旧生产实现通过，再用于验证抽取后的事务所有权和契约。

## 1. Git 基线及 Phase 1 前置核查

`master` 起点为 `3b9fdc9c96a226c235f6edf72533bfb7ed992dbb`，与本地 `origin/master` 一致。该独立 Phase 1 提交的父提交是 `c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f`。开始时已跟踪文件与暂存区干净。本地未跟踪的 `.openidea/.gitignore`、架构审查 HTML 和 Phase 0 报告保留。

对照 Phase 1 提交与父提交核查了 Controller、查询模块、内部投影、商家隔离、两条共用 Mapper 条件和异常映射。Controller 的物流类型导入为响应 DTO。查询与内部投影没有依赖旧 OrderService。测试迁移保留业务断言，36 份 HTTP 和 9 份 wire JSON 对照 Phase 0 原始捕获，存储样本和路由集合也沿用冻结基线。Phase 1 生产变更均在其报告列明的订单范围。真实隔离基线复跑达到订单 169、全仓 1081，0 失败、0 错误、0 跳过，两个 Maven 步骤均成功。 [Phase 1 报告](phase-1-order-deep-modules-report.md) · [设计](design-07-order-deep-modules.md)

## 2. Checkout 新增测试在旧实现上的结果

使用原 Phase 1 的 Docker MySQL 脚本，先运行共享 MySQL 测试夹具上的旧生产实现。事务套件经旧 OrderService Spring 代理进入，购物车用例经旧 Java 入口执行，秒杀用例经旧事务 Bean 执行。运行命令如下。

```bash
scripts/test-order-phase1-mysql.sh -- mvn -B -ntp -pl ecommerce-order -am \
  -Dtest=OrderCheckoutTest,OrderCheckoutTransactionTest,OrderBaselineMySqlTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

旧生产实现最终 **38 通过**，含 23 项 Phase 1 MySQL 回归、11 项真实 Checkout 事务用例、4 项购物车/鉴权单测，0 失败、0 错误、0 跳过，共观测 10 次锁等待，其中两次来自新增唯一键竞争。初次试跑暴露了测试夹具的同名 reset 调用、观察 JDBC 事务绑定以及事务同步计数取样位置问题。调整夹具及断言后，以另一个自动提交连接核对数据可见性。并发明细快照按实际旧行为建立断言。生产模块在这轮通过后才移动。

## 3. 文件清单

`O/` 是 `ecommerce-order/src/main/java/com/ecommerce/order/`，`T/` 是对应的测试 Java 根。Phase 1 的隔离脚本、DDL、黄金资源、25 个旧接口声明、Saga 夹具及下游服务契约保留。

| 范围 | 文件 |
|---|---|
| 生产新增 | `O/checkout/OrderCheckout.java`、`O/checkout/OrderCheckoutImpl.java` |
| 生产移动 | `O/service/SeckillOrderCreationService.java` → `O/checkout/SeckillOrderCreationService.java` |
| 生产修改 | `O/controller/OrderController.java`、`O/consumer/SeckillOrderConsumer.java`、`O/service/impl/OrderServiceImpl.java` |
| 测试新增 | `T/checkout/OrderCheckoutTest.java`、`T/checkout/OrderCheckoutTransactionTest.java`、`T/checkout/OrderCheckoutFixture.java`、`T/baseline/OrderMySqlFixture.java` |
| 测试移动 | `T/service/SeckillOrderCreationServiceTest.java` → `T/checkout/SeckillOrderCreationServiceTest.java` |
| 测试修改 | `T/architecture/OrderModuleBoundariesTest.java`、`T/baseline/OrderBaselineMySqlTest.java`、`T/controller/OrderControllerTest.java`、`T/service/impl/OrderServiceFixture.java`、`T/service/impl/OrderServicePointsReservationTest.java` |
| 文档 | 更新 `docs/design-07-order-deep-modules.md`，新增本报告 |
| 其余删除 | 无。两个旧路径随文件移动退出。 |

基线类从 1416 行降为 881 行。共享夹具按原方式启动 Spring MVC、MyBatis、真实事务管理器和远程替身。原合同测试与断言继续在 `OrderBaselineMySqlTest` 中执行。新增 Checkout 用例位于两个独立类，共用锁等待和数据库安全检查。两个独立 DataSource 对象分别用于业务事务和观察者读取，观察者即使在业务回调期间也不读取事务未提交写入。

## 4. OrderCheckout 接口

- `OrderVO place(Long buyerId, CreateOrderRequest request)` 持有普通结算事务与响应。
- `OrderVO recover(Long buyerId, String requestId)` 通过买家详情入口装配完整视图。
- `Result<Void> cleanPurchasedCart(Long buyerId, String orderNo, List<CheckoutCartLine> lines)` 应用旧鉴权、数量和行选择规则，透传购物车结果。
- `OrderCheckout.SeckillIntake.accept(SeckillOrderMessage message)` 接受已定价消息，自有独立事务。 [生产接口](../ecommerce-order/src/main/java/com/ecommerce/order/checkout/OrderCheckout.java)

## 5. 普通与秒杀模块依赖

```mermaid
flowchart LR
  HTTP[OrderController] --> Ordinary[OrderCheckout]
  Legacy[旧 OrderService] --> Ordinary
  Consumer[SeckillOrderConsumer] --> Intake[SeckillIntake]
  Ordinary --> Common[Order / OrderItem Mapper · Outbox · Saga]
  Intake --> Common
  Ordinary --> Query[BuyerOrderDetails · OrderViews]
  Ordinary --> Feign[商品 · 优惠券 · 会员 · 购物车]
  Ordinary --> Release[CouponReleaseOutboxService]
```

普通与秒杀在同一模块下各有创建实现。旧兼容入口与 Controller 使用同一个普通实现 Bean。Checkout 调用既有窄查询接口，Queries 和 InternalApi 的依赖方向仍朝外部读侧适配器，无环。

## 6. 方法及 helper 迁移

| 原方法或 helper | 当前归属 |
|---|---|
| `createOrder` | `OrderCheckoutImpl.place`。旧公开方法无事务委托 |
| `getOrderByCheckoutRequest` | `OrderCheckoutImpl.recover`，调用 `BuyerOrderDetails.buyerDetail`。旧方法兼容委托 |
| `cleanPurchasedCartItems` | `OrderCheckoutImpl.cleanPurchasedCart`，调用 `BuyerOrderDetails.buyerDetailByNumber`。旧方法兼容委托 |
| `checkoutScope`、`existingCheckout`、`checkoutFingerprint`、`digest`、`generateOrderNo` | 随普通用例迁入，保留同一业务键、指纹和读取顺序 |
| `loadSkuSnapshots`、`snapshotItemName`、`formatSkuSpec` | 随普通用例迁入，继续用商品快照和原映射 |
| `verifyCoupon`、`releaseCouponIfCheckoutRollsBack`、`enqueueCouponReleaseQuietly` | 随普通用例迁入，原独立补偿 Bean 保留原位 |
| `reservePointsIfNeeded`、`calculatePointsDeduction`、`releaseReservedPointsQuietly`、`remoteBusinessException`、`PointsDeductionSnapshot` | 随普通用例迁入，保留两个原配置键、金额和错误码 |
| `SeckillOrderCreationService.create` 与 `validate` | 同一实现移至 Checkout，入口为 `SeckillIntake.accept`；消息校验和已定价逻辑保留 |

## 7. 事务边界

| 调用 | 重构前 | 重构后 |
|---|---|---|
| HTTP 普通下单 | Controller → 旧代理方法 `createOrder`，REQUIRED | Controller → Checkout 代理 `place`，REQUIRED |
| 旧 Java `createOrder` | 旧入口开启或加入事务 | 无注解兼容委托 → Checkout 代理开启或加入原事务 |
| 结算恢复、清车 | 无自建事务 | Checkout 两个读/清理方法无自建事务 |
| 秒杀 | Consumer → `create` 代理 REQUIRED | Consumer → `SeckillIntake.accept` 代理 REQUIRED |
| 券回滚补偿 | afterCompletion(ROLLED_BACK) → 独立 Bean REQUIRES_NEW | 相同传播与触发条件 |
| 支付、取消、过期、售后和履约 | 原事务 Bean | 使用原 Bean 和调用关系 |

测试确认两种 Checkout 入口 Bean 的代理、普通放单的 REQUIRED、旧方法无事务属性、恢复/清车无事务属性、旧入口确实经新代理发起写事务。外层事务回滚用例在方法返回后撤销全部创建写入，证明 REQUIRED 加入调用方事务。

## 8. 远程调用顺序与参数

普通首次下单先批查商品，再按需要验券。随后写订单、明细和 `order-created`，按需预留积分并写预留号，再注册券回滚回调、调用券 use。验券仍带买家、券 ID、真实金额和各商家小计。积分预留仍带订单号、`ORDER_DEDUCTION`、点数与 `reserve:<orderNo>`。券 use 带相同券 ID 与订单号。商品按 SKU 取可信 SPU、价格、图片和商家归属，快照落库时记录归属来源。金额断言覆盖优惠券后纯积分归零和既有比率/金额边界。首次及重放无物流摘要调用，恢复与清车复用买家详情的既有读取。

## 9. 幂等和真实唯一键竞争

| 场景 | 观察结果 |
|---|---|
| 同买家同结算号同指纹 | 非竞争重放返回同 ID、已存明细和券号，三张表各单份，商品与券远程仅首次调用 |
| 同买家换地址/券或不同买家复用结算号 | 同买家冲突为 40010020，冲突路径无额外远程调用。不同买家分别提交，生成不同订单号，各自可恢复 |
| 两个相同指纹首次请求 | 两个事务各初读未命中并尝试真实 INSERT，独立连接观察 InnoDB 锁等待。输方冲突后 `FOR UPDATE` 取得同一 ID，提交结果各一条 |
| 两个不同指纹首次请求 | 同样观测等待和加锁重读，输方 40010020。两组竞争均各查商品和验券两次，券 use 一次，无会员或物流调用 |
| 无结算号、真实单号冲突 | 在独立连接准备已占用的真实单号，旧 `DuplicateKeyException` 透出，无锁重读或下游调用 |
| 历史缺结算号/缺指纹 | 无结算号的普通请求分别创建。历史行有请求号但无指纹可恢复，再下单返回 40010020 |
| 秒杀 | 同订单号、同买家同指纹重放无重复写，换指纹抛原 IllegalStateException，原价落库 |

**既有缺陷**。默认隔离级别下，并发同指纹输方锁定读看得到赢家订单，紧接着的普通明细读取可能仍处在初次查询建立的快照，因此本次成功响应可能为空明细。后续新事务的重放返回完整明细。抽取前真实数据库已复现。Phase 1 之前的实现也用同样的 `FOR UPDATE` 订单重读和普通明细查询，Phase 2 保留并回归此行为。

## 10. 原子性

常规下单订单、明细、Outbox 与积分预留号 UPDATE 的 SQL trace 在同一实际连接、同一事务。另一个连接在积分预留时看到订单、明细和 `order-created` 均未提交，成功返回后各一条。普通回滚沿用 Phase 1 故障注入测试，秒杀新增在真实 Outbox INSERT 后注入异常并核对订单、明细与 Outbox 没有额外行。既有秒杀取消仍验证唯一库存释放事件。

## 11. 优惠券与积分补偿

测试在券 use 发出时观察到新增事务同步登记。方法体返回业务失败时原异常透出，积分同步 release 使用已保存预留号与 `release:<orderNo>:ORDER_CREATE_FAILED`。模拟积分 release 异常仍保留原错误，且券释放记录走独立连接及独立事务。模拟券释放写入失败时其独立事务回滚，原业务错误继续返回。外层在普通入口已返回后触发回滚时，券补偿仍发生，积分没有走方法体异常的同步释放。JDBC 提交响应丢失、远程超时且远端已落账仍未模拟，实际业务窗口保留。

## 12. 首次、重放、恢复和清车

首次返回空明细及原金额/收货快照。已提交订单常规幂等重放有已存明细，恢复包含完整买家详情和既有物流摘要。清车仍只允许买家按单号访问，取消或退款订单直接成功。按 SKU 聚合实购数量，每个 SKU 采用请求中的首条购物车行并按实购限量，保留行 ID 和快照。测试覆盖资格、重复 SKU、超限、非购买 SKU、下游 Result 和 Feign 5xx/传输异常的既有降级。

## 13. HTTP 与 MQ 黄金样本

现有 39 条路由逐项比对 Spring MVC 映射，36 份 HTTP 黄金响应验证精确业务码、结构及字段类型。原有 9 个 MQ topic 的存储和本地 RocketMQ wire 转换全部通过，SENT 退款拒绝记账仍独立核对。样本文件与 Phase 1 提交逐字一致。网关原路由与权限合同继续执行。Broker 实际收发不在本地 wire 验证内。

## 14. 架构检查及 Spring 装配

字节码检查控制器的 Mapper/Feign 依赖、Queries 与 InternalApi 到 Checkout 及旧 OrderService 的反向依赖、Checkout 到控制器及旧 OrderService 的反向依赖、既有 Publisher 和六个消费者。Spring BeanFactory 禁止循环依赖，通过实际装配验证普通 Checkout 与秒杀输入各一实例、路由唯一、旧入口事务迁移真实生效。

## 15. 测试与构建结果

使用原脚本创建隔离测试库，以下命令顺序运行。预检基线与迁移后正式验收使用相同环境。测试数按各模块 Surefire 汇总行计算。

```bash
scripts/test-order-phase1-mysql.sh -- bash -e -c '
  mvn -B -ntp -pl ecommerce-order -am test
  mvn -B -ntp -pl ecommerce-gateway -am test
  mvn -B -ntp -fae clean test
  mvn -B -ntp -Dmaven.test.skip=true package
'
```

| 正式验收命令 | 实际结果 |
|---|---|
| `mvn -B -ntp -pl ecommerce-order -am test` | **407 项通过**，含订单 **186**、隔离订单测试 **35**、common 隔离 Outbox **20**。真实 MySQL 观察到 **10 次**锁等待。 |
| `mvn -B -ntp -pl ecommerce-gateway -am test` | **90 项通过**，含网关 **32**。 |
| `mvn -B -ntp -fae clean test` | **1098 项通过**，其中订单 **186**，再次观察到 10 次锁等待。 |
| `mvn -B -ntp -Dmaven.test.skip=true package` | **BUILD SUCCESS**，按命令约定跳过测试编译及执行。 |

三次正式测试均为 0 失败、0 错误、0 跳过。Phase 1 的 169 个订单测试全部保留，新增 11 个 Checkout 数据库行为用例、1 个 Spring 事务所有权与兼容委托用例、4 个清车和鉴权用例、1 个字节码边界用例。订单与全仓均净增 17。移位或调整接线的旧测试不重复计数。事务与合同定向回归 **62 项通过**。完整本地日志目录为 `/tmp/ecommerce-order-phase2.bDmJTs`。

## 16. 未执行项与技术债

- 隔离 MySQL 依然由现有脚本启用，CI 尚未强制要求运行。共享夹具分离后基线测试仍较长。
- 单次 `clean verify` 的 Saga 类路径问题仍按已批准分步命令绕开，Saga 测试本身在验收中运行。
- 实际 JDBC commit 失败、提交响应丢失、远端写成功但 Feign 超时以及其后的积分补偿窗口未覆盖。上述方法体异常与外层回滚测试仅证明对应路径。
- 并发首次请求同指纹时的明细快照行为见 §9。真实网关网络、Feign 外部服务及 RocketMQ Broker 联调未执行。

## 17. Phase 2 独立回滚

按 §3 回退 Phase 2 的生产接线和两个移动文件，恢复原 Checkout 生产代码位置和旧事务入口。针对测试，恢复共享夹具对旧 Bean 的接线，把新增专项测试切回旧入口。Phase 2A 已验证该组合。也可整体移除 Phase 2 增量并运行 Phase 1 的原验收脚本。回滚只涉及应用版本及测试，不需要数据迁移或消息变更。工作区其他未跟踪文件可继续保留。

## 18. Git diff --stat

统计以独立 Phase 1 提交为基线，临时索引纳入未跟踪的本轮文件，实际暂存区保持空。

```text
 docs/design-07-order-deep-modules.md                                   |  16 +-
 docs/phase-2-order-deep-modules-report.md                              | 188 +++++++++++++
 .../src/main/java/com/ecommerce/order/checkout/OrderCheckout.java      |  21 ++
 .../src/main/java/com/ecommerce/order/checkout/OrderCheckoutImpl.java  | 593 +++++++++++++++++++++++++++++++++++++++
 .../order/{service => checkout}/SeckillOrderCreationService.java       |   7 +-
 .../main/java/com/ecommerce/order/consumer/SeckillOrderConsumer.java   |   6 +-
 .../src/main/java/com/ecommerce/order/controller/OrderController.java  |  11 +-
 .../main/java/com/ecommerce/order/service/impl/OrderServiceImpl.java   | 467 +-----------------------------
 .../com/ecommerce/order/architecture/OrderModuleBoundariesTest.java    |  10 +
 .../test/java/com/ecommerce/order/baseline/OrderBaselineMySqlTest.java | 577 ++-----------------------------------
 .../src/test/java/com/ecommerce/order/baseline/OrderMySqlFixture.java  | 579 ++++++++++++++++++++++++++++++++++++++
 .../test/java/com/ecommerce/order/checkout/OrderCheckoutFixture.java   |  46 +++
 .../src/test/java/com/ecommerce/order/checkout/OrderCheckoutTest.java  | 126 +++++++++
 .../com/ecommerce/order/checkout/OrderCheckoutTransactionTest.java     | 578 ++++++++++++++++++++++++++++++++++++++
 .../order/{service => checkout}/SeckillOrderCreationServiceTest.java   |   6 +-
 .../test/java/com/ecommerce/order/controller/OrderControllerTest.java  |  10 +-
 .../java/com/ecommerce/order/service/impl/OrderServiceFixture.java     |   7 +-
 .../order/service/impl/OrderServicePointsReservationTest.java          |  26 +-
 18 files changed, 2225 insertions(+), 1049 deletions(-)
```

## 19. Phase 3A 前置条件

等待人工 Code Review。获独立授权后，以完成验收的 Phase 2 版本复跑原支付消费者的事务外预读与事务内锁、支付与超时/取消的并发、逐单超时和补偿事件；锁等待、39 路由以及现有 MQ 合同均作为迁移门槛。
