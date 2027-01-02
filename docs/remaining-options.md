# 架构方案复核

对照 `5a78ec5` 与 architecture-review-2026-12-26.html，未查生产。03 已完成实现及四服务隔离联调，05 订单端过期清理与续租交错回归已通过隔离 MySQL 验证。

| 方案 | 当前证据 | 剩余决策 |
| --- | --- | --- |
| 01 Outbox 投递 | 已有 DefaultOutboxRelay。phase-4.1-local-closure-review.md 确认本地验收通过。 | Phase 4 生产发布未完成，试点和 Phase 5 待授权。 |
| 02 Saga 上下文 | `1530fc2` 已移除内存上下文和协调器。PaymentServiceImpl 直接构造 OrderPaidMessage。 | 已完成，保留重放测试。 |
| 03 收银台 | [四服务验证记录](checkout-03/implementation-final.md) 已覆盖订单、会员、券与支付。 | 默认关闭灰度，放量前仍需补齐 V01–28 验收缺口。 |
| 04 手工退款 | AfterSaleService 用 Outbox 记录拒绝、查询请求，支付侧已通过下文 9 例本地优先与订单回退回归。 | 清理消息可能影响判重和结果查询。需持久化退款状态并兼容历史请求。 |
| 05 发货占用 | 四组清理与续租交错回归均通过。 | 物流 ManagedOutboundService.processPending 仍跨服务释放占用。跨服务取消重试与状态机合并另评。 |
| 06 双账本 | inventory 的 StockServiceImpl.setStock 调逻辑库存，warehouse 的 reconcileCount 调实物库存。 | 先定义在途、占用与可售量口径，按 SKU 只读对账。 |
| 07 订单拆分 | OrderInternalController 已独立，order-deep-modules-final-report.md 记录七个能力本地验收。 | 补真实跨服务联调。 |
| 08 契约归属 | 物流维护履约摘要、按订单查发货单与买家物流轨迹成功响应 v1 样本，商品维护商家 SPU 回查、SKU 归属与批量 SKU 查询成功响应，仓库维护托管发货取消 v1 样本，购物车维护下单后清理请求 v1 样本，券模块维护订单用券请求、验券请求、验券成功响应及商家不匹配失败响应 v1 样本，会员维护普通收银台积分预占请求、预占成功响应与下单失败积分释放请求 v1 样本，订单维护手工退款请求 v1 样本。原十五组契约及本次验券失败响应均通过双端变异检查及还原复测。 | 其余接口与公共模块拆包另行评估。 |
| 09 商家归属 | `6f547ef` 已收紧旧单 SPU 回查授权，分页候选与明细归属判断一致，新增隔离 MySQL 回归。 | 回填并核验历史归属后，再退役商品回查。 |

## 08 商品端库存写客户端退役

[审查](product-stock-review.md)未发现商品端调用 `initStock`。删除 Feign 扫描的 `InventoryClient`、失败时返回成功的 `InventoryClientFallback` 和 `StockSetRequest`。保留 `product-created` 事件初始化缺失库存的链路及库存服务全部 API。

本地执行 `env -u OUTBOX_PHASE1_MYSQL_URL mvn -o -B -ntp -pl ecommerce-product -am clean test`，商品 113 项、公共模块 121 项通过，跳过 11 项 Outbox MySQL 集成测试。商品编译目录无上述三类残留，`javap` 可读取 `MerchantSalesClient` 和 `ReviewOrderClient`。
复核保留客户端可执行 `javap -classpath ecommerce-product/target/classes com.ecommerce.product.client.MerchantSalesClient com.ecommerce.product.client.ReviewOrderClient`。

若发现仓库外运行时引用，从 `3f5ada1` 恢复商品端上述三个源文件并重跑同一命令。

## 05 过期扫描与续租交错

`5a78ec5` 在 `ShippingEvidenceTransactionTest` 中新增四组参数化用例。隔离 MySQL 完整类共 19 项，全部通过，无跳过。既有 `zeroRowsKeepsOriginalEvidenceDecision` 在按订单查询后删除占用。新增用例保留同键记录，验证清理写入时会重新检查 `expires_at <= NOW()`。

每例插入一条非托管过期占用，直接调用 Spring 容器中的 `ClaimCleanup` bean（`context.getBean(ClaimCleanup.class).cleanup()`），不经过定时调度。SQL hook 在 `findExpired()` 全局扫描完成后、查询物流前命中一次。续租组通过独立连接执行 SQL，将同一 `(order_id, shipping_no)` 的过期行更新为 `expires_at = NOW() + INTERVAL 1 HOUR`，确认影响 1 行并记录新到期时间。这一步模拟续租，未调用真实续租 API。各例均在 `finally` 中移除 hook。

| 物流桩返回的发货数 | 实际执行的条件写 | 扫描后续租 | 未续租对照 |
| --- | --- | --- | --- |
| 0 | `releaseExpired` | 影响 0 行，保留新租期 | 影响 1 行，记录删除 |
| 1 | `confirmExpired` | 影响 0 行，保留新租期 | 影响 1 行，到期时间置为 NULL |

清理会捕获单行运行时异常。四组均确认物流查询和目标 SQL 各执行一次，另一条写语句未执行。回查确认保留行的 `order_id`、`shipping_no`、`shipping_id` 和 `managed` 均未变化，续租组的到期时间与续租提交值一致且晚于数据库当前时间。非托管路径不调用仓库，无法据此推断远端取消或重试安全性。本轮仅涉及测试和文档，回退时撤销对应变更即可。

在仓库根目录运行以下脚本可复现完整测试类的验证，需本地 Docker、OpenSSL 和已缓存的 Maven 依赖。脚本提供临时 MySQL 和启用测试所需的 `ORDER_PHASE1_MYSQL_PORT`。

```sh
bash scripts/test-order-phase1-mysql.sh -- mvn -o -B -ntp -pl ecommerce-order -am -Dtest=ShippingEvidenceTransactionTest -Dsurefire.failIfNoSpecifiedTests=false test
```

## 08 履约摘要回归

物流维护唯一[成功响应样本](../ecommerce-logistics/src/test/resources/contracts/fulfillment-summary-v1.json)。订单从 Maven 模块目录定位同一文件，需保留相邻的物流源码目录。变更响应时由物流更新样本，双方同步核对 DTO 和断言，无跨服务编译依赖。

双方检查 `POST /api/v1/internal/logistics/fulfillment-summary` 注解映射，用仅注册 `JacksonConfig` 的 Spring 上下文读取默认配置。物流用模拟服务调用真实控制器，按 JSON 树严格比对成功信封和七个字段，包括大整数订单号字符串、秒级时间、发货 3 单且签收 1 单和无轨迹的显式 null。订单按 Feign 方法返回泛型反序列化，逐字段核对，并验证信封和摘要新增未知字段时仍能读取。

在仓库根目录运行，需本地已缓存 Maven 依赖。

```sh
mvn -o -pl ecommerce-logistics,ecommerce-order -am -Dtest=FulfillmentSummaryProviderTest,FulfillmentSummaryConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
```

临时将样本的 `deliveredCount` 改为 `signedCount`，上述命令加 `-fae` 后双端均失败，恢复样本后三项测试通过。范围限于映射声明和成功响应，不经过 HTTP、实际 Feign 解码链或物流业务逻辑，不连接数据库或生产环境。

## 09 旧单商家权限审查与回归

独立审查基线 `3b5dc38` 时发现，既有查询测试覆盖异常和空数据，但未覆盖失败响应携带匹配 ID。`OrderMerchantScope` 忽略状态码，且分页 SQL 可凭残留商家 ID 选中未记录快照的旧单，导致内存过滤后明细为空的订单仍计入总数。

`6f547ef` 已让分页和明细按相同条件判断归属。已记录快照的明细按商家 ID 判断，旧明细仅凭 200 响应中的非空 SPU ID 匹配。回查失败、异常或无数据均不授权旧明细。混单仅展示本商家明细，整单操作要求明细非空且全部归属本商家。

在仓库根目录运行以下命令。需本地 Docker、OpenSSL 和已缓存的 Maven 依赖。脚本创建临时 MySQL 容器，注入沙箱参数并在退出时清理容器。

