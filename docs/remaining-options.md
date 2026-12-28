# 架构方案复核

对照 `41747df` 与 architecture-review-2026-12-26.html，未查生产。03 已完成实现及四服务隔离联调，本轮复核 05 订单端过期清理与续租交错。

| 方案 | 当前证据 | 剩余决策 |
| --- | --- | --- |
| 01 Outbox 投递 | 已有 DefaultOutboxRelay。phase-4.1-local-closure-review.md 确认本地验收通过。 | Phase 4 生产发布未完成，试点和 Phase 5 待授权。 |
| 02 Saga 上下文 | `1530fc2` 已移除内存上下文和协调器。PaymentServiceImpl 直接构造 OrderPaidMessage。 | 已完成，保留重放测试。 |
| 03 收银台 | [四服务验证记录](checkout-03/implementation-final.md) 已覆盖订单、会员、券与支付。 | 默认关闭灰度，放量前仍需补齐 V01–28 验收缺口。 |
| 04 手工退款 | AfterSaleService 用 Outbox 记录拒绝、查询请求，PaymentServiceImpl.manualRefundResult 查退款事件。 | 清理消息可能影响判重和结果查询。需持久化退款状态并兼容历史请求。 |
| 05 发货占用 | OrderFulfillmentClaims 已封装占用与释放。物流 ManagedOutboundService.processPending 仍跨服务释放占用。 | 拟先补订单端清理与续租回归。跨服务取消重试与状态机合并另评。 |
| 06 双账本 | inventory 的 StockServiceImpl.setStock 调逻辑库存，warehouse 的 reconcileCount 调实物库存。 | 先定义在途、占用与可售量口径，按 SKU 只读对账。 |
| 07 订单拆分 | OrderInternalController 已独立，order-deep-modules-final-report.md 记录七个能力本地验收。 | 补真实跨服务联调。 |
| 08 契约归属 | 物流维护履约摘要 v1 样本，双方保留各自的 FulfillmentSummaryVO，双端定向测试通过。 | 其余接口与公共模块拆包另行评估。 |
| 09 商家归属 | `6f547ef` 已收紧旧单 SPU 回查授权，分页候选与明细归属判断一致，新增隔离 MySQL 回归。 | 回填并核验历史归属后，再退役商品回查。 |

## 05 过期扫描与续租交错（拟补）

复核基线 `9b52afa`。`ShippingClaimCleanupJob.cleanup()` 经 `ClaimCleanup` 调用 `ShippingEvidenceService.cleanup()`，全局扫描 `findExpired()` 后逐行核查。既有 `OrderFulfillmentTest` 用模拟 Mapper 验证单行异常后继续清理。隔离 MySQL 测试 `zeroRowsKeepsOriginalEvidenceDecision` 在按订单查询 `findExpiredForOrder` 后删除行，无法验证同键记录仍在时两条写语句的 `expires_at <= NOW()` 条件。

拟沿用 `ShippingEvidenceTransactionTest`，手动调用真实清理入口，每例放入一条非托管过期占用。现有 SQL hook 在查询执行后、结果交回服务前可拦截 `ShippingClaimMapper.findExpired `（含尾随空格）。续租组在此用独立连接提交同一 `(order_id, shipping_no)` 的续租，记录数据库中的新到期时间，断言 hook 命中一次，在 `finally` 中移除 hook，无需等待计时器。

| 物流桩返回的发货数 | 应执行的条件写 | 扫描后续租 | 未续租对照 |
| --- | --- | --- | --- |
| 0 | `releaseExpired` | 影响 0 行，保留新租期 | 影响 1 行，记录删除 |
| 1 | `confirmExpired` | 影响 0 行，保留新租期 | 影响 1 行，到期时间置为 NULL |

清理会捕获单行运行时异常。各例须核对物流查询、目标 SQL 恰好执行一次及实际影响行数，另一条写语句不执行。回查保留行的`order_id`、`shipping_no`、`shipping_id` 和 `managed`，续租组还须确认到期时间与续租提交值一致且晚于数据库当前时间。非托管路径不调用仓库，无法据此推断远端取消或重试安全性。本轮仅涉及测试和文档，回退时撤销对应变更即可。

拟在仓库根目录用以下脚本运行完整测试类，需本地 Docker、OpenSSL 和已缓存的 Maven 依赖。脚本提供临时 MySQL 和启用测试所需的 `ORDER_PHASE1_MYSQL_PORT`。新增场景结果待验证。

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
