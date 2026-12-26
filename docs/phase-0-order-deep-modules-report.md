# 候选方案 07 · Phase 0 基线核对与验证报告

**结论**：Phase 0 已完成，具备提交 Phase 1 人工评审的基线。Phase 1 未获授权、未开始。 [修订后的详细设计](design-07-order-deep-modules.md)

## 1. Git 基线与设计修订

重新核对本地 `master` HEAD 为 `c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f`，与本地 `origin/master` 引用一致。开始时无已跟踪或已暂存改动；已有未跟踪 `.openidea/.gitignore`、架构审查 HTML、上轮设计 Markdown。架构审查 HTML 的 blob 为 `f8526428b38ec75637330cb7f30ca573498c171a`，未改动。原详设已留临时快照供比较。

方案 01 现有 Phase 1 已合并：common `OutboxLease` 与完成 CAS 已落地，订单仍使用原有 Publisher，只有 SEND_OK 置发送成功；公共重试白名单与重置行为已经改变。未发现统一 Relay、TopicRegistry 或 RocketMQ adapter。原评审基线 `33f5c6b..c4cdfbb` 对订单模块仅改 Publisher 及其测试、管理端校验测试。 [方案 01 实施报告](phase-1-outbox-relay-report.md)

| Review 项 | 本次修订 |
|---|---|
| P1-01 | 详设 §8.1 逐项定义所有者、调用方向、事务和副作用，移除通用 support 包。OrderViews 对首次、重放、买家、商家使用明确语义；历史归属继续各走原规则。 |
| P1-02 | §6.1 标明 Lifecycle、Fulfillment、AfterSales 的状态、条件更新、锁、Outbox 与禁止职责；无集中状态机。 |
| P1-03 | §8.1 使用 `reconcileClaimsAndCheckShipping(Long orderId)` 命名，显式标注物流查询、仓储写调用、条件更新/删除及不可用行为，禁止包装 readOnly。 |
| P1-04 | §10 划分 3A、3B、3C，各自接线、测试、回滚；3C 真实数据库并发门槛失败则保留原实现。 |
| P1-05 | §8.2 先采集原实体、空值和 Page 的真实 HTTP 再比较候选 CaseView；当前未替换或证明候选兼容。 |
| P2-01 | §11 定义独立 MySQL、实际 Spring 代理、固定夹具、确定性栅栏、无测试外层事务、进 CI 与跳过规则。 |

## 2. 源码及契约核对