```sh
bash scripts/test-order-phase1-mysql.sh -- mvn -o -B -ntp -pl ecommerce-order -am -Dtest=OrderMerchantScopeMySqlTest -Dsurefire.failIfNoSpecifiedTests=false test
```

## 08 商家 SPU 回查契约审查

基线 `ab8b90b` 中，`ProductController` 与 `ProductSpuClient` 均声明 `GET /api/v1/internal/spu-ids`，必填查询参数为 `Long merchantId`，返回 `Result<List<Long>>`。公共 `JacksonConfig` 将 Long 序列化为字符串。既有履约样本仅覆盖物流摘要，商品控制器测试未覆盖此方法，09 的权限测试直接模拟客户端返回值，绕过了 JSON 解码。若协议变更引发解码异常，`OrderMerchantScope.loadMerchantSpuIds` 会返回空列表，商家可能看不到依赖回查的旧单。

商品维护唯一[成功响应样本](../ecommerce-product/src/test/resources/contracts/merchant-spu-ids-v1.json)。订单从 Maven 模块目录读取相邻商品源码中的同一文件。双端检查 GET 映射和必填参数声明。商品侧用模拟服务验证真实控制器透传商家 ID，并按公共 `JacksonConfig` 序列化后严格比对 JSON 树。订单侧用同一配置按 Feign 方法实际返回泛型解码，核对业务码 200 和精确列表 `[101L, 9007199254740993L]`。真实 `OrderMerchantScope` 接受该列表，仅将业务码改为 500 后返回空列表。

在仓库根目录运行，需本地已缓存 Maven 依赖。以下 Bash 命令在子 shell 退出时还原样本，`-fae` 让两端都执行。

```bash
test_merchant_spu() {
  mvn -o -B -ntp -fae -pl ecommerce-product,ecommerce-order -am -Dtest=MerchantSpuProviderTest,MerchantSpuConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
}
test_merchant_spu
(
  sample=ecommerce-product/src/test/resources/contracts/merchant-spu-ids-v1.json
  trap 'sed -i s/9007199254740995/9007199254740993/ "$sample"' EXIT
  sed -i s/9007199254740993/9007199254740995/ "$sample"
  test_merchant_spu
) || echo "变异阶段退出码为 $?，请核对两端失败断言"
test_merchant_spu
```

首轮和还原后均通过 4 项（商品、订单各 2 项），无错误或跳过。将超过 2^53 的奇数 ID 从 `"9007199254740993"` 改为 `"9007199254740995"` 后，Maven 退出码为 1，商品 JSON 树和订单 Long 列表断言各失败 1 项，两项映射检查通过。测试不经过 HTTP 或完整 Feign 解码链，不连接数据库、生产环境或实际网络服务。

## 05/08 托管发货取消协议审查

基线 `b8c5598` 中，仓库与订单均声明 `PUT /api/v1/internal/warehouse/outbounds/shipping/{shippingId}/cancel-unshipped`，路径变量为 Long。两种结果均为业务码 200 的 `Result<Boolean>`。出库单不存在、已取消，或从待拣货、拣货中取消后均返回 `true`。已出库、已送达返回 `false`。

物流摘要显示发货数为零时，`ShippingEvidenceService` 对托管占用请求仓库取消。`true` 允许释放，`false` 使过期占用转为确认，清理已确认占用时则抛出需对账异常。响应为空、业务码非 200 或数据为空时，核验抛错，不释放该占用。

`ShippingEvidenceTest` 通过模拟客户端覆盖占用处理。仓库维护唯一的[取消响应样本](../ecommerce-warehouse/src/test/resources/contracts/cancel-unshipped-v1.json)，订单从相邻仓库模块源码读取。仓库用 standalone MockMvc 向真实控制器发送 PUT，验证模拟出库服务收到精确的 `9007199254740993L`，并对两种服务返回值逐一检查 HTTP 200 和完整 JSON 树。订单检查 Feign 的 PUT 路径、必填变量名和类型，按实际返回泛型用公共 `JacksonConfig` 解码，断言业务码 200、`releasable` 为 true、`retained` 为 false。

在仓库根目录用 Bash 运行，需本地已缓存 Maven 依赖。`-fae` 让两端均执行，子 shell 退出时还原样本。

```bash
test_cancel_unshipped() {
  mvn -o -B -ntp -fae -pl ecommerce-warehouse,ecommerce-order -am -Dtest=CancelUnshippedProviderTest,CancelUnshippedConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
}
test_cancel_unshipped
(
  sample=ecommerce-warehouse/src/test/resources/contracts/cancel-unshipped-v1.json
  original=$(cat "$sample") || exit 1
  trap 'printf "%s\n" "$original" > "$sample"' EXIT
  sed -i '/"releasable"/s/"data": true/"data": false/; /"retained"/s/"data": false/"data": true/' "$sample"
  test_cancel_unshipped
) || echo "变异阶段退出码为 $?，请核对双端断言"
test_cancel_unshipped
```

首轮和还原后均通过 5 项（订单 3 项、仓库 2 项），无错误或跳过。反转两处 `data` 后 Maven 退出码为 1，订单的两项布尔断言和仓库的两项 JSON 树断言均失败，映射检查通过。测试仅验证协议，未覆盖完整 Feign 调用链、库存处理或并发出库与取消的分布式安全性。

## 05 物流取消后释放重试设计审查

基线 `2ab77cb` 的物流测试仅模拟 `ManagedOutboundService`，仓库与订单的取消协议测试未覆盖物流轮询。可用真实 `processPending()` 执行事务回调，模拟客户端和 Mapper，逐轮核对更新字段与参数。仓库取消返回 `true` 时物流状态已为 `CANCELLED`，出库状态仍须进入 `RELEASING_CLAIM`，提前终结会让轮询漏掉待释放占用。返回 `false` 时出库状态回到 `CREATED`，记录错误，不取消物流或释放占用。

释放失败应保留出库阶段和错误，以本轮调用前后时间各加 30 秒限定重试时间。让候选行在加锁后显示尚未到期，断言无远程调用、无更新。到期后仅按订单 ID 和物流单号重试释放，成功才将出库状态置为 `CANCELLED` 并清空错误和重试时间。模拟查询无法验证实际 SQL 筛选及并发锁行为，提前终态变异能否被检出仍待实测。

## 08 按订单查发货单成功契约审查

基线 `cd46718` 中，物流控制器与订单客户端均声明 `GET /api/v1/internal/logistics/shipping/by-order/{orderId}`，参数为 Long。订单端 `ShippingOrderLookupVO` 只接收 `id`。`OrderQueriesImpl.buyerTracking` 检查业务码和数据后直接用该 ID 查轨迹，未检查 ID 是否为空。现有买家测试手工设置 `72L`，无法发现 JSON 键名变化导致的空 ID。

方案 B 可沿用摘要测试共享物流侧唯一 v1 样本，无需跨模块编译依赖。物流侧用 MockMvc 核对服务收到的订单 ID、HTTP 200、业务码 200 和两个不同且大于 2^53 的 ID 的十进制字符串，避免整树比较。订单侧核对 Feign 映射，用公共 `JacksonConfig` 按实际返回泛型解码含 `orderId`、`shippingNo` 的样本，独立断言业务码和精确发货单 ID，再将解码结果交给买家查询，核对查单和查轨迹各自的参数。

本次仅静态审查。双端执行、样本改键失败及还原复跑均待验证。模拟服务不覆盖数据库选单、缺单异常映射或完整 Feign 调用链。

## 08 按订单查发货单成功契约实施记录

物流维护唯一的[查单成功样本](../ecommerce-logistics/src/test/resources/contracts/shipping-by-order-v1.json)。双端使用公共 `JacksonConfig`。`ShippingByOrderProviderTest` 用 MockMvc 请求真实控制器，验证模拟服务收到订单 ID `9007199254740993L`、HTTP 和业务码均为 200，并核对消息、两个大整数的十进制字符串和 `shippingNo`，允许响应扩展。

