# 下单后清购物车请求的 Content-Type 审查

静态复核基线 `bf18106`。可仅改 `CheckoutCartConsumerTest` 补齐媒体类型断言，无需调整运行时代码、依赖或样本。

## 缺口与风险

`OrderCheckoutImpl.cleanPurchasedCart` 仅在有符合条件的行时调用 `CartClient.removePurchased`。客户端与 `CheckoutCartController` 均以 `@RequestBody List<CheckoutCartLine>` 接收行数组，均未声明 `consumes`。消费端测试用 `template.body(...)` 写入 JSON，模拟客户端直接返回 HTTP 200。提供端 `CheckoutCartProviderTest` 在 MockMvc 请求中主动设置 JSON，覆盖正常绑定和缺少用户头时的 400。即使消费端漏发媒体类型，两端测试仍可能通过，实际请求却可能在正文转换时被拒绝，导致已购行残留。

## 实现与验收建议

- 参考 `CouponUseConsumerTest`，用 `JacksonConfig` 的 `JsonMapper` 构造优先注册的 `JacksonJsonHttpMessageConverter`，通过 `FeignHttpMessageConverters` 提供给 `SpringEncoder`。两个场景共用真实 `CartClient` 接口与 `SpringMvcContract`，在本地截获请求，不手填媒体类型。
- 成功场景只发送一次 `POST /internal/cart/orders/42`，唯一用户头值为 `17`。忽略头名大小写汇总所有 `Content-Type` 值，要求恰好一个。用 `MediaType.parseMediaType` 解析并以 `equalsTypeAndSubtype` 精确匹配 `application/json`，允许字符集等参数，拒绝通配符及重复值。
- 继续按 JSON 树比对完整 `checkout-cart-lines-v1.json`，保留行序、大整数及零值的字符串类型。核对解码类型 `Result<Void>` 和成功样本的 200、success、空数据，保留 HTTP 200 下业务码 409 与原消息断言。
- 离线运行两端契约测试，临时换回旧编码器并保留新断言，确认失败定位到媒体类型。恢复后核对文件哈希并复测。

本次仅静态审查。上述测试只能验证指定的本地编码配置，无法证明部署时的转换器、拦截器、网络传输或实际购物车清理结果。
