# 订单验券请求契约审查（A）

**两端路径、字段和 Java 类型一致。现有测试未覆盖商家小计从 Feign 编码到 MVC 绑定的过程。** 若小计字段丢失，平台券仍可按总额验券，商家券却会因找不到对应商家而失败。

## 调用链与缺口

- `OrderCheckoutImpl:128–139,240–249` 按单价乘数量累计原始总额，仅对商家 ID 非空的行按商家合并小计。无券时跳过调用。因此两商家小计之和等于总额是本次样本条件，不能推为所有订单的约束。
- `CouponClient.verify` 将 `CouponVerifyRequest` 发往 `POST /api/v1/internal/coupons/verify`。`InternalCouponController:24–28` 用独立的 `VerifyCouponRequest` 绑定，按顺序将 `Long userCouponId`、`Long userId`、`BigDecimal orderAmount`、`Map<Long, BigDecimal> merchantSubtotals` 直接传给 `CouponService.verify`，不走 use 的授权分流。
- `CouponServiceImpl:381–393` 按模板商家 ID 取小计，用于门槛、折扣计算和折扣封顶。即使总额正确，调换两家金额也可能改变结果。
- `OrderCheckoutBehaviorTest:166,212` 用 `verify(any())` 模拟客户端。`CouponServiceImplTest:161–194` 直接传入 Java 参数验证金额规则。`CouponUseConsumerTest` 和 `CouponUseProviderTest` 的共享样本只覆盖 use。

## 后续验收建议

1. 券端在 `src/test/resources/contracts/coupon-verify-v1.json` 维护唯一静态样本。两端分别写定输入或预期，不从样本反推。取两个不同且超过 JS 安全整数上限的 Long ID、两个不同商家键和两笔不同小数金额，精确相加得到总额。
2. 沿用 use 的 SpringMvcContract、平台 JsonMapper 和本地替代传输，调用真实 Feign 接口，断言仅一次 POST、完整路径和完整 JSON。`JacksonConfig:44–45` 将 Long 值写成字符串，商家键为 JSON 对象成员名。按平台实测锁定金额节点类型，数字用 BigDecimal 精确读取和比较，避免经 double 中转。
3. standalone MockMvc 发送样本原文，断言 HTTP 200、业务码 200。核对服务仅调用一次，四参精确匹配，包括两个 Long 键及各自金额。仅看成功码会漏掉空小计。临时改名样本中的 `merchantSubtotals` 应使双端均失败，恢复后复测。

A 仅做本地静态审查。双端测试及改名验证留给 B、C。排除运行时变更、真实网络、数据库、响应解码和灰度新协议。