`BuyerLogisticsControllerTest` 核对 Feign GET 路径及必填 Long 变量 `orderId`，按方法实际返回泛型读取相邻物流模块的样本。订单只需解析发货单 ID，样本中的 `orderId` 和 `shippingNo` 验证额外字段兼容性。断言业务码和 ID 后，将解码结果交给真实买家查询，按顺序核对买家订单读取、按订单 ID 查单及按发货单 ID `9007199254740995L` 查轨迹。模拟 404 时任何 ID 都不得触发轨迹查询。

在仓库根目录用 Bash 离线复现，需本地已缓存 Maven 依赖。

```bash
test_shipping_by_order() {
  mvn -o -B -ntp -fae -pl ecommerce-logistics,ecommerce-order -am -Dtest=ShippingByOrderProviderTest,BuyerLogisticsControllerTest -Dsurefire.failIfNoSpecifiedTests=false test
}
test_shipping_by_order
(
  sample=ecommerce-logistics/src/test/resources/contracts/shipping-by-order-v1.json
  original=$(cat "$sample") || exit 1
  trap 'printf "%s\n" "$original" > "$sample"' EXIT
  sed -i 's/"id":/"shippingId":/' "$sample"
  test_shipping_by_order
) || echo "变异退出码为 $?，请核对双端断言"
test_shipping_by_order
```

首轮和还原后均通过 3 项（物流 1 项、订单 2 项），无错误或跳过。将 `data.id` 改为 `data.shippingId` 后 Maven 退出码为 1，物流的字符串类型断言和订单的精确 ID 断言各失败 1 项，404 用例通过。本地模拟未覆盖数据库选单、真实缺单异常映射或完整 Feign 调用链。

## 08 买家物流轨迹成功契约实施记录

物流维护唯一的[轨迹成功样本](../ecommerce-logistics/src/test/resources/contracts/tracking-v1.json)。双端使用公共 `JacksonConfig`，核对 `GET /api/v1/internal/logistics/tracking/shipping/{shippingId}`。物流端 `TrackingProviderTest` 通过 MockMvc 调真实控制器，验证模拟服务收到查单返回的发货单 ID `9007199254740995L` 和空商家 ID。断言 HTTP 200 并对比完整 JSON 树，覆盖成功信封、七个业务字段、数字状态及两个降序节点，保留秒级时间和显式 null 位置。

订单端 `TrackingConsumerTest` 核对必填 Long 路径变量，按 `LogisticsClient.getTrackingByShippingId` 的实际返回泛型解码，逐字段、按索引检查节点。在内存副本的 data 和首节点分别增加未知字段后重复断言。消费者允许扩展，提供方新增字段需同步审查样本。

在仓库根目录用 Bash 和已缓存依赖离线复现。使用 `-fae` 让一个模块失败后另一个模块仍可运行。

```bash
test_tracking_contract() {
  mvn -o -B -ntp -fae -pl ecommerce-logistics,ecommerce-order -am -Dtest=TrackingProviderTest,TrackingConsumerTest,ShippingByOrderProviderTest,BuyerLogisticsControllerTest -Dsurefire.failIfNoSpecifiedTests=false test
}
test_tracking_contract
(
  sample=ecommerce-logistics/src/test/resources/contracts/tracking-v1.json
  original=$(cat "$sample") || exit 1
  trap 'printf "%s\n" "$original" > "$sample"' EXIT
  sed -i '0,/"desc":/s/"desc":/"description":/' "$sample"
  test_tracking_contract
) || echo "变异退出码为 $?，请核对双端断言"
test_tracking_contract
```

首轮及还原后均通过 5 项（物流 2 项、订单 3 项），无错误或跳过。仅将 `data.tracks[0].desc` 改名为 `description` 时 Maven 退出码为 1，物流完整树比对失败，订单首节点描述读为 null，原查单和买家测试 3 项仍通过。此回归验证控制器绑定与样本解码，未覆盖真实网络、Feign 解码器、数据库排序或生产环境。回退可撤销本轮测试、样本与文档变更。

## 05/08 发货占用写协议

按[固定协议](shipping-claim-contract.md)分别验证两端。物流用 SpringMvcContract 解析真实 OrderClient，内存 Client 捕获占用、确认、普通释放和取消释放请求，逐项检查 HTTP 方法、含订单 ID 的路径及完整查询参数。订单用独立 MockMvc 检查 HTTP 200、业务码 200 和 Claims 唯一调用及实参，另测旧占用请求省略 shippingId 和 managed 时传入 null 和 false。

在仓库根目录用 Bash 离线复现。变异只改物流测试的预期路径，子 shell 退出时恢复。

```bash
test_shipping_claim() {
  mvn -o -B -ntp -fae -pl ecommerce-logistics,ecommerce-order -am -Dtest=ShippingClaimConsumerTest,ShippingClaimProviderTest -Dsurefire.failIfNoSpecifiedTests=false test
}
test_shipping_claim
(
  test_file=ecommerce-logistics/src/test/java/com/ecommerce/logistics/client/ShippingClaimConsumerTest.java
  original=$(cat "$test_file") || exit 1
  trap 'printf "%s\n" "$original" > "$test_file"' EXIT
  sed -i 's|BASE + "/cancelled"|BASE|' "$test_file"
  test_shipping_claim
) || echo "变异退出码为 $?"
test_shipping_claim
```

首轮及恢复后均通过 9 项（物流 4 项、订单 5 项），无错误或跳过。将取消释放的预期路径改为普通释放路径后，实际请求仍带 `/cancelled`，仅 ShippingClaimConsumerTest.releaseCancelledShipping 失败，Maven 退出码为 1。未改生产映射。物流响应由测试模拟，两端未串联，不覆盖真实网络、响应解码、数据库释放效果或跨服务重试。

## 08 订单库存写客户端退役审查

基于 `f7686af` 的仓库静态核查，建议仅删除 `com.ecommerce.order.client` 下的 InventoryClient、InventoryClientFallback 和 StockOperateRequest。OrderApplication 的无参 `@EnableFeignClients` 会扫描该接口，接口为 ecommerce-inventory 声明 deduct/release 并指定 fallbackFactory，工厂由 `@Component` 注册。删除会减少 Spring 注册项。未发现三者之外的订单调用者、按名称取 Bean、反射加载或依赖该工厂的集合注入。OrderModuleBoundariesTest 用 CartClient 定位扫描范围，未指定这三个类。

在仓库根目录复核删除前的源码、配置与测试：

```bash
git grep -inE 'InventoryClient|StockOperateRequest|inventoryFeignClient|internal/inventory/(deduct|release)' f7686af -- ':!docs'
git grep -nE 'EnableFeignClients|Qualifier|@Resource|getBean|ApplicationContext|BeanFactory|Class.forName|FallbackFactory|ecommerce-inventory' f7686af -- ecommerce-{order,common}/src/main
git grep -nE 'order-created|order-cancelled|after-sale-stock-release|RESERVED_TOPIC|CONSUMED_TOPIC' f7686af -- ecommerce-{order,inventory,common}/src
```

知识库 InventoryQueryTool、推荐 RecommendationService 使用各自模块的接口，商品模块另有同名接口和工厂。监控测试命中方法名。库存 StockController 使用库存包自己的请求类型，保留两条 HTTP 写接口及其测试。

订单写库存走 Outbox 和 RocketMQ，载荷为公共 OrderInventoryMessage。CheckoutDriver、OrderCheckoutImpl 和 SeckillOrderCreationService 写入 `order-created`，InventoryDeductListener 转交 InventoryMessageServiceImpl。预留成功后库存发出 `order-stock-reserved`，订单 StockReservedConsumer 经 OrderPaymentEvents 更新预留标记。其余路径如下。

| 订单发送方 | 主题 | 库存接收方 |
| --- | --- | --- |
| OrderLifecycleImpl | order-cancelled | InventoryReleaseListener |
| AfterSaleService | after-sale-stock-release | AfterSaleStockReleaseListener |
| OrderFulfillmentService | order-stock-consumed | InventoryConsumptionListener |

