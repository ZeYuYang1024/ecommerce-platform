# 下单验券成功响应审查

基于 `9f8f1c9`。现有两端请求测试都能在没有验券数据的情况下通过，无法发现成功响应中优惠金额丢失或类型变化。

## 现有覆盖

- 券端 `CouponVerifyProviderTest` 用 standalone MockMvc 校验请求绑定、HTTP 状态和业务码。模拟服务未设置返回值，`InternalCouponController.verify` 将 null 传给 `Result.ok`，公共 `Result` 的 NON_NULL 策略会省略 data。
- 订单端 `CouponVerifyConsumerTest` 捕获真实 Feign 请求，但返回空响应体，解码器直接构造 `Result.ok()`。即使 data 被解成普通 Map，现有测试也无法发现。

## 成功响应与金额风险

两端对 POST `/api/v1/internal/coupons/verify` 都声明返回 `Result<CouponVerifyVO>`。公共 `Result.ok(vo)` 设置 code 为数字 200、message 为字符串 success，data 包含以下字段。

| data 字段 | JSON 表示 | 订单端用途 |
| --- | --- | --- |
| valid | 布尔值 true | 缺失时 Java 基本类型默认为 false，验券失败 |
| discount | 十进制数 | 绑定为 BigDecimal，直接从原价扣除 |
| couponName | 字符串 | 保留券名，当前下单计算未读取 |
| templateId | 十进制整数字符串 | 还原为 Long，当前下单计算未读取 |

`OrderCheckoutImpl.verifyCoupon` 拒绝空结果、非 200、空 data、无效券或空折扣，也拒绝负值及超过原价的折扣。若 discount 改名，合法订单可能被拒绝。若金额发生精度损失但仍在范围内，校验仍可能通过，影响券后金额和后续积分抵扣基数。

## 建议验证方式

1. 复用券模块的 `contracts/coupon-verify-v1.json` 请求，两端共享一份独立维护的成功响应样本。让模拟服务返回字段齐全的 VO，由真实控制器包装。为 standalone MockMvc 显式配置使用公共 `JacksonConfig` 中 JsonMapper 的转换器，校验 HTTP 200、稳定字段的值及 JSON 类型。当前 Result 没有动态字段。
2. 公共配置将 Long 和 long 序列化为字符串。选用超过 JavaScript 安全整数范围的模板 ID（如 `"9007199254740993"`），券端检查引号对应的字符串类型，订单端检查完整 Long 值。金额使用非零小数，读取 JSON 数字时保留 BigDecimal 精度，避免经过 double。
3. 订单端从 `CouponClient.verify(CouponVerifyRequest)` 获取实际泛型返回类型，以公共 mapper 构造对应 JavaType 并读取同一样本。确认 data 是 CouponVerifyVO，逐项核对业务码、有效性、折扣、券名及模板 ID。仅用 Result.class 会丢失 data 的类型信息。
4. 后续可仅将响应样本的 discount 改名。券端应发现字段不匹配，订单端应因解码失败或折扣缺失而失败。恢复样本后连同请求测试复测。本次仅做静态审查。
