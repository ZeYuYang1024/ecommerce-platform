# 架构方案复核

对照 `41747df` 与 architecture-review-2026-12-26.html，未查生产。03 已完成实现及四服务隔离联调，本轮先补 08 物流履约摘要契约回归。

| 方案 | 当前证据 | 剩余决策 |
| --- | --- | --- |
| 01 Outbox 投递 | 已有 DefaultOutboxRelay。phase-4.1-local-closure-review.md 确认本地验收通过。 | Phase 4 生产发布未完成，试点和 Phase 5 待授权。 |
| 02 Saga 上下文 | `1530fc2` 已移除内存上下文和协调器。PaymentServiceImpl 直接构造 OrderPaidMessage。 | 已完成，保留重放测试。 |
| 03 收银台 | [四服务验证记录](checkout-03/implementation-final.md) 已覆盖订单、会员、券与支付。 | 默认关闭灰度，放量前仍需补齐 V01–28 验收缺口。 |
| 04 手工退款 | AfterSaleService 用 Outbox 记录拒绝、查询请求，PaymentServiceImpl.manualRefundResult 查退款事件。 | 清理消息可能影响判重和结果查询。需持久化退款状态并兼容历史请求。 |
| 05 发货占用 | OrderFulfillmentClaims 已封装 占用与释放。物流 ManagedOutboundService.processPending 仍跨服务释放占用。 | 先验证租约过期与取消重试竞态，再决定是否合并状态机。 |
| 06 双账本 | inventory 的 StockServiceImpl.setStock 调逻辑库存，warehouse 的 reconcileCount 调实物库存。 | 先定义在途、占用与可售量口径，按 SKU 只读对账。 |
| 07 订单拆分 | OrderInternalController 已独立，order-deep-modules-final-report.md 记录七个能力本地验收。 | 补真实跨服务联调。 |
| 08 契约归属 | 物流维护履约摘要 v1 样本，双方保留各自的 FulfillmentSummaryVO，双端定向测试通过。 | 其余接口与公共模块拆包另行评估。 |
| 09 商家归属 | `6f547ef` 已收紧旧单 SPU 回查授权，分页候选与明细归属判断一致，新增隔离 MySQL 回归。 | 回填并核验历史归属后，再退役商品回查。 |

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
