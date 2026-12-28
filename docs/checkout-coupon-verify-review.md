# 下单验券请求审查（457e216）

**结论**　订单端和券端的请求定义一致，现有测试未覆盖两份 DTO 之间的 JSON 传输。

有券时，`OrderCheckoutImpl.verifyCoupon` 将 `userCouponId`、`userId`（均为 Long）、扣券前原价 `orderAmount`（BigDecimal）和 `merchantSubtotals`（Map<Long, BigDecimal>）依次写入 `CouponVerifyRequest`。`CouponClient.verify` 发送 `POST /api/v1/internal/coupons/verify`，`InternalCouponController.verify` 用 `VerifyCouponRequest` 接收并按同一顺序传给 `CouponService.verify`。

**金额风险**　原价包含全部行，只有商家 ID 非空的行参与分组。两商家小计之和等于原价仅适用于全部行都有商家的样本。`CouponServiceImpl.verify` 对平台券使用原价，对商家券按模板商家 ID 取小计。缺项、负数或超过原价会拒券。两商家金额错配但仍在范围内时，可能误判门槛或算错折扣及其上限。

**测试缺口**　`OrderCheckoutBehaviorTest` 在模拟客户端检查原价 100.00 和小计 65.00、20.00，`OrderCheckoutTransactionTest` 核对四参对象。`CouponServiceImplTest` 直接调用服务，覆盖商家缺失、门槛和折扣。建议用同一份 v1 JSON 样本捕获真实 Feign 接口发出的路径、方法和全字段，再用 MockMvc 验证四参，重点检查两个不同 ID 的顺序、JSON 对象键转回 Long 以及两笔不同小数金额的 BigDecimal 精度。
