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
| 09 商家归属 | AdminWarehouseController 已用 MerchantTenantSupport，OrderMerchantScope 仍经 getSpuIdsByMerchant 兼容旧数据。 | 补旧单归属回填与商品查询失败时的越权回归，再退役回查。 |

## 08 履约摘要回归

物流维护唯一[成功响应样本](../ecommerce-logistics/src/test/resources/contracts/fulfillment-summary-v1.json)。订单从 Maven 模块目录定位同一文件，需保留相邻的物流源码目录。变更响应时由物流更新样本，双方同步核对 DTO 和断言，无跨服务编译依赖。

双方检查 `POST /api/v1/internal/logistics/fulfillment-summary` 注解映射，用仅注册 `JacksonConfig` 的 Spring 上下文读取默认配置。物流用模拟服务调用真实控制器，按 JSON 树严格比对成功信封和七个字段，包括大整数订单号字符串、秒级时间、发货 3 单且签收 1 单和无轨迹的显式 null。订单按 Feign 方法返回泛型反序列化，逐字段核对，并验证信封和摘要新增未知字段时仍能读取。

在仓库根目录运行，需本地已缓存 Maven 依赖。

```sh
mvn -o -pl ecommerce-logistics,ecommerce-order -am -Dtest=FulfillmentSummaryProviderTest,FulfillmentSummaryConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
```

临时将样本的 `deliveredCount` 改为 `signedCount`，上述命令加 `-fae` 后双端均失败，恢复样本后三项测试通过。范围限于映射声明和成功响应，不经过 HTTP、实际 Feign 解码链或物流业务逻辑，不连接数据库或生产环境。

## 09 旧单商家权限设计审查

基线 `3b5dc38` 的 `OrderMerchantScope` 忽略回查状态码。既有查询测试覆盖异常和空数据，仍需验证失败响应携带匹配 ID 时不能授权。拟仅采信 200 响应中的非空 SPU ID，旧单空 SPU 不匹配。已记录的明细按商家快照判断，列表按明细展示，整单操作要求明细非空且全部归属该商家。

另需修正 `loadMerchantOrderIds` 的 SQL 条件。当前仅凭商家 ID 即可入选，未记录快照但留有商家 ID 的旧单可能在内存过滤后仍返回空明细订单并计入总数。商家 ID 分支应限定快照已记录，未记录分支仅按有效 SPU 匹配。历史回填与退役回查另议，本次仅作静态审查。
