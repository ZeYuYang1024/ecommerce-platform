# 下单验券请求 v1 独立复核

基线 `457e216`。A 静态复核通过。现有 OpenFeign 和 Spring 测试依赖支持设计方案，建议按 B、C 继续。

## 请求链路

- `OrderCheckoutImpl:128–139,244–249` 按商家累加行金额，将券实例 ID、用户 ID、原始总额和商家小计依次传给 `CouponVerifyRequest`。总额包含全部行，只有商家 ID 非空的行计入小计，因此两家小计之和等于总额是本样本的条件。
- `CouponClient.verify` 与 `InternalCouponController.verify` 对应 `POST /api/v1/internal/coupons/verify`。券端独立的 `VerifyCouponRequest` 绑定后按同一顺序传入 `CouponService.verify`。`CouponServiceImpl:383` 按券模板的商家 ID 查小计，丢失键会影响商家券可用性。
- 公共 `JacksonConfig` 将 Long 写成字符串。`userCouponId`、`userId` 应为不同的十进制字符串，至少一个取大于 2^53 的奇数。`orderAmount` 为 JSON 数字，`merchantSubtotals` 为对象，键为商家 ID 字符串，值为数字。券端应还原为两个 Long、BigDecimal 和 Map<Long, BigDecimal>。

## 覆盖缺口与验收建议

`OrderCheckoutTransactionTest` 校验传给模拟客户端的 DTO，`CouponServiceImplTest` 直接验证商家券规则。未发现覆盖该请求的 Feign 编码或控制器 HTTP 绑定测试。

订单端可沿用 `CheckoutCartConsumerTest` 的跨模块样本路径和请求捕获方式。该先例手写请求体，验券应改用 SpringEncoder 和平台 JsonMapper 对应的消息转换器，断言方法、路径、JSON 媒体类型及完整字段、类型和值。两端共读 `ecommerce-coupon/src/test/resources/contracts/coupon-verify-v1.json`，选两家不同的含分小计。券端 MockMvc 显式使用平台转换器，校验成功响应及服务四个实参。后续分别变异订单字段名和券端 ID 传参顺序，确认对应测试失败后还原复测。