InventoryDeductListenerTest 验证消息委派，OrderSagaFlowContractTest 用模拟依赖验证扣减、回执入队及失败补偿幂等。这里只审阅测试源码，删除后仍需 clean 编译并运行订单及依赖测试。未验证仓外调用、外部配置或线上 Bean 查找。若发现此类依赖，暂停退役或从上述基线恢复三个文件并重新构建。保留 MQ、配置和模块依赖。

## 08 下单后购物车清理请求

按[契约审查](checkout-cart-contract-review.md)，购物车维护唯一的两行 JSON 数组。订单端用真实 CartClient、SpringMvcContract 和调用平台 JacksonConfig 映射器的测试编码器，在本地 Feign Client 截获请求。断言 POST 路径中的订单 42、唯一用户头 X-User-Id 值 17 和完整 JSON 树，覆盖大 SKU、字符串 Long、数字数量和行序。购物车端独立 MockMvc 将原文交给 CheckoutCartController，核对 HTTP 200、业务码 200 和一次完整服务调用。仅缺用户头时返回 400，服务零调用。

在仓库根目录用 Bash 和已缓存的 Maven 依赖复现。变异阶段预期退出码为 1，使用 -fae 让两端都执行。

```bash
check_checkout_cart() {
  mvn -o -B -ntp -fae -pl ecommerce-cart,ecommerce-order -am -Dtest=CheckoutCartProviderTest,CheckoutCartConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
}
f=ecommerce-cart/src/test/resources/contracts/checkout-cart-lines-v1.json
before=$(git hash-object "$f")
check_checkout_cart || exit $?
(
  trap 'sed -i s/lineKey/lineId/g "$f"' EXIT
  sed -i s/lineId/lineKey/g "$f" && check_checkout_cart
) || echo "mutation=$?"
test "$before" = "$(git hash-object "$f")" && check_checkout_cart
```

实测基线退出 0，购物车 2 项、订单 1 项通过。变异退出 1，两端各 1 项断言失败，均无执行错误。购物车 Mockito 期望 line-a、line-b，实际两行均为 lineId=null。订单 JSON 树预期 lineKey，实际请求仍为 lineId。恢复前后原样本 Git 对象哈希一致，复测退出 0，3 项全部通过。

测试替代了响应解码和服务实现，未覆盖部署时的 SpringEncoder、拦截器、真实网络或 Redis 写入，未访问生产。回退时删除两端新增测试、唯一样本并撤销本文相关变更。

## 08 订单用券请求

按[用券契约审查](coupon-use-contract-review.md)，券模块维护唯一样本，userCouponId 为字符串 "9007199254740993"，orderNo 为 "ORD-42"。订单端以 SpringMvcContract 和平台 JacksonConfig 的映射器调用真实 CouponClient.use，本地截获唯一一次 POST /api/v1/internal/coupons/use，比较完整 JSON 树。券端用 standalone MockMvc 将样本原文交给 InternalCouponController，两条分支均要求 HTTP 和业务码为 200。普通分支仅调用一次 CouponService.use，不读取 generation。受保护分支从同一请求读取一次模拟 generation，将 gen-17 透传给 LegacyCoupons.use。券端两个分支均核对精确参数、单次调用及互斥。

在仓库根目录使用 Bash 和已缓存的 Maven 依赖复现。-fae 让变异时两个模块都执行。

```bash
check_coupon_use() {
  mvn -o -B -ntp -fae -pl ecommerce-coupon,ecommerce-order -am -Dtest=CouponUseProviderTest,CouponUseConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
}
f=ecommerce-coupon/src/test/resources/contracts/coupon-use-v1.json
before=$(git hash-object "$f")
check_coupon_use || exit $?
(
  trap 'sed -i s/userCouponKey/userCouponId/g "$f"' EXIT
  sed -i s/userCouponId/userCouponKey/g "$f" && check_coupon_use
) || echo "mutation=$?"
test "$before" = "$(git hash-object "$f")" && check_coupon_use
```

实测基线退出 0，订单 1 项、券端 2 项通过。改名后退出 1，订单 JSON 树仍含 userCouponId，与样本 userCouponKey 不符。券端普通分支收到 null，Mockito 参数校验失败，受保护分支将 null 拆箱为 long 时抛出空指针异常。合计 2 项断言失败、1 项执行错误。恢复后样本 Git 对象哈希一致，复测退出 0，3 项全部通过。

字符串类型由订单端树比较约束，MVC 也可能接受数字。测试替代 Feign 传输、响应解码、认证和服务实现，未覆盖生产 Feign 自动配置、真实网络、数据库或实际核销，未访问生产。回退时删除新增两端测试和样本，撤销本文相关变更。

## 08 订单验券请求

按[验券契约审查](coupon-verify-contract-review.md)，券端维护唯一静态样本 `coupon-verify-v1.json`。两端独立写定参数。平台 Jackson 将 userCouponId 和 userId 写成字符串 "9007199254740993" 和 "9007199254740995"，将商家 Long 键写成对象成员名 "101" 和 "202"。两笔小计 100.12、23.45 和总额 123.57 均为 JSON 数字。小计之和等于总额仅是本样本条件，商家 ID 为空的订单行可能只计入总额。

订单端使用 SpringMvcContract 和平台 JsonMapper 调用 CouponClient.verify，本地截获唯一一次 POST /api/v1/internal/coupons/verify。完整请求与样本均以 BigDecimal 读取小数并比较 JSON 树，避免 double 舍入。券端用 standalone MockMvc 发送样本原文，要求 HTTP 和业务码均为 200，并核对 CouponService.verify 仅调用一次，四参精确匹配，包括每个 Long 键对应的 BigDecimal 金额。

在仓库根目录用 Bash 和缓存依赖离线复现，-fae 使变异后两端均执行。

```bash
check_coupon_verify() {
  mvn -o -B -ntp -fae -pl ecommerce-coupon,ecommerce-order -am -Dtest=CouponVerifyProviderTest,CouponVerifyConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
}
f=ecommerce-coupon/src/test/resources/contracts/coupon-verify-v1.json
before=$(git hash-object "$f")
check_coupon_verify || exit $?
(
  trap 'sed -i s/merchantAmounts/merchantSubtotals/g "$f"' EXIT
  sed -i s/merchantSubtotals/merchantAmounts/g "$f" && check_coupon_verify
) || echo "mutation=$?"
test "$before" = "$(git hash-object "$f")" && check_coupon_verify
```

实测基线退出 0，两端各 1 项通过。将 merchantSubtotals 改名为 merchantAmounts 后退出 1，两端各 1 项断言失败，无执行错误。订单端实际仍发送 merchantSubtotals。券端两个成功码仍为 200，但服务第四参为 null。恢复后样本 Git 对象哈希一致，复测退出 0，两项均通过。

字符串 ID 的线上格式由订单端树比较约束，MVC 可能接受数字。测试替代传输、响应解码和服务实现，未覆盖生产 Feign 自动配置、真实网络、数据库、验券业务计算或灰度新协议，未访问生产。回退时删除新增双端测试和样本，撤销本文相关变更。

## 08 普通收银台积分预占请求

按[积分预占契约审查](points-reserve-contract-review.md)，会员端维护唯一静态样本 `points-reserve-v1.json`。两端各自写定五个值。userId 为字符串 `"9007199254740993"`，points 为 JSON 整数 350，orderNo 为 `ORD-42`，sceneType 为 `ORDER_DEDUCTION`，idempotencyKey 为 `reserve:ORD-42`。

订单端使用 SpringMvcContract 和平台 JsonMapper 调用 MemberClient.reservePoints，本地捕获唯一一次 POST，核对完整 URL `http://ecommerce-member/api/v1/internal/member/points/reservations` 和整棵 JSON 树。会员端用 standalone MockMvc 提交同一样本原文，不注入 CheckoutDriver，要求 HTTP 200，捕获 PointsReservationService.reserve 唯一一次调用，逐项核对五个字段，包括绑定为 Long 的用户 ID。

在仓库根目录用 Bash 和缓存依赖离线复现。-fae 让首个模块失败后另一端仍能执行。