- **25 个 OrderService 方法声明，24 个名字**。三参 `listByUser` 无生产调用；生产直接依赖者仍为 OrderController、AdminOrderController、BuyerLogisticsController、AfterSaleController、OrderPaidConsumer、OrderExpiryJob。库存预留消费者另直接写 Mapper。七个原事务方法及其使用者和详设相同。 [方法迁移矩阵](design-07-order-deep-modules.md#3-orderservice-完整方法迁移矩阵)
- **39 个 HTTP 方法+路径**与源码注解集合逐项一致（15+8+1+15）。权限、参数、响应和本地/远程依赖以详设第 4 节为基准。本次 HTTP 实测不经过网关。 [HTTP 矩阵](design-07-order-deep-modules.md#4-http-迁移矩阵)
- 原有事务及锁，包括支付预读→事务内加锁、售后/占用争同一订单锁、退款拒绝 noRollbackFor、券释放 REQUIRES_NEW，都在下述执行中观察到。差异主要为新增的运行证据：售后 GET 可实际写占用并调用撤销，HTTP 和存储 JSON 中的 Long 字符串在 MQ wire 可以是数字；另外有第 3 节的本地 DDL 注释和列序差异。未发现需重画方法或路由矩阵的源码变化。

| 消费者 | topic | group（实际应用名展开） |
|---|---|---|
| OrderPaidConsumer | order-paid | ecommerce-order-order-paid |
| StockReservedConsumer | order-stock-reserved | ecommerce-order-stock-reserved |
| ShippingDispatchedConsumer | shipping-dispatched | ecommerce-order-shipping-dispatched |
| OrderDeliveredConsumer | order-delivered | ecommerce-order-order-delivered |
| AfterSaleRefundedConsumer | order-refunded | ecommerce-order-after-sale |
| SeckillOrderConsumer | seckill-order | ecommerce-order-seckill-order |

| 调度入口 | 参数和验证范围 |
|---|---|
| `OrderExpiryJob.closeExpiredOrders` | 缺省 30000ms，200 项，逐单异常隔离。直接执行了原方法，没有启动真实调度。 |
| `ShippingClaimReaper.cleanup` | 缺省 60000ms，按到期查询最多100项，逐条核证。探针执行其业务核证方法，未启动周期任务。 |
| `OrderOutboxPublisher.publishPending` | 5000ms、batch 50，逐条领取。直接调用并执行真实消息转换，producer 回执使用替身。 |

## 3. 实际 DDL 和索引

在现有本地 `ecommerce-mysql` 开发库仅执行 `SELECT DATABASE(), VERSION(), @@session.time_zone, @@transaction_isolation` 及五表的 `SHOW CREATE TABLE`、`SHOW INDEX`。写入均在另一临时容器。两套 MySQL 均为 26.10.0、REPEATABLE-READ、会话时区 SYSTEM。五表均 InnoDB，索引列序、唯一性与可见性一致。开发与隔离库的 `order` 存在列顺序、4 个字段注释（total_amount、original_amount、coupon_discount_amount、user_coupon_id）差异，列类型、空值和默认值一致。其余四表的 CREATE TABLE 相同。忽略数据量相关的 cardinality；未据此推断生产计划。

| 表 | 核对到的索引和定义 |
|---|---|
| `order` | PK(id)，唯一 uk_order_no(order_no)，唯一 uk_order_checkout(user_id,client_request_id)，idx_user_id(user_id)，idx_status(status)，idx_order_expiry(status,created_at,id)。client_request_id 可空，库存确认、待退款、人工退款 key 字段存在。 |
| order_item | PK(id)，idx_order_id(order_id)，idx_order_no(order_no)，idx_order_item_merchant(merchant_id,order_id)。merchant_id 可空，merchant_scope_recorded NOT NULL 默认 false。 |
| order_after_sale | PK(id)，唯一 uk_after_sale_order(order_id)，idx_after_sale_merchant_status(merchant_id,status,id)。refund_attempt 默认0。 |
| order_shipping_claim | PK(order_id,shipping_no)，idx_shipping_claim_expiry(expires_at)。NULL expiry 表示已确认。 |
| message_outbox | PK(id)，idx_outbox_status_retry(status,next_retry_at)，idx_outbox_aggregate(aggregate_type,aggregate_id)。秒级时间；没有唯一聚合业务键，仍需订单锁和业务防重。 |

## 4. 隔离环境、复现与执行

本次证据目录为 `/tmp/ecommerce-order-phase0.C1RySx/`。 [临时探针 Java](/tmp/ecommerce-order-phase0.C1RySx/OrderPhaseZero.java) · [隔离建库脚本](/tmp/ecommerce-order-phase0.C1RySx/bootstrap.sh) · [SQL 与验证日志](/tmp/ecommerce-order-phase0.C1RySx/probe.log)

- 独立容器 `mysql:26.10.0.1`，tmpfs、随机回环端口（本次 32769），用临时密码。按项目 `docs/init.sql` 和 member-init/member-phase2a-init、order-points-reservation、buyer-after-sale、commerce-consistency、checkout-operations、order-coupon-checkout、fulfillment-refund-integrity、seckill-stock-release、transactional-outbox 初始化。另建独立 `outbox_phase1_test` 供全仓中既有 common 测试启动。订单探针校验回环随机端口及独立库标记。测试先清临时库的 fixture 行，结束销毁容器，不写现有开发库。
- 使用真实业务 Bean、Spring `@EnableTransactionManagement` 代理、JdbcTransactionManager、MyBatis 生产 mapper/MetaObjectHandler/拦截器，外部 Feign 使用可控替身。调用后用其他 JDBC 连接核对持久化结果；测试不套外层事务。通过 Latch 在实 SQL 和提交之间协调，独立会话查询 MySQL `performance_schema.data_lock_waits` 确认等待再放行，无并发 sleep。使用固定创建时点与 paidAt 避免不确定时钟边界。
- HTTP 使用实际四个 Controller、生产 JsonMapper 与 common advice 的 MockMvc。MQ 使用实际 Publisher、Template 和转换器，只有发送端 ACK 替身；没有起真实服务网关、仓储或发送给 Broker。

```bash
probe_dir=/tmp/ecommerce-order-phase0.C1RySx
docker run --rm -d -p 127.0.0.1::3306 --tmpfs /var/lib/mysql:rw,size=1g \
  -e MYSQL_ROOT_PASSWORD=local_phase0_fixture_mysql -e MYSQL_ROOT_HOST=% mysql:26.10.0.1 \
  > "$probe_dir/container.id"
bash "$probe_dir/bootstrap.sh" "$probe_dir"
mvn -B -ntp -pl ecommerce-order -am test

# java.class.path 来自订单 Surefire XML。先复制 reactor 的 classes/test-classes
# 到探针目录，再指向副本，避免随后 clean 删除依赖；现有 classpath 文件已处理。
CP=$(cat "$probe_dir/classpath")
javac -proc:none -cp "$CP" -d "$probe_dir/classes" "$probe_dir/OrderPhaseZero.java"
java -Duser.timezone=UTC -cp "$probe_dir/classes:$CP" OrderPhaseZero \
  "$(cat "$probe_dir/port")" "$probe_dir/samples"

export OUTBOX_PHASE1_MYSQL_URL="jdbc:mysql://127.0.0.1:$(cat "$probe_dir/port")/outbox_phase1_test"
export OUTBOX_PHASE1_MYSQL_USER=root OUTBOX_PHASE1_MYSQL_PASSWORD=local_phase0_fixture_mysql
mvn -B -ntp -fae clean test
mvn -B -ntp -Dmaven.test.skip=true package
docker stop "$(cat "$probe_dir/container.id")"
```

## 5. 事务与并发结果

临时探针 **18 组通过**：14 组数据库验证（其中四组竞争做双方向 8 次）、3 组 HTTP 样本和 1 组 Publisher/wire 验证。事件数为实际持久化行，不等于真实交付次数。

| 要求 | 实际执行和结果 |
|---|---|
| 1 支付与取消竞争 | **双方向通过**。支付先提交时 PAID(1)、推荐 1、取消 0，取消输 CAS 返回 E02(40010002)。取消先提交时 CANCELLED(4)、取消 1、迟到补偿 1、推荐 0。支付锁单有 FOR UPDATE，更新 WHERE 限 `deleted=0 AND id=? AND status=?`。 |
| 2 支付与超时关闭 | **双方向通过**。超时先赢时 CANCELLED，取消 1、补偿 1；迟到 MQ 的 paidAt 本身仍在期限内，已取消分支照常补偿。支付先赢时 PAID、推荐 1、取消 0，过期 CAS 无操作。 |
| 3 发货占用与售后 | **双方向通过**。占用先赢留 claim 1、case 0、事件 0，申请 E10；申请先赢留 case 1、claim 0，占用 E13。两者实际等待同一订单行锁。 |
| 4 发货占用与人工退款 | **双方向通过**。退款先赢写 manual_refund_key、退款请求 1、claim 0，claim E13；占用先赢留 claim 1，退款 E23，提交 SENT 拒绝凭证 1。 |
| 5 订单、明细、Outbox | **通过**。成功三表各提交 1；另一请求在三条真实 INSERT 成功后注入异常，三表仍各 1。每个请求的三条 INSERT 使用同一实际事务连接。 |
| 6 人工退款拒绝 | **通过**。重复超额请求两次均 E23；另起查询只见 SENT 拒绝记录 1，无 manual_refund_key。HTTP 是 200/业务 E23，状态查询为 REJECTED。 |
| 7 优惠券回滚补偿 | **通过**。在订单、明细、创建事件写入后模拟 coupon.use 失败，三项均回滚，券释放行 1 保留。原创建和补偿分别处于真实事务、不同连接。 |
| 8 支付预读与锁 | **通过**。原 Consumer 先以 `tx=false` 查订单号，再经实际 Bean 代理以 `tx=true` 执行 FOR UPDATE，状态更新与推荐同时提交。 |
| 9 到期逐单事务 | **通过**。事务外按 status/cutoff、created_at/id、limit 扫描。首单 Outbox INSERT 前注入故障，首单 PENDING；次单独立提交 CANCELLED，取消消息仅次单 1。 |
| 10 售后资格证据核实 | **通过**。物流证据不可用时异常传播，claim 保留、未调用仓库。物流为零且仓储可撤销时调用仓储、删除过期 claim 后允许申请；仓库已出库则确认 claim 并阻止售后。观测到 `tx=false` 的占用 DELETE/UPDATE，仓储调用只在替身执行。 |

日志包含实际 SQL 模板、连接标识、事务标志与影响行数。关键 SQL 还包括 `order_shipping_claim` 的 INSERT/ON DUPLICATE 30 分钟续租、按 id/shippingNo/到期条件确认与删除，以及 Outbox 批量 UPDATE 的 aggregate_type/topic/status 条件。不存在以模拟 mapper 结果代替真实 SQL 的情况。

## 6. HTTP 与 MQ 黄金样本

**实际执行**：36 份 HTTP 响应，原始 JSON 见附录 A；36 是用例数量，包含同一地址的多个分支，不能推定所有 39 路由都已实测。覆盖普通结算首次空明细、幂等重放已存明细、结算恢复；支付、会员、发货、评价投影和混合历史商家视图；买家列表/详情、物流摘要失败与轨迹两种错误；日期和批号对账；售后申请、审核、重试、结果与人工拒绝；Outbox 列表、汇总和重试。每个样本实际断言 HTTP 与业务码。

**CaseView 门槛证据**：原 AfterSale 类没有业务父类字段。HTTP 实测 `reviewNote/refundNo/failureReason` 显式 null；无申请时 `application:null`；Long（包括订单号以外的雪花 ID）为字符串，refundAttempt 为数字，枚举名为字符串，时间是秒级文本；Page 的 current/pages/size/total 均为字符串。 `CaseView` 未实现。本轮获取的完整原响应只能作为后续候选实现逐字段比较的左侧，不能据此宣称替换安全。

**已有夹具**：设计 §11 中的 143 个历史订单实例再次运行；Mockito 或 standalone 接口测试不能单独证明真实事务。未额外运行商家整单授权正向 HTTP、成功轨迹、实际网关/JWT 与各 Feign 网络调用。各自的源码或夹具证据仍有效，未实测路径不标通过。

**MQ 实际执行**：九个 topic 的存储 JSON 由现有订单生产逻辑真实写入隔离库。将每个发布 topic 的一个实际样本作为待发 fixture 执行真实 Publisher→Template→RocketMQMessageConverter，在 `DefaultMQProducer.send` 替身处捕获 bytes 并回 SEND_OK，九个均转为 SENT。另一个 SENT 人工退款拒绝凭证没有交到 Producer。HTTP 和 Outbox 存储中的 Long 字符串在当前 RocketMQ 消息体中成为**数字**，应分别冻结。未连接 Broker；无法据此证明 Broker ACK、投递时序或跨服务消费者联调。 [附录 B](#附录-b-mq-样本)

## 7. 测试和构建基线

| 实际命令 | 结果 |
|---|---|
| `mvn -B -ntp -pl ecommerce-order -am test` | BUILD SUCCESS；306 个 reactor 实例，订单 **143**，0 失败/错误/跳过。 |
| 临时 Spring/MySQL/HTTP/MQ 探针 | **18 组通过**，8 次竞争均观察到锁等待；36 份 HTTP 和 9 个 wire 样本。与 Surefire 分开计数。 |
| `mvn -B -ntp -fae clean test` | BUILD SUCCESS；**1054** 个，0 失败/错误/跳过，订单 143。包括既有 common 隔离 MySQL 20 个实例，订单事务是上面新探针独立验证。 |
| `mvn -B -ntp -Dmaven.test.skip=true package` | BUILD SUCCESS，按命令显式跳过测试。 |

原始构建日志为临时目录内 `order-test.log`、`full-test.log`、`package.log`。一次临时编译遇通配符类型歧义，手工 Spring 上下文一度缺 Boot Duration 转换；另一次回滚探针错误地以顶层异常类断言而没有识别框架包装。修复探针后，最终改为检查 cause 及另连接的真实持久化结果，未改生产代码。开发库首个 SHOW 脚本转义错误已按正确查询重跑。

## 8. 既有问题和未执行项

- **确认的语义风险**：售后 GET 时证据核实会写占用且可能请求仓库撤销，这是现有行为。测试确认不可用时不能简化为 false，且不应增加只读事务。发货/财务/售后的历史商家判定继续分别保持。MQ 和 HTTP 的数字类型不做统一编码改造。
- **源码已登记的技术债**：管理状态允许值与实际状态迁移不同；单条 Outbox 重试没有 aggregateType，summary 忽略 status；同一付款流程的同步远程调用、提交时故障窗口仍存在。单次 clean verify 的 Saga 类路径问题未重跑，依旧独立处理。
- **本地未执行**：生产网关和实际权限矩阵、真实远程超时后的下游写入、真实 Broker 失败/投递/消费者重试、生产负载/长期历史数据以及候选 CaseView 兼容对比。原因是本轮只配备一个独立数据库和可控网络替身，并未引入生产流量或阶段外实现。后续用授权的隔离多服务环境、现有网关合同及持久化验收套件补齐。

## 9. Phase 1 文件清单、前置和验收

**前置**：人工批准本报告及 Phase 1；重核 Git 和方案 01；确认采用附录样本、当前权限与测试环境。后续若需要把临时探针固化成测试文件，或修改 CI/POM，须先批准相应变更。Phase 1 只迁查询和内部投影，写入、占用逻辑、生命周期、消费者和 Outbox 运维分离继续留给后续阶段。

预计 `ecommerce-order/src/main/java/com/ecommerce/order/` 下：

- 新增 `query/{OrderQueries,BuyerOrderDetails,OrderQueriesImpl}.java`、`query/view/OrderViews.java`、`query/scope/OrderMerchantScope.java` 和共享付款配置 `lifecycle/policy/OrderPaymentWindow.java`。
- 新增 `internalapi/{OrderInternalApi,OrderInternalApiImpl}.java` 和 `controller/OrderInternalController.java`。
- 修改 `controller/{OrderController,AdminOrderController,BuyerLogisticsController}.java` 与 `service/impl/OrderServiceImpl.java` 中读路径及兼容调用，暂留 `OrderService.java` 和写事务。
- 测试预计调整 `src/test/java/com/ecommerce/order/controller/{OrderControllerTest,BuyerLogisticsControllerTest,AdminOrderControllerTest,AdminOrderControllerValidationTest}.java` 及 `service/impl/OrderServiceImplMerchantTest.java` 的查询测试；计划新建 `internalapi/OrderInternalApiTest.java`、`query/OrderQueriesTest.java`，均待实施授权。

**验收**：保留全部 39 个映射、参数、权限、排序、账号隔离、JSON 和错误信封；Controller 不直接依赖 Mapper 和远程客户端；支付/会员/发货/评价投影、混合历史归属与物流降级用基线样本回归。单阶段可独立回滚路由和接线，按原 CI 分步构建，订单查询 SQL 和 fixture 使用 MySQL 复核。

## 10. Git diff --stat 与最终变更范围

HEAD 仍为 `c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f`，无已跟踪文件 diff 或暂存项。由于两份方案文件均未跟踪，以下以修订前快照比较详设，以 `/dev/null` 比较新增报告，无需暂存。

```text
 .../design-07-order-deep-modules.md                | 70 +++++++++++++++++-----
 1 file changed, 55 insertions(+), 15 deletions(-)
 .../phase-0-order-deep-modules-report.md           | 521 +++++++++++++++++++++
 1 file changed, 521 insertions(+)
```

本轮只修改候选 07 详设并新增本报告。既有 `.openidea/` 和原架构审查 HTML 保留；探针、日志、DDL 与原始样本在工作区之外。未改业务 Java、POM、配置或现有业务库，未提交或推送。**等待人工 Review 和 Phase 1 授权。**

## 附录 A · HTTP 样本

以下是当前实现的实测响应，夹具不含真实客户数据。生成时间、雪花 ID 等随运行变化；比较时需固定变量或验证类型和相对关系。精确状态见标签。原始每条 JSON 保存在临时目录 `samples/http-*.json`。

<details>
<summary>展开 36 份原始响应</summary>

**checkout-first** · HTTP 200

```json
{"code":200,"data":{"compensationRefundPending":false,"couponDiscountAmount":0.00,"createdAt":"2026-12-25 18:26:00","fulfillmentStatus":null,"fulfillmentStatusText":null,"id":"2136528906239479808","inventoryReserved":false,"items":[],"merchantManaged":true,"orderNo":"CE0491A927DFA8F556DEBED0371FD684","originalAmount":20.00,"paymentExpiresAt":"2026-12-25 18:56:00","pointsDeductionAmount":0.00,"pointsDeductionRatio":100,"pointsUsed":0,"receiverAddress":"Fixture address","receiverName":"Phase Zero","receiverPhone":"10000000000","status":0,"statusText":"PENDING","totalAmount":20.00,"userCouponId":null,"userId":"55"},"message":"success"}
```

**checkout-replay** · HTTP 200

```json
{"code":200,"data":{"compensationRefundPending":false,"couponDiscountAmount":0.00,"createdAt":"2026-12-25 18:26:00","fulfillmentStatus":null,"fulfillmentStatusText":null,"id":"2136528906239479808","inventoryReserved":false,"items":[{"id":"2136528906247868416","image":null,"name":"Fixture item","price":10.00,"quantity":2,"skuId":"101","spuId":"201","totalPrice":20.00}],"merchantManaged":true,"orderNo":"CE0491A927DFA8F556DEBED0371FD684","originalAmount":20.00,"paymentExpiresAt":"2026-12-25 18:56:00","pointsDeductionAmount":0.00,"pointsDeductionRatio":100,"pointsUsed":0,"receiverAddress":"Fixture address","receiverName":"Phase Zero","receiverPhone":"10000000000","status":0,"statusText":"PENDING","totalAmount":20.00,"userCouponId":null,"userId":"55"},"message":"success"}
```

**checkout-recover** · HTTP 200

```json
{"code":200,"data":{"compensationRefundPending":false,"couponDiscountAmount":0.00,"createdAt":"2026-12-25 18:26:00","fulfillmentStatus":"WAITING_SHIP","fulfillmentStatusText":null,"id":"2136528906239479808","inventoryReserved":false,"items":[{"id":"2136528906247868416","image":null,"name":"Fixture item","price":10.00,"quantity":2,"skuId":"101","spuId":"201","totalPrice":20.00}],"merchantManaged":true,"orderNo":"CE0491A927DFA8F556DEBED0371FD684","originalAmount":20.00,"paymentExpiresAt":"2026-12-25 18:56:00","pointsDeductionAmount":0.00,"pointsDeductionRatio":100,"pointsUsed":0,"receiverAddress":"Fixture address","receiverName":"Phase Zero","receiverPhone":"10000000000","status":0,"statusText":"PENDING","totalAmount":20.00,"userCouponId":null,"userId":"55"},"message":"success"}
```

**buyer-order** · HTTP 200

```json
{"code":200,"data":{"compensationRefundPending":false,"couponDiscountAmount":0.00,"createdAt":"2026-12-25 18:26:00","fulfillmentStatus":"WAITING_SHIP","fulfillmentStatusText":null,"id":"2136528906239479808","inventoryReserved":false,"items":[{"id":"2136528906247868416","image":null,"name":"Fixture item","price":10.00,"quantity":2,"skuId":"101","spuId":"201","totalPrice":20.00}],"merchantManaged":true,"orderNo":"CE0491A927DFA8F556DEBED0371FD684","originalAmount":20.00,"paymentExpiresAt":"2026-12-25 18:56:00","pointsDeductionAmount":0.00,"pointsDeductionRatio":100,"pointsUsed":0,"receiverAddress":"Fixture address","receiverName":"Phase Zero","receiverPhone":"10000000000","status":0,"statusText":"PENDING","totalAmount":20.00,"userCouponId":null,"userId":"55"},"message":"success"}
```

**buyer-summary** · HTTP 200

```json
{"code":200,"data":[{"createdAt":"2026-12-25 18:26:00","firstItemName":"Fixture item","itemCount":2,"itemSummary":"Fixture item and 2 items","orderNo":"CE0491A927DFA8F556DEBED0371FD684","status":0,"statusText":"PENDING","totalAmount":20.00}],"message":"success"}
```

**payment-projection** · HTTP 200

```json
{"code":200,"data":{"id":"2136528906239479808","items":null,"merchantId":null,"orderNo":"CE0491A927DFA8F556DEBED0371FD684","originalAmount":20.00,"paymentExpiresAt":"2026-12-25 18:56:00","pointsDeductionAmount":0.00,"pointsDeductionRatio":100,"pointsUsed":0,"status":0,"totalAmount":20.00,"userId":"55"},"message":"success"}
```

**member-projection** · HTTP 200

```json
{"code":200,"data":{"id":"2136528906239479808","orderNo":"CE0491A927DFA8F556DEBED0371FD684","originalAmount":20.00,"pointsDeductionAmount":0.00,"pointsDeductionRatio":100,"pointsUsed":0,"status":0,"totalAmount":20.00,"userId":"55"},"message":"success"}
```

**payment-other-buyer** · HTTP 200

```json
{"code":404,"message":"order not found"}
```

**seckill-recover** · HTTP 200

```json
{"code":200,"data":{"compensationRefundPending":false,"couponDiscountAmount":0.00,"createdAt":"2026-12-25 18:26:01","fulfillmentStatus":"WAITING_SHIP","fulfillmentStatusText":null,"id":"2136528906860236800","inventoryReserved":false,"items":[{"id":"2136528906868625408","image":null,"name":"Fixture","price":10.00,"quantity":1,"skuId":"101","spuId":"201","totalPrice":10.00}],"merchantManaged":true,"orderNo":"SECKILL-GOLD","originalAmount":10.00,"paymentExpiresAt":"2026-12-25 18:56:01","pointsDeductionAmount":0.00,"pointsDeductionRatio":null,"pointsUsed":0,"receiverAddress":"Fixture address","receiverName":"Fixture","receiverPhone":"10000","status":0,"statusText":"PENDING","totalAmount":10.00,"userCouponId":null,"userId":"55"},"message":"success"}
```

**ship-mixed-history** · HTTP 200

```json
{"code":200,"data":{"id":"9007199254740993","items":[{"merchantId":"77","orderItemId":"9007199254741094","quantity":2,"skuId":"101"},{"merchantId":"77","orderItemId":"9007199254741095","quantity":2,"skuId":"102"},{"merchantId":"88","orderItemId":"9007199254741096","quantity":2,"skuId":"103"}],"merchantId":null,"orderNo":"MIXED-HISTORY","originalAmount":20.00,"paymentExpiresAt":"2025-01-02 03:34:05","pointsDeductionAmount":null,"pointsDeductionRatio":null,"pointsUsed":null,"status":3,"totalAmount":20.00,"userId":"55"},"message":"success"}
```

**review-eligible** · HTTP 200

```json
{"code":200,"data":true,"message":"success"}
```

**review-wrong-buyer** · HTTP 200

```json
{"code":200,"data":false,"message":"success"}
```

**merchant-mixed** · HTTP 200

```json
{"code":200,"data":{"current":"1","pages":"1","records":[{"compensationRefundPending":false,"couponDiscountAmount":0.00,"createdAt":"2025-01-02 03:04:05","fulfillmentStatus":"WAITING_SHIP","fulfillmentStatusText":null,"id":"9007199254740993","inventoryReserved":true,"items":[{"id":"9007199254741094","image":null,"name":"Fixture item","price":10.00,"quantity":2,"skuId":"101","spuId":"201","totalPrice":20.00},{"id":"9007199254741095","image":null,"name":"Fixture item","price":10.00,"quantity":2,"skuId":"102","spuId":"202","totalPrice":20.00}],"merchantManaged":false,"orderNo":"MIXED-HISTORY","originalAmount":40.00,"paymentExpiresAt":"2025-01-02 03:34:05","pointsDeductionAmount":null,"pointsDeductionRatio":null,"pointsUsed":null,"receiverAddress":null,"receiverName":null,"receiverPhone":null,"status":3,"statusText":"COMPLETED","totalAmount":null,"userCouponId":null,"userId":"55"}],"size":"10","total":"1"},"message":"success"}
```

**merchant-ownership-mixed** · HTTP 200

```json
{"code":200,"data":false,"message":"success"}
```

**order-recon** · HTTP 200

```json
{"code":200,"data":[{"amount":20.00,"orderNo":"MIXED-HISTORY","status":3,"updatedAt":"2025-01-02 03:04:05"}],"message":"success"}
```

**order-recon-bad-date** · HTTP 200

```json
{"code":400,"message":"日期格式错误"}
```

**batch-recon** · HTTP 200

```json
{"code":200,"data":[{"amount":20.00,"orderNo":"MIXED-HISTORY","status":3,"updatedAt":"2025-01-02 03:04:05"}],"message":"success"}
```

**batch-recon-empty** · HTTP 200

```json
{"code":400,"message":"invalid order number batch"}
```

**buyer-list-summary-failure** · HTTP 200

```json
{"code":200,"data":{"current":"1","pages":"1","records":[{"compensationRefundPending":false,"couponDiscountAmount":0.00,"createdAt":"2025-01-02 03:04:05","fulfillmentStatus":null,"fulfillmentStatusText":null,"id":"9007199254740993","inventoryReserved":true,"items":[{"id":"9007199254741094","image":null,"name":"Fixture item","price":10.00,"quantity":2,"skuId":"101","spuId":"201","totalPrice":20.00},{"id":"9007199254741095","image":null,"name":"Fixture item","price":10.00,"quantity":2,"skuId":"102","spuId":"202","totalPrice":20.00},{"id":"9007199254741096","image":null,"name":"Fixture item","price":10.00,"quantity":2,"skuId":"103","spuId":"203","totalPrice":20.00}],"merchantManaged":true,"orderNo":"MIXED-HISTORY","originalAmount":20.00,"paymentExpiresAt":"2025-01-02 03:34:05","pointsDeductionAmount":null,"pointsDeductionRatio":null,"pointsUsed":null,"receiverAddress":"Fixture address","receiverName":"Phase Zero","receiverPhone":"10000000000","status":3,"statusText":"COMPLETED","totalAmount":20.00,"userCouponId":null,"userId":"55"}],"size":"10","total":"1"},"message":"success"}
```

**tracking-no-shipment** · HTTP 200

```json
{"code":404,"message":"物流信息不存在"}
```

**tracking-transport-error** · HTTP 500

```json
{"code":500,"message":"Internal server error"}
```

**case-none** · HTTP 200

```json
{"code":200,"data":{"canApply":true,"application":null,"refundableAmount":20.00},"message":"success"}
```

**case-apply** · HTTP 200

```json
{"code":200,"data":{"amount":20.00,"createdAt":"2026-12-25 18:26:01","failureReason":null,"id":"2136528908475043840","merchantId":"77","orderId":"9007199254740993","orderNo":"CASE-ORDER","reason":"fixture refund","refundAttempt":0,"refundNo":null,"reviewNote":null,"status":"PENDING","updatedAt":"2026-12-25 18:26:01","userId":"55"},"message":"success"}
```

**case-buyer** · HTTP 200

```json
{"code":200,"data":{"canApply":false,"application":{"amount":20.00,"createdAt":"2026-12-25 18:26:01","failureReason":null,"id":"2136528908475043840","merchantId":"77","orderId":"9007199254740993","orderNo":"CASE-ORDER","reason":"fixture refund","refundAttempt":0,"refundNo":null,"reviewNote":null,"status":"PENDING","updatedAt":"2026-12-25 18:26:01","userId":"55"},"refundableAmount":20.00},"message":"success"}
```

**case-page** · HTTP 200

```json
{"code":200,"data":{"current":"1","pages":"1","records":[{"amount":20.00,"createdAt":"2026-12-25 18:26:01","failureReason":null,"id":"2136528908475043840","merchantId":"77","orderId":"9007199254740993","orderNo":"CASE-ORDER","reason":"fixture refund","refundAttempt":0,"refundNo":null,"reviewNote":null,"status":"PENDING","updatedAt":"2026-12-25 18:26:01","userId":"55"}],"size":"10","total":"1"},"message":"success"}
```

**case-approve** · HTTP 200

```json
{"code":200,"data":{"amount":20.00,"createdAt":"2026-12-25 18:26:01","failureReason":null,"id":"2136528908475043840","merchantId":"77","orderId":"9007199254740993","orderNo":"CASE-ORDER","reason":"fixture refund","refundAttempt":1,"refundNo":null,"reviewNote":null,"status":"REFUNDING","updatedAt":"2026-12-25 18:26:01","userId":"55"},"message":"success"}
```

**case-failed** · HTTP 200

```json
{"code":200,"data":{"canApply":false,"application":{"amount":20.00,"createdAt":"2026-12-25 18:26:01","failureReason":"fixture failure","id":"2136528908475043840","merchantId":"77","orderId":"9007199254740993","orderNo":"CASE-ORDER","reason":"fixture refund","refundAttempt":1,"refundNo":null,"reviewNote":null,"status":"FAILED","updatedAt":"2026-12-25 18:26:01","userId":"55"},"refundableAmount":20.00},"message":"success"}
```

**case-retry** · HTTP 200

```json
{"code":200,"data":{"amount":20.00,"createdAt":"2026-12-25 18:26:01","failureReason":null,"id":"2136528908475043840","merchantId":"77","orderId":"9007199254740993","orderNo":"CASE-ORDER","reason":"fixture refund","refundAttempt":2,"refundNo":null,"reviewNote":null,"status":"REFUNDING","updatedAt":"2026-12-25 18:26:01","userId":"55"},"message":"success"}
```

**case-final** · HTTP 200

```json
{"code":200,"data":{"canApply":false,"application":{"amount":20.00,"createdAt":"2026-12-25 18:26:01","failureReason":null,"id":"2136528908475043840","merchantId":"77","orderId":"9007199254740993","orderNo":"CASE-ORDER","reason":"fixture refund","refundAttempt":2,"refundNo":"R-01","reviewNote":null,"status":"REFUNDED","updatedAt":"2026-12-25 18:26:01","userId":"55"},"refundableAmount":0.00},"message":"success"}
```

**manual-refund-reject** · HTTP 200

```json
{"code":40010023,"message":"当前订单状态或剩余可退金额不支持此次退款"}
```

**manual-refund-state** · HTTP 200

```json
{"code":200,"data":"REJECTED","message":"success"}
```

**outbox-list** · HTTP 200

```json
{"code":200,"data":{"current":"1","pages":"1","records":[{"aggregateId":"MANUAL-GOLD","createdAt":"2026-12-25 18:26:01","id":"2136528909171298304","lastError":null,"nextRetryAt":"2026-12-25 18:26:01","retryCount":0,"status":0,"topic":"order-stock-consumed"}],"size":"10","total":"1"},"message":"success"}
```

**outbox-summary** · HTTP 200

```json
{"code":200,"data":{"exhaustedCount":"0","failedCount":"0","oldestRetryableCreatedAt":"2026-12-25 18:26:01","pendingCount":"1","sendingCount":"0","sentCount":"0"},"message":"success"}
```

**outbox-batch-invalid** · HTTP 400

```json
{"code":400,"message":"retry batch supports only PENDING, FAILED or expired SENDING"}
```

**outbox-retry-none** · HTTP 200

```json
{"code":200,"data":0,"message":"success"}
```

**outbox-retry-batch** · HTTP 200

```json
{"code":200,"data":1,"message":"success"}
```

</details>

## 附录 B · MQ 样本

存储 JSON 与转换器发送前的 body 各取一个真实样本。字段顺序不作约束，数值/字符串、null 和 topic 作契约。拒绝凭证只有存储样本。

<details>
<summary>展开九个发送样本与一条拒绝凭证</summary>

**after-sale-refund-requested** · aggregateType=`manual-refund`，采样时 status=0

存储 JSON

```json
{"afterSaleId":null,"orderId":"9007199254740993","orderNo":"CLAIM-MANUAL","userId":"55","reason":"fixture","refundAttempt":0,"amount":20.00,"manualRefundKey":"CLAIM-MANUAL:m-01"}
```

Producer body

```json
{"afterSaleId":null,"orderId":9007199254740993,"orderNo":"CLAIM-MANUAL","userId":55,"reason":"fixture","refundAttempt":0,"amount":20.00,"manualRefundKey":"CLAIM-MANUAL:m-01"}
```

**after-sale-stock-release** · aggregateType=`after-sale`，采样时 status=0

存储 JSON

```json
{"idempotencyKey":null,"items":[{"skuId":"101","quantity":2}],"orderNo":"CASE-ORDER","transactionId":null}
```

Producer body

```json
{"orderNo":"CASE-ORDER","transactionId":null,"idempotencyKey":null,"items":[{"skuId":101,"quantity":2}]}
```

**coupon-release** · aggregateType=`order`，采样时 status=0

存储 JSON

```json
{"userCouponId":"901","orderNo":"C4F4F9060D492B23C443EEE88C5F810C"}
```

Producer body

```json
{"userCouponId":901,"orderNo":"C4F4F9060D492B23C443EEE88C5F810C"}
```

**manual-refund-rejected** · aggregateType=`manual-refund`，采样时 status=2

存储 JSON

```json
"当前订单状态或剩余可退金额不支持此次退款"
```

**order-cancelled** · aggregateType=`order`，采样时 status=0

存储 JSON

```json
{"idempotencyKey":null,"items":[{"skuId":"101","quantity":2}],"orderNo":"PAY-EXPIRE","transactionId":null}
```

Producer body

```json
{"orderNo":"PAY-EXPIRE","transactionId":null,"idempotencyKey":null,"items":[{"skuId":101,"quantity":2}]}
```

**order-created** · aggregateType=`order`，采样时 status=0

存储 JSON

```json
{"idempotencyKey":"order-created:CBE722A0E23024B0765DF166D8300D22","items":[{"skuId":"101","quantity":2}],"orderNo":"CBE722A0E23024B0765DF166D8300D22","transactionId":"2136528901575413760"}
```

Producer body

```json
{"orderNo":"CBE722A0E23024B0765DF166D8300D22","transactionId":"2136528901575413760","idempotencyKey":"order-created:CBE722A0E23024B0765DF166D8300D22","items":[{"skuId":101,"quantity":2}]}
```

**order-refund-required** · aggregateType=`order`，采样时 status=0

存储 JSON

```json
{"orderNo":"PAY-EXPIRE","reason":"订单在支付确认前已取消","replay":false}
```

Producer body

```json
{"orderNo":"PAY-EXPIRE","reason":"订单在支付确认前已取消","replay":false}
```

**order-stock-consumed** · aggregateType=`order`，采样时 status=0

存储 JSON

```json
{"idempotencyKey":null,"items":[{"skuId":"101","quantity":2}],"orderNo":"MANUAL-GOLD","transactionId":null}
```

Producer body

```json
{"orderNo":"MANUAL-GOLD","transactionId":null,"idempotencyKey":null,"items":[{"skuId":101,"quantity":2}]}
```

**recommendation-signal** · aggregateType=`order`，采样时 status=0

存储 JSON

```json
{"eventId":"PAY-CANCEL","type":"PAID","userId":"55","spuIds":["201"],"skuId":null,"occurredAtMillis":"1735787105000"}
```

Producer body

```json
{"eventId":"PAY-CANCEL","type":"PAID","userId":55,"spuIds":[201],"skuId":null,"occurredAtMillis":1735787105000}
```

**seckill-stock-release** · aggregateType=`order`，采样时 status=0

存储 JSON

```json
{"itemId":"88","orderNo":"SECKILL-GOLD"}
```

Producer body

```json
{"itemId":88,"orderNo":"SECKILL-GOLD"}
```

</details>
