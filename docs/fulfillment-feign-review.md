# 履约摘要 Feign 契约审查

基线 `2e87f45`。建议按计划增加独立消费测试。现有测试已覆盖嵌套响应的直接反序列化，缺口是 Feign 代理生成的请求和传给解码器的实际返回类型。

## 已有证据

- 物流侧 `FulfillmentSummaryProviderTest` 分别检查控制器映射、请求参数，并用模拟服务直接调用控制器，将平台 Jackson 输出与物流模块唯一的 `contracts/fulfillment-summary-v1.json` 做整树比较。这里没有经过 HTTP 请求体绑定。
- 订单侧 `FulfillmentSummaryConsumerTest` 校验注解和 `List<Long>`，从反射返回类型构建 Jackson 类型，读取原样本及新增外层 requestId、首项 carrierName 的副本。保留这两种读取和原有断言。
- 公共 `JacksonConfig` 为 Long 和 long 注册字符串序列化器，也注册了 LocalDateTime 读写器。订单号字符串回读依赖 Jackson 的类型转换，已有断言检查具体 Long 值。计数为 int，缺字段时可能落为零。

## 建议验收

沿用 `CouponVerifyConsumerTest` 的 SpringMvcContract、平台 JsonMapper 和内存 Client，调用真实 `LogisticsClient.getFulfillmentSummary`。捕获请求，断言 POST 和固定测试基址加 `/api/v1/internal/logistics/fulfillment-summary` 的完整 URL，排除额外查询串。将请求体解析成树，与独立字面量 `["9007199254740993","9007199254740995"]` 比较。两者均超过 JavaScript 安全整数上限。用同一编码器生成期望值或转成 Long 列表再比较，会漏掉字符串变数字的回归。

内存 Client 返回 200 和物流样本原始字节。解码器从响应流读取，以 Feign 传入的 type 构造完整 Jackson 类型。复用 assertResponse 检查两项顺序、状态、时间、空轨迹与计数。硬编码目标类型会掩盖泛型丢失。

后续变异只改首项 shippingCount 键名。提供方整树比较应失败，消费方首项期望 3，缺失后默认 0 也会失败。第二项本来为 0，单改它无法可靠检出。分别确认提供方与新增方法失败，核对原始哈希并恢复后复测。本次仅静态审查，未改样本。此设计验证测试编解码器下的代理调用，生产 HTTP、消息转换器和服务端入参绑定仍未覆盖。