```bash
check_points_reserve() {
  mvn -o -B -ntp -fae -pl ecommerce-member,ecommerce-order -am -Dtest=PointsReserveProviderTest,PointsReserveConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
}
f=ecommerce-member/src/test/resources/contracts/points-reserve-v1.json
before=$(git hash-object "$f")
check_points_reserve || exit $?
(
  trap 'sed -i s/reservationKey/idempotencyKey/ "$f"' EXIT
  sed -i s/idempotencyKey/reservationKey/ "$f" && check_points_reserve
) || echo "mutation=$?"
test "$before" = "$(git hash-object "$f")" && check_points_reserve
```

实测基线退出 0，两端各 1 项通过。仅将样本中的 idempotencyKey 改名为 reservationKey 后退出 1，两端各 1 项断言失败，无执行错误。订单端仍发送 idempotencyKey，JSON 树不匹配。会员端 HTTP 仍为 200，服务入参的幂等键为 null。恢复后样本 Git 对象哈希一致，复测退出 0，两端各 1 项通过。

仅验证请求。字符串 ID 格式由订单端约束，MVC 可能接受数字。测试替代传输、响应解码和服务实现，未覆盖下单构造、生产 Feign 自动配置、驱动鉴权、响应契约、幂等行为、真实积分扣减或跨服务联调。未访问生产。回退时删除新增双端测试和样本，撤销本文相关变更。

## 08 普通下单失败的积分释放请求

普通下单预占成功后，若用券失败且已有有效预占号，订单会尝试释放积分。会员端维护唯一静态样本 `points-release-v1.json`。预占号为 `PR1901234567890123456`，原因为 `ORDER_CREATE_FAILED`，幂等键为 `release:20261229123000123456:ORDER_CREATE_FAILED`。

订单端独立构造参数，通过 SpringMvcContract 和平台 JsonMapper 调用 MemberClient.releasePoints，截获唯一一次 POST，核对完整 URL `http://ecommerce-member/api/v1/internal/member/points/reservations/PR1901234567890123456/release` 和整棵 JSON 树。会员端用 standalone MockMvc 向真实控制器提交样本原文，另测正文预占号冲突。两次分别要求 HTTP 200，捕获唯一一次 PointsReservationService.release 调用并核对三字段，预占号以路径为准。

在仓库根目录使用 Bash 和缓存依赖离线复现。Maven 的 `-fae` 让另一端在首端失败后继续执行。

```bash
check_points_release() {
  mvn -o -B -ntp -fae -pl ecommerce-member,ecommerce-order -am -Dtest=PointsReleaseProviderTest,PointsReleaseConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
}
f=ecommerce-member/src/test/resources/contracts/points-release-v1.json
before=$(git hash-object "$f")
check_points_release || exit $?
(
  trap 'sed -i /reason/s/MUTATED_REASON/ORDER_CREATE_FAILED/ "$f"' EXIT
  sed -i /reason/s/ORDER_CREATE_FAILED/MUTATED_REASON/ "$f" && check_points_release
) || echo "mutation=$?"
test "$before" = "$(git hash-object "$f")" && check_points_release
```

基线退出 0，订单 1 项、会员 2 项通过。只把 reason 改为 `MUTATED_REASON` 后退出 1，订单 JSON 树断言失败，会员两项服务入参断言均失败，无执行错误。还原后样本 Git 对象哈希一致，复测退出 0，三项全通过。

仅验证普通模式的 HTTP 请求。未注入 CheckoutDriver，注入时仍拒绝释放。测试替代传输、响应解码和服务实现，未覆盖下单流程、生产 Feign 自动配置、响应契约或跨服务联调。会员服务按预占号和状态处理，未使用原因或幂等键。订单忽略释放返回值，释放异常仅记日志，方法返回后的提交失败也不在此补偿路径内。测试不能证明实际释放成功、幂等性或补偿可靠性。未访问生产。回退时删除两端新增测试和样本，撤销本文相关改动。

## 08 订单验券成功响应

按[验券成功响应审查](coupon-verify-response-review.md)，两端共用券模块的 `contracts/coupon-verify-success-v1.json`。券端复用原请求，模拟服务返回完整 VO，真实控制器用 Result.ok 包装。standalone MockMvc 使用公共 JacksonConfig 的 JsonMapper，检查 HTTP 200 并以 BigDecimal 读取小数，比较完整 JSON 树。当前响应没有动态字段。

订单端从 CouponClient.verify(CouponVerifyRequest) 反射取得泛型返回类型，用公共 mapper 解码样本。断言业务码 200、消息 success、data 类型 CouponVerifyVO、valid 为 true、折扣为数字 12.34、券名为“满百优惠券”，模板 ID 字符串 "9007199254740997" 完整还原为 Long。

在仓库根目录离线运行，包含原请求回归。

```bash
mvn -o -B -ntp -fae -pl ecommerce-coupon,ecommerce-order -am -Dtest=CouponVerifyProviderTest,CouponVerifyConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
```

基线退出 0，双端各 2 项通过。仅将响应样本的 discount 改为 discountAmount 后退出 1，券端实际响应仍含 discount，订单端折扣为 null。两端各 1 项响应断言失败，无执行错误，原请求测试均通过。还原前后（基线与复测）样本 Git 对象哈希均为 `d40d57a73de14f7f819de72a7d535406075b9c49`。复测退出 0，4 项全通过。

仅本地验证，未覆盖生产 Feign 解码器、网络、数据库或验券金额计算。回退时移除新增响应测试方法及相关导入、响应样本和本文相关变更，保留请求测试及样本。

## 08 普通收银台积分预占成功响应

按[积分预占成功响应审查](member-reserve-response-review.md)，会员维护唯一的 `contracts/points-reserve-success-v1.json`。会员端复用预占请求样本，模拟服务返回预占结果，不注入 CheckoutDriver。standalone MockMvc 使用公共 JacksonConfig 的 JsonMapper 序列化真实控制器响应，检查 HTTP 200、各字段及完整 JSON 树。订单端从 MemberClient.reservePoints(MemberPointsReserveRequest) 反射取得泛型返回类型，用公共 mapper 解码样本并核对 data 类型 MemberPointsReserveResponse。

订单端的请求测试还通过 SpringMvcContract 调用 MemberClient.reservePoints。内存传输返回同一成功样本，测试解码器按 Feign 实际传入的泛型类型读取响应体，复用 assertSuccessfulReservation 校验调用结果。此路径未覆盖生产解码器或真实网络。

两端均检查 code 为 200、message 为 success、reservationNo 为 PR-42、reservedPoints 为与请求一致的 JSON 整数 350、status 为 RESERVED。status 属于协议字段，当前下单逻辑未用它判断成功。

在仓库根目录用 Bash 离线复现，第二次运行预期失败。

```bash
check_reserve_response() {
  mvn -o -B -ntp -fae -pl ecommerce-member,ecommerce-order -am -Dtest=PointsReserveProviderTest,PointsReserveConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
}
f=ecommerce-member/src/test/resources/contracts/points-reserve-success-v1.json
git hash-object "$f"
check_reserve_response
sed -i 's/"reservedPoints"/"reservedAmount"/' "$f"
check_reserve_response || echo "变异退出码 $?"
sed -i 's/"reservedAmount"/"reservedPoints"/' "$f"
git hash-object "$f"
check_reserve_response
```

基线退出 0，4 项通过。改名后退出 1，会员端完整 JSON 树不匹配，订单端缺少整数节点，两端各有 1 项响应断言失败，执行错误均为 0，请求测试均通过。还原后退出 0，4 项通过。基线与复测样本 Git 对象哈希均为 `5d19563978f42ef282dac77e42e6579159346d65`。

仅验证本地普通模式成功响应，未覆盖生产 Feign 解码器、网络、数据库、实际积分扣减或失败补偿。回退时撤销本次响应测试、样本和清单变更，保留请求契约。

## 08 订单同步释放券入口退役

基线 796f216 包含 c0f974e。按[退役审查](coupon-release-review.md)删除订单端 `CouponClient.release(CouponUseRequest)` 和对应 POST 映射。保留用券 DTO、券端同步接口、灰度逻辑和消息补偿。若发现仓外调用方，可恢复该方法和 `/api/v1/internal/coupons/release` 映射。

