# 未发货取消契约独立审查

**结论：A0 通过。** 当前 HEAD `6bd2900` 与本地 `origin/master`（`3d997f4`）文件树一致。全仓有 15 份契约 JSON，取消场景仅有仓库模块的 `cancel-unshipped-v1.json`。建议仅增强订单侧 `CancelUnshippedConsumerTest`。

## 调用与风险

`ShippingEvidenceService:106` 在发货汇总为零且托管申领有运单 ID 时调用 `WarehouseShipmentClient.cancelUnshipped`。仓库控制器将出库服务的布尔值包装为 `Result<Boolean>`。true 返回 `NONE`，允许释放；false 返回 `SHIPPED_WITHOUT_SHIPMENT`，保留申领。业务码非 200 或 data 为空时 `requireData` 抛错。错误的运单 ID 可能取消其他出库单，误读布尔值可能导致错误释放。物流侧 `ManagedOutboundService:77` 使用独立客户端，不在本次覆盖范围。

## 缺口与验收

提供方 MockMvc 验证大 ID 传递和响应，`ShippingEvidenceTest` 模拟仓库结果。现有消费测试检查注解并直接反序列化，无法发现 Feign 生成请求时追加的查询参数，也未验证调用次数和请求体。

沿用 `ShippingByOrderConsumerTest` 的本地截获方式可行。保留映射和泛型断言，以真实接口和 `SpringMvcContract` 创建代理，用 `JacksonConfig` 按 Feign 传入的 Type 解码。复用 releasable、retained，另构造 HTTP 200、业务码非 200 且 data 为空的响应，核对业务码、消息及数据。每例仅允许一次 PUT，body 为 null，完整 URL 必须等于下列值，排除查询串。

`http://ecommerce-warehouse/api/v1/internal/warehouse/outbounds/shipping/9007199254740993/cancel-unshipped`

A2 应离线运行计划中的三组测试，临时追加查询参数确认 URL 断言失败，恢复后复测并检查生产文件无变更。本审查仅做静态核查，未验证线上配置、网络或数据库。
