# 订单用券请求契约审查（A）

**结论：建议补一份双端共用的 use 请求样本。** 当前两端路径、字段和 Java 类型一致。缺口在于两端 DTO 独立演进，现有测试无法同时约束订单发出的 JSON 和券端实际绑定的核销参数。

## 核实依据

- `OrderCheckoutImpl:218–229` 在有券时将用户券 ID 和生成的订单号传给 `CouponClient.use(CouponUseRequest)`，返回为空或业务码非 200 即失败。回滚时注册的回调调用 `enqueueCouponReleaseQuietly`，下单没有直接调用 `CouponClient.release`，本次排除 release。
- `OrderCheckoutTransactionTest:181` 已验证传给模拟客户端的 DTO 值，未经过 Feign 编码。`JacksonConfig:44–45` 将 Long 写成字符串，单看 Java 参数无法发现线上请求字段改名或类型变化。
- `InternalCouponController.use` 绑定独立的 `UseCouponRequest`，再按 `guarded.getIfAvailable()` 分流。`CouponCheckoutMySqlTest:268–273` 已用手写数字 ID 901 验证受保护路径的 403、200 和订单绑定，未覆盖订单端生成的字符串大整数或普通分支。`CouponServiceImplTest` 直接调用服务，无法发现 MVC 错绑。

## 建议与验收边界

1. 唯一样本放在 `ecommerce-coupon/src/test/resources/contracts/coupon-use-v1.json`。固定 `userCouponId` 为字符串 `"9007199254740993"`（超过 JavaScript 安全整数范围），`orderNo` 用非纯数字字符串。测试输入和预期参数独立写定，避免从待测 DTO 反向生成样本。
2. 参照 `CheckoutCartConsumerTest`，用 SpringMvcContract 和平台 JacksonConfig 的 JsonMapper 调用真实 CouponClient.use，本地替代 Feign 传输，断言仅一次 `POST /api/v1/internal/coupons/use`，比较完整 JSON 树，捕获增删字段及字符串变数字。
3. 券端 standalone MockMvc 将同一文件原文作为 JSON 发给真实控制器。普通分支只调用 `CouponService.use(id, orderNo)`，不取 generation。受保护分支模拟 `CheckoutAuth.generation(http)` 返回固定值，只调用 `LegacyCoupons.use(orderNo, id, generation)`。分别校验精确参数、次数、另一分支未调用、HTTP 200 和响应体 code 200，避免空参数被模拟服务接受后误判成功。
4. 后续离线运行两端测试，临时改名样本中的 `userCouponId`，确认订单端树比较及券端参数绑定均能发现漂移，恢复后复测。MVC 可能接受数字 ID，字符串类型由订单端断言保证。

本审查仅静态核对。上述测试方案不验证生产 Feign 自动配置、真实网络、鉴权、数据库或实际核销行为。