仓库根目录离线复现（JDK 21、Maven 4.0.0-rc-7）：

```bash
mvn -o -B -ntp -pl ecommerce-order -am -Dtest=CouponVerifyConsumerTest,CouponUseConsumerTest,OrderCheckoutBehaviorTest -Dsurefire.failIfNoSpecifiedTests=false clean test
javap -v -classpath ecommerce-order/target/classes com.ecommerce.order.client.CouponClient
```

两条命令均退出 0。验券契约 2 项、用券契约 1 项、下单行为 29 项，共 32 项通过，无失败、错误或跳过。字节码显示 methods: 2，仅有 verify 和 use，POST 路径分别为 `/api/v1/internal/coupons/verify` 和 `/api/v1/internal/coupons/use`，无 release 方法或路径。

下单测试保留折扣与用券断言，通过 Spring 事务同步管理器注册实际回调并触发完成通知。用券成功或抛错后回滚，均验证完成通知前没有释放，通知后仅调用一次释放入队，券 ID 与请求一致，订单号与写入订单及用券请求一致。提交、无券回滚、LegacyScope 生效时回滚均未调用释放入队。LegacyScope 用例在下单期间设置真实线程上下文，完成通知前清理。

仅本地模拟事务完成状态，外部客户端、订单写入和释放入队均使用 mock，未连接数据库或生产环境，未验证消息投递及迟到释放时序。

### 08 积分预占成功响应业务码类型

会员测试在 MVC 实际响应上、订单测试在成功样本解码前分别检查 `/code` 为 JSON 整数，保留原有值、整树和扩展字段验证。仅加固本地契约测试，未改变生产解码行为，未做跨服务联调。

仓库根目录离线验证（JDK 21、Maven 4.0.0-rc-7），按以下顺序执行。

```bash
mvn -o -B -ntp -pl ecommerce-order -am -Dtest=PointsReserveConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
mvn -o -B -ntp -pl ecommerce-member,ecommerce-order -am -Dtest=PointsReserveProviderTest,MemberInternalControllerTest,PointsReserveConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test -fae
mvn -o -B -ntp -pl ecommerce-member,ecommerce-order -am -Dtest=PointsReserveProviderTest,MemberInternalControllerTest,PointsReserveConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
```

1. 加固前只将 `points-reserve-success-v1.json` 的 code 改为字符串 `"200"`，订单 2 项通过，Jackson 自动转换掩盖了类型变化。
2. 加固后保留变异样本，在会员测试读取 actual 后临时将其 code 同步改为字符串。第二条命令退出 1，双端成功用例均在新增整数断言失败，其余 4 项通过。
3. 删除模拟并恢复样本，SHA-256 与变异前一致（`74d9b9cc9da5333bd0d3f7c2eaa282139768c753153067cd6311e45f1864fb16`）。第三条命令退出 0，含原控制器在内共 6 项通过，无跳过。

回退时仅撤销本次业务码测试加固提交，保留已合并历史和两份原始样本。

### 08 普通下单验券成功响应的 JSON 类型

消费端只读一次共享样本，绑定前检查 `/code` 为整数、`/data/valid` 为布尔、`/data/discount` 为数字、`/data/templateId` 为字符串，再用同一份字节按客户端实际泛型解码并保留全部值断言。提供端仍比较整树。

在含本次提交的仓库根目录用 Bash 离线复现（JDK 21、Maven 4.0.0-rc-7）。

```bash
work=$(mktemp -d)
git archive HEAD | tar -x -C "$work" && cd "$work" || exit 1
f=ecommerce-coupon/src/test/resources/contracts/coupon-verify-success-v1.json
cp "$f" original && sha256sum "$f" > checksum || exit 1
run_tests() {
  mvn -o -pl ecommerce-coupon,ecommerce-order -am -fae -Dtest=CouponVerifyProviderTest,CouponVerifyConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
}
run_tests || exit 1
for edit in 's/200/"200"/' 's/true/"true"/' 's/12\.34/"12.34"/' 's/"9007199254740997"/9007199254740997/'; do
  sed "$edit" original > "$f"
  rc=0
  run_tests || rc=$?
  echo "$edit 退出码 $rc"
  cp original "$f" && sha256sum -c checksum || exit 1
done
run_tests
```

原样与最终恢复均退出 0，4 项全过。四轮各仅改变一个字段的类型，均退出 1。每轮仅消费端 `decodesSuccessfulVerificationUsingClientReturnType` 的对应字段类型断言和提供端 `returnsSuccessfulVerificationWithStringTemplateId` 的整树断言失败，其余 2 项通过，无错误或跳过。逐轮恢复后 SHA-256 均为 `d9d7677dae3ade24d5acedc11188b1e2015e0be284b462159107668276888edc`。

仅验证本地契约，未访问生产环境，未修改运行时解码、依赖或仓库样本。回退仅撤销本次消费端测试改动及本节。

## 03/08 普通下单积分预占异常响应

按[审查记录](points-reserve-invalid-review.md)复用券后 10 元抵扣 1000 分的普通下单场景。正常响应绑定 PR1 后用券。八例分别为响应为 null、200 无 data、积分为 null 或 999、预占号为 null、空串或纯空白、500 带完整正常数据。每例核对预占一次、订单号与插入订单一致、用户和积分正确，断言 place 抛出 BusinessException，未绑定、用券或释放积分。

在仓库根目录用 Bash 离线复现，变异仅发生在临时副本中。

```bash
run_checkout_tests() {
  mvn -o -B -ntp -pl ecommerce-order -am test -Dtest=OrderCheckoutBehaviorTest -Dsurefire.failIfNoSpecifiedTests=false
}
run_checkout_tests
t=ecommerce-order/src/test/java/com/ecommerce/order/checkout/OrderCheckoutBehaviorTest.java
(
  set -eo pipefail
  tmp=$(mktemp -d)
  git archive HEAD | tar -x -C "$tmp"
  cp "$t" "$tmp/$t"
  cd "$tmp"
  sed -i '/|| !Objects.equals(response.getData().getReservedPoints(), deduction.pointsUsed())/d' ecommerce-order/src/main/java/com/ecommerce/order/checkout/OrderCheckoutImpl.java
  run_checkout_tests
)
echo "mutation exit $?"
run_checkout_tests
```

原树首测与复测均退出 0，43 项全过。副本移除积分相等检查后退出 1，仅第 3、4 例因未抛异常失败，另外 41 项通过。三轮均无错误或跳过。

按[修订 D 复核](points-reserve-error-review.md)，八例均将 place 抛出的异常交给真实 GlobalExceptionHandler，断言响应体业务码和消息。null 响应及六种 200 畸形体统一返回 `40010007 / points reservation failed`，500 用例透传 `500 / insufficient points`。仅调整积分预占失败分支，共享方法保持原样。

修订 D 前后均在原树执行上面的 `run_checkout_tests`。新增断言后旧版退出 1，43 项中仅第 2 至 7 例失败，实际业务码仍为 200。修复后退出 0，43 项全过，包含正常绑定后用券的对照。两轮均无错误或跳过。

Mockito 仅验证调用，不能证明已写入的订单、明细及库存事件会回滚，也不能证明远程补偿。当前守卫未校验 status。未连接生产环境。

## 08 第十三组 库存查询商品 SKU 归属

按[审查记录](sku-owner-review.md)，商品维护唯一的 [sku-owner-v1.json](../ecommerce-product/src/test/resources/contracts/sku-owner-v1.json)。两端加载平台 JacksonConfig，独立固定预期值，核对数字 200、字符串 success 和三个互异且超过 JavaScript 安全整数范围的十进制字符串 ID。

商品用 MockMvc 请求真实控制器，核对完整 JSON 树、SKU 单元素列表及 SPU 查询参数。缺 skuId 返回 400 且无服务调用，查无 SKU 返回成功并省略 data，且不查 SPU。库存用 SpringMvcContract 和内存 Client 核对真实 ProductClient 发出的 GET 路径与唯一查询项，按 Feign 传入的泛型解码并核对三个 Long。

在仓库根目录用 Bash 离线复现，变异期间临时修改样本，子 shell 退出时还原。

