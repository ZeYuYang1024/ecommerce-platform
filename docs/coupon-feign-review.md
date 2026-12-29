# 08 订单验券成功响应的 Feign 解码审查

基线 `98ecbf2`。建议补齐一次 Feign 调用从响应体到返回对象的验证。沿用券端已有成功契约，保持 [十四组契约的归属](remaining-options.md) 和公共 DTO 不变。

## 现有证据

- [请求审查](coupon-verify-contract-review.md) 关注商家小计。当前 `CouponVerifyConsumerTest:28–53` 已验证一次 POST、完整 URL 和请求 JSON 树，但内存客户端返回的 HTTP 200 没有响应体，decoder 固定返回 `Result.ok()`，调用方丢弃返回值。即使 decoder 忽略响应和泛型，这条测试也能通过。
- 同类第 59–78 行独立检查样本节点，再反射读取 `CouponClient.verify` 的泛型返回类型并直接绑定样本。它没有经过 Feign 传入的 type 或响应流。[上轮变异](coupon-verify-types-review.md) 发现给 discount 加引号仍可通过旧消费测试，因此要保留绑定前的节点检查，防止类型转换掩盖协议变化。
- `CouponVerifyProviderTest:58–74` 模拟服务返回值，经 MockMvc 检查 HTTP 200 和成功响应整树。它能发现输出字段漂移，但不执行订单客户端。
- `CouponClient:15` 声明返回 `Result<CouponVerifyVO>`。有券时，`OrderCheckoutImpl:240–264` 要求结果和 data 非空、业务码为 200、valid 为真且 discount 非空。折扣为负或超过原总额也会拒单。couponName 和 templateId 属于响应契约，该分支不使用它们判断能否下单。

## 建议与验收

1. 参照 `PointsReserveConsumerTest:33–51`，让内存客户端把券端唯一的 `ecommerce-coupon/src/test/resources/contracts/coupon-verify-success-v1.json` 原始字节放入 HTTP 200 响应。测试 decoder 用平台 JsonMapper 从 `response.body().asInputStream()` 读取，按 `mapper.getTypeFactory().constructType(type)` 绑定。避免在 decoder 内重读文件或硬编码目标类型。
2. 用同一断言方法检查 Feign 实际返回值和独立反射结果。要求业务码 200、消息 `success`、data 实例为 CouponVerifyVO、valid 为真、discount 按 BigDecimal 数值等于 12.34、couponName 为“满百优惠券”、templateId 等于 `9007199254740997L`。保留原请求断言及整数码、布尔 valid、数字 discount、字符串 templateId 的节点断言。
3. 后续离线分别运行两端测试并记录样本 SHA-256。仅将成功样本的 discount 改名，分别确认 Feign 调用用例和提供方整树比较失败。消费端仅反射用例失败不足以证明新增覆盖。恢复原字节、核对哈希并复测两端。

本次仅静态审查。上述验收留给实施阶段，覆盖范围限于测试 decoder，不验证生产解码配置、真实网络或降级行为。回退时仅撤销后续测试增量与对应记录。

本次审查以远端 master 基线 `98ecbf2` 为准，本地起点 `457e216` 尚无 `CouponVerifyConsumerTest.java`。
