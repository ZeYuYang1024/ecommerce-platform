# 买家轨迹 Feign 回归审查

**A0 通过，建议按计划补测。** 审查基线 `7ec280c` 与 `aa65212` 文件树一致。

- 物流端 `TrackingProviderTest` 用 MockMvc 校验大 ID、服务入参及完整响应与 `tracking-v1.json` 一致。订单端控制器测试和数据库夹具使用模拟客户端。`TrackingConsumerTest` 已校验映射注解、反射返回类型的直接解码和未知字段兼容，但未执行 Feign 代理，无法发现路径展开错误或代理传给解码器的泛型丢失。
- 保留原测试，沿用 `FulfillmentSummaryConsumerTest` 的内存 Client 和 SpringMvcContract。通过真实 `LogisticsClient.getTrackingByShippingId` 分别读取原样本和新增 `providerPhone`、`stationCode` 的样本。每次应仅发出一次无正文 GET，完整 URL 固定为 `http://ecommerce-logistics/api/v1/internal/logistics/tracking/shipping/9007199254740995`。这是运单 ID，与响应中的快递单号不同。
- 测试解码器应按 Feign 实传 Type 使用平台 Jackson，避免硬编码类型掩盖错误。两次均复用 `assertTracking` 核对全部字段、节点顺序、时间和空位置。预期 URL 独立于调用参数，便于仅改变调用 ID 验证断言能捕获偏差。

本次仅静态审查。A2 仍需离线运行双端测试、验证错误 ID 触发 URL 断言并恢复复测。内存测试不覆盖部署时的解码器、服务发现或网络行为。无需访问生产、数据库或修改运行时代码，回滚仅撤销新增测试和本文。