```bash
run_owner_tests() {
  mvn -o -B -ntp -fae -pl ecommerce-product,ecommerce-inventory -am test -Dtest=SkuOwnerProviderTest,SkuOwnerConsumerTest,StockMerchantServiceTest -Dsurefire.failIfNoSpecifiedTests=false
}
run_owner_tests
sample=ecommerce-product/src/test/resources/contracts/sku-owner-v1.json
before=$(sha256sum "$sample")
(
  set -e
  trap 'sed -i "s/\"merchantKey\"/\"merchantId\"/" "$sample"' EXIT
  sed -i 's/"merchantId"/"merchantKey"/' "$sample"
  run_owner_tests
)
echo "mutation exit $?"
echo "$before" | sha256sum -c - && run_owner_tests
(cd ecommerce-inventory && mvn -o -B -ntp -fae -f ../pom.xml -pl ecommerce-inventory -am test -Dtest=SkuOwnerConsumerTest -Dsurefire.failIfNoSpecifiedTests=false)
```

基线与恢复后均退出 0，商品 3 项、库存消费端 1 项及 StockMerchantServiceTest 2 项全过。变异退出 1，商品完整 JSON 比对失败，库存 merchantId 解码为 null 导致断言失败，另 4 项通过。三轮均无错误或跳过。还原后 SHA-256 校验通过，值为 `9bcadc109a358841a7a82f7bd0b2cc1e398f0d5f6663a00031aae4fb9be3a3e2`。

单独执行 `(cd ecommerce-inventory && mvn -o -B -ntp test -Dtest=SkuOwnerConsumerTest)` 因本地缺 ecommerce-common:1.0-SNAPSHOT 退出 1，未进入测试。上方最后一条命令从库存目录加载父工程并构建上游，退出 0，消费端 1 项通过。

未访问生产或外部服务，未验证服务发现、降级及完整写入流程。库存对错误码携带同商户数据、错返同商户 SKU 的处理仍需另评。回退删除两端新增测试、样本和本节，恢复 08 表行。

## 04 手工退款查询迁移前基线

按[独立审查](manual-refund-query-review.md)拆成 9 例。每例核对支付 Outbox 组合键、分页 (1, 1) 和返回的三个字段。本地成功或失败均不查订单。空页覆盖订单 200 的 REJECTED、PENDING、UNKNOWN、未识别值及空数据，另测空响应和 500 携带 REJECTED。逐例核对实际调用各一次，排除两端额外交互。

从包含测试的提交导出临时副本，离线复现如下。

```bash
(
  d=$(mktemp -d) || exit 1
  git archive HEAD | tar -x -C "$d" || exit 1
  cd "$d" || exit 1
  f=ecommerce-payment/src/main/java/com/ecommerce/payment/service/impl/PaymentServiceImpl.java
  cp "$f" original.java
  check_refund() {
    mvn -o -B -ntp -pl ecommerce-payment -am -Dtest=PaymentServiceImplTest -Dsurefire.failIfNoSpecifiedTests=false test
  }
  for change in base code reason key restored; do
    cp original.java "$f"
    case "$change" in
      code) sed -i '415,435s/ && state.getCode() == 200//' "$f" ;;
      reason) sed -i '415,435s/path("failureReason")/path("reason")/' "$f" ;;
      key) sed -i '415,435s/orderNo + ":" + requestId/orderNo + "-" + requestId/' "$f" ;;
    esac
    check_refund >"$change.log" 2>&1
    echo "$change=$?"
    grep 'Tests run:' "$change.log" | tail -1
    grep -m1 'ManualRefundResultTests\.' "$change.log"
  done
  cmp original.java "$f"
)
```

首轮与恢复后全类均 33 项通过，无跳过，源码逐字节一致。三次独立变异均退出 1。去掉响应码判断后 UNKNOWN 误返 REJECTED，读错失败原因后文案变为 null，各触发 1 项断言失败。改动组合键分隔符后 9 例均触发 Mockito 严格桩参数不匹配。

仅执行真实支付查询方法及 JSON 解析，两端依赖均模拟。未访问生产或数据库，未验证订单侧判重、消息清理或迁表后的历史完整性。回退只需还原测试和本文说明。

## 08 退役支付侧订单状态写方法

按[调用审查](payment-order-status-review.md)删除支付侧 `OrderClient.updateStatus`、对应降级实现和专用 `StatusRequest`。支付成功仍通过 outbox 发送 `order-paid`，订单端管理员 PUT 保留。

在新工作树仓根执行，排除依赖 MySQL 的集成测试。

```sh
test ! -e ecommerce-payment/target &&
mvn -o -B -ntp -pl ecommerce-payment -am '-Dtest=com.ecommerce.payment.**.*Test,!RefundLedgerMySqlTest' -Dsurefire.failIfNoSpecifiedTests=false test
cd ecommerce-payment/target/classes
javap -public com.ecommerce.payment.client.OrderClient 'com.ecommerce.payment.client.OrderClientFallback$1'
test ! -e com/ecommerce/payment/dto/request/StatusRequest.class
! javap com.ecommerce.payment.dto.request.StatusRequest
```

离线支付测试 106 项通过，含支付通知、对账、退款和结算，零跳过。接口和匿名降级类各保留审查表中七个方法，签名一致，无 `updateStatus`。DTO 字节码不存在，末条预期输出 `class not found`。

未访问外部服务或生产环境。仓外已编译调用方或动态引用可能失效，回退可撤销本次提交，无需迁移数据。

## 08 手工退款请求

按[审查](manual-refund-request-review.md)，两端共用订单的 [v1 样本](../ecommerce-order/src/test/resources/contracts/manual-refund-request-v1.json)。支付从 refund 与 refundAfterShipment 捕获命令，核对 Feign 注解和完整 JSON。订单用 MockMvc 验证绑定、一次业务调用及 HTTP 和业务码均为 200。覆盖发货前全额（false、显式 null）、发货后部分（true、12.34）、固定请求号与去除首尾空格的原因。

```bash
mvn -o -B -ntp -fae -pl ecommerce-order,ecommerce-payment -am '-Dtest=ManualRefundRequestProviderTest,PaymentServiceImplTest#manualRefundRequestV1' -Dsurefire.failIfNoSpecifiedTests=false test
mvn -o -B -ntp -fae -pl ecommerce-order -am '-Dtest=ManualRefundRequestProviderTest' -Dsurefire.failIfNoSpecifiedTests=false test
```

首条基线两端各 2 例通过。仅把 true 样本的 afterShipment 改为 afterShipping，首条支付端 JSON 树断言失败，订单被跳过。恢复后重做相同变异，用第二条验证订单端布尔字段断言失败。两次均仅第 2 例失败，退出码 1，变异 SHA-256 均为 `e87f4eb9c53b8b428d97a5518e602cf19e7ff286961e6bf30bd816f85ca03e25`。每次还原均核对原始 SHA-256 `e68ed767a8d92c9008d29fc3e9eda6f1518e170da0d81c67e47037e62fed81f1`，重跑首条均 4 例通过，无跳过。

仅离线测试，未验证真实网络、混合版本部署或退款到账。回退可撤销本次测试、样本和文档提交。

## 08 批量 SKU 查询成功响应

按[审查记录](sku-batch-review.md)，商品维护唯一的 [sku-batch-v1.json](../ecommerce-product/src/test/resources/contracts/sku-batch-v1.json)。公共 JacksonConfig 将 Long 写为十进制字符串，SkuBatchVO 的 spec 标注 NON_NULL，空值时省略该键。当前成功信封无动态字段。

商品用 MockMvc 请求真实控制器，核对两个 ids、SKU 和 SPU 查询实参及 HTTP 200。模拟服务反序返回 SPU，按 skuId 比对两条完整记录，验证不同商户和状态的关联，不限制响应顺序。订单从相邻商品源码目录读取样本，用 SpringMvcContract 捕获 ProductSpuClient 唯一一次 GET，核对路径及重复的 ids。内存返回样本后按 Feign 提供的泛型用公共配置解码，核对成功信封和两个 SkuBatchVO 的全部字段。

