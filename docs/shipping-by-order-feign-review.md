# 买家运单定位 Feign 消费契约审查

## A0 结论

基线 c1cdbf1 与 9a4fc1f 文件树一致。建议按计划仅新增订单侧 `ShippingByOrderConsumerTest`，保留原测试。`ShippingByOrderProviderTest` 用 MockMvc 校验提供端成功响应。`BuyerLogisticsControllerTest` 反射检查映射、直接解码样本，再 mock 客户端验证调用顺序及失败短路。两者均无法发现 Feign 生成的 URL 多出查询参数。`TrackingConsumerTest` 的本地拦截方式可复用。

## 验收与风险

- 用 `SpringMvcContract` 创建 `LogisticsClient` 代理，本地 `Client` 记录请求。两例各断言一次 GET、body 为 null、完整 URL 等于 `http://ecommerce-logistics/api/v1/internal/logistics/shipping/by-order/9007199254740993`，排除额外 query。
- 用 `JacksonConfig` 的 mapper 按 Feign 传入的 `Type` 解码物流侧唯一的 `contracts/shipping-by-order-v1.json`。断言 code 200、message 为 success，且 `ShippingOrderLookupVO` 唯一字段 id 为 `9007199254740995L`。样本中的 orderId、shippingNo 是额外字段。`buyerTracking` 用订单 ID 定位，再以返回的运单 ID 查轨迹，混用两个大整数会查错轨迹。
- 另构造 HTTP 200、业务 code 404、data 为 null 的响应并断言解码结果。提供端控制器直接用 `Result.ok` 包装服务返回值，该用例仅验证消费兼容性，不能据此推断提供端缺单行为。HTTP 404 会走 Feign 默认错误处理。本地测试不覆盖线上配置或网络。

## 建议变异（本次未执行）

后续在隔离工作副本中，仅将该方法的 `@GetMapping` 改为显式 `value` 保留原路径，并添加 `params = "probe=1"`。原反射断言仍能通过，新测试应因 URL 多出 `?probe=1` 失败。核对失败位置，排除编译或初始化错误。撤销该处变异，按计划离线复跑四个测试类并确认生产文件无差异。
