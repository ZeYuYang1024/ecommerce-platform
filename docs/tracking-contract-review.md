# 买家物流轨迹响应契约审查

**结论**　两端独立定义的 `TrackingVO` 和 `TraceNode` 目前字段与类型一致。现有查单测试能发现发货单 ID 传错，但节点字段改名后，订单端可能仍返回成功，买家看到的描述或位置却为空。建议按计划补一份双端共用的轨迹样本。

## 实际调用链

1. `BuyerLogisticsController` 接收 `GET /api/v1/orders/no/{orderNo}/logistics`。`OrderQueriesImpl.buyerTracking` 用用户 ID 和订单号查买家订单，再用订单 ID 调 `getShippingByOrderId`。查单返回空、非 200 或 data 为空时返回 404，否则用 `data.id` 调 `LogisticsClient.getTrackingByShippingId`，直接返回其结果。
2. Feign 与 `InternalLogisticsController.getTracking` 对应 `GET /api/v1/internal/logistics/tracking/shipping/{shippingId}`。客户端显式指定变量名，控制器依赖参数名推断。控制器返回 `Result.ok(shippingService.getTracking(shippingId, null))`，第二个参数是商家 ID。
3. `ShippingServiceImpl` 按轨迹时间降序查询，`buildTrackingVO` 按原顺序映射节点。查不到承运商时 `providerName` 可为空。

## 覆盖缺口与验收建议

`ShippingByOrderProviderTest` 只验证查单。`BuyerLogisticsControllerTest` 读取查单样本后模拟返回空的轨迹对象，校验对象身份、调用顺序和查单失败短路。`ShippingServiceImplTest` 覆盖服务逻辑。这些测试均未验证轨迹 JSON 跨两份 DTO 的传递。

- 仅在物流模块维护 `src/test/resources/contracts/tracking-v1.json`。两端核对 GET 路径和有效变量名。直接调用真实内部控制器，验证传入查单样本的发货单 ID `9007199254740995` 和 null。该 ID 属于路径参数，无需加入响应。
- 使用公共 `JacksonConfig`，物流端比较完整 JSON 树，锁定 `code=200`、`message=success` 和 data 的七个字段 `shippingNo`、`providerName`、`providerCode`、`trackingNo`、数字 `shippingStatus`、`shippingStatusText`、`tracks`。两节点按时间降序，分别核对 `time`（`yyyy-MM-dd HH:mm:ss`）、`desc`、`location`、`eventType`，位置一处有值、一处显式为 null，防止漏键被当成空值。
- 订单端按 Feign 方法实际返回泛型读取同一样本，逐字段、按索引断言。另向副本加入未知字段并复核已知值。两端分别临时改名一个有值的节点字段，确认测试失败后恢复。

本次为静态审查。模拟服务并直接调用控制器可验证响应映射，无法验证实际 HTTP 绑定、Feign 解码器配置或数据库排序。