在仓库根目录用 Bash 离线复现。第二轮仅改变蓝杯的 merchantId，`-fae` 让双端都执行。

```bash
check_sku_batch() {
  mvn -o -B -ntp -fae -pl ecommerce-product,ecommerce-order -am -Dtest=SkuBatchProviderTest,SkuBatchConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
}
check_sku_batch
sample=ecommerce-product/src/test/resources/contracts/sku-batch-v1.json
before=$(sha256sum "$sample")
(
  trap 'sed -i s/9007199254741005/9007199254741001/ "$sample"' EXIT
  sed -i s/9007199254741001/9007199254741005/ "$sample" && check_sku_batch
)
echo "mutation exit $?"
echo "$before" | sha256sum -c - && check_sku_batch
```

基线退出 0，双端各 1 项通过。变异退出 1，商品实际返回字符串 `9007199254741001`，与样本的 `9007199254741005` 不符。订单解码得到 Long 值 `9007199254741005`，与预期 `9007199254741001` 不符。双端各 1 项断言失败，无执行错误或跳过。恢复后 SHA-256 校验通过（`e5faa47402e64a9287806ae1f6235088c57e5cce30581258945d9905f3e30a0e`），复测退出 0，两项均通过。

仅覆盖非空成功响应，未连接数据库或生产环境，未验证真实网络及生产 Feign 解码器。回退时删除两端新增测试、共享样本和本节，恢复 08 表行。

### 08 积分预占请求 JSON 类型回归

订单从 Feign 截获的实际请求体直接读树，先断言 `userId` 为字符串、`points` 为整数，再比较完整请求树。会员用公共 JacksonConfig 的 JsonMapper 对唯一请求样本原文做同样检查，再把同一份字节交给使用该 mapper 的 MockMvc 绑定，保留服务参数校验，避免 DTO 强转掩盖类型变化。

在仓库根目录每轮执行以下命令。Maven 退出后用 cmp 核实会员类路径资源已刷新，订单直接读取源文件。

```bash
mvn -o -B -ntp -fae -pl ecommerce-member,ecommerce-order -am -Dtest=PointsReserveProviderTest,MemberInternalControllerTest,PointsReserveConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
cmp ecommerce-member/{src/test/resources,target/test-classes}/contracts/points-reserve-v1.json
```

| 请求样本 | Maven 退出码 | 结果 |
| --- | --- | --- |
| 原文 | 0 | 6 例通过 |
| 仅将 `"9007199254740993"` 去引号 | 1 | 会员 userId 类型断言失败，订单完整树比较失败 |
| 恢复原文后仅将积分 350 改为 `"350"` | 1 | 会员 points 类型断言失败，订单完整树比较失败 |
| 恢复原文复测 | 0 | 6 例通过 |

四轮 cmp 均一致，MemberInternalControllerTest 两例均通过。恢复后样本 SHA-256 与初始值相同，为 `bae173e3293e0d44fadc96da716c27574e6cfe0c46aa384df27cfb951cbed588`。

仅变异样本时，订单原有完整树比较也能检出差异。实际请求未变，两轮均未触发订单新增断言。新增断言独立约束发送类型，防止样本与序列化配置同步改变时完整树仍相等。本轮未模拟同步变化，未连接真实服务或数据库。回退仅需撤销本节与两处测试改动。

## 08 验券商家不匹配失败响应 v1

券端维护唯一的 `ecommerce-coupon/src/test/resources/contracts/coupon-verify-merchant-not-in-order-v1.json`。按评审末节先试显式 `"data":null` 时，券端完整 JSON 比较失败。公共 Result 标有 `@JsonInclude(JsonInclude.Include.NON_NULL)`，实际 HTTP 200 响应为 `{"code":70010011,"message":"订单没有该店铺的商品"}`。样本按实测省略 data，订单端解码后 data 为 null。

券端 MockMvc 以原合法请求调用 InternalCouponController，验券服务桩抛出 COUPON_MERCHANT_NOT_IN_ORDER 对应的 BusinessException，经 GlobalExceptionHandler 和平台 Jackson 输出后比较完整 JSON。订单端内存 Feign 以 HTTP 200 返回样本原始字节，调用 CouponClient.verify 并独立断言业务码、消息及空数据。仅覆盖传输和解码，未运行下单流程或连接真实服务。

```bash
mvn -o -B -ntp -fae -pl ecommerce-coupon,ecommerce-order -am -Dtest=CouponVerifyProviderTest,CouponVerifyConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
cmp ecommerce-coupon/{src/test/resources,target/test-classes}/contracts/coupon-verify-merchant-not-in-order-v1.json
```

| 样本 | Maven 退出码 | 双端结果 |
| --- | --- | --- |
| 实测响应 | 0 | 两端各 3 例通过 |
| 仅改 code 为 70010012 | 1 | 券端实际仍为 70010011，订单端解码得到 70010012。各失败 1 例，原 4 例通过 |
| 还原 | 0 | 两端各 3 例通过 |

三轮均无跳过，cmp 均一致。还原前后原样本 SHA-256 均为 `7de68e95506edc91b2e8b4416955631f85ca9c440f1f4d2fa67036f4185cf76d`。回退可撤销本次测试、样本与文档提交。

## 08 普通下单积分预占状态校验

在基线 `1be1179` 上先仅应用本次测试改动，运行第一条命令。再应用 `OrderCheckoutImpl.reservePointsIfNeeded` 的状态检查，运行第二条命令。

```bash
mvn -o -B -ntp -pl ecommerce-order -am test -Dtest=OrderCheckoutBehaviorTest -Dsurefire.failIfNoSpecifiedTests=false
mvn -o -B -ntp -pl ecommerce-order,ecommerce-member -am test -Dtest=OrderCheckoutBehaviorTest,OrderCheckoutPointsReservationTest,PointsReserveConsumerTest,PointsReserveProviderTest,PointsReservationServiceImplTest -Dsurefire.failIfNoSpecifiedTests=false
```

第一条退出 1，59 例中 9 例未抛出预期的 BusinessException。固定业务码 200、预占号 PR1 和 1000 积分，仅改变 status 为 null、空串、纯空白、RELEASED、CONSUMED、CONFIRMED、UNKNOWN、reserved 或 ` RESERVED `。第二条退出 0，订单 68 例、会员 7 例全部通过，无跳过。上述异常状态均只请求一次预占，返回 40010007 和 `points reservation failed`，未绑定、未用券、未直接释放。原有 `shouldAllowPointsExactlyCoveringAfterCouponAmount` 验证精确 RESERVED 时绑定并用券。

本地测试未验证数据库回滚或远程积分恢复。上线前需核对旧版本返回的状态格式，异常响应可能留下真实预占，详见[状态审查](points-status-review.md)。回退可撤销本次提交，恢复原状态校验行为。

### 03 普通下单验券金额精度回归

在基线 `ff34a9d` 上先仅扩展并重命名参数测试，运行第一条命令。再按[金额精度审查](coupon-cent-review.md)修改 `verifyCoupon`，运行第二条命令。

```bash
mvn -o -B -ntp -pl ecommerce-order -am test -Dtest=OrderCheckoutBehaviorTest -Dsurefire.failIfNoSpecifiedTests=false
mvn -o -B -ntp -pl ecommerce-order -am test -Dtest=OrderCheckoutBehaviorTest,OrderCheckoutTest,OrderCheckoutPointsReservationTest,SeckillOrderCreationServiceTest -Dsurefire.failIfNoSpecifiedTests=false
```

第一条退出 1，62 例中仅 0.001 和 1.005 两例未返回预期的 `ORDER_FORBIDDEN`。第二条退出 0，74 例全部通过，无跳过。非整分折扣与越界值 −0.01、50.01 均在写前拒绝，不插入订单或明细、不核销、不预占积分、不写 outbox。校验时忽略尾零，保留有效折扣原值，不做舍入。原价 50.00 时，1.2300 正常核销，实付 48.77，零抵扣和全额抵扣仍通过。

仅运行本地离线单测，未运行依赖 MySQL 的事务测试。回退可用 `git revert <本次提交 SHA>` 撤销本次提交，恢复仅校验折扣范围的行为，无需回退数据库。
