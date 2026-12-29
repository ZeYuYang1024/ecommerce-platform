# 下单用券请求编码审查

**结论：方案 B 通过源码审查。** 风险低，限改 `CouponUseConsumerTest`。本次未运行测试，正反例验证留给 C。

## 调用与覆盖

- `OrderCheckoutImpl:218–223` 在用户券 ID 非空时，将该 ID 和当前订单号封装为 `CouponUseRequest`，调用 `CouponClient.use`。Feign 与 `InternalCouponController.use` 均映射到 `POST /api/v1/internal/coupons/use`，两端请求体字段均为 `Long userCouponId` 和 `String orderNo`。
- `CouponUseProviderTest` 用 MockMvc 显式指定 JSON，验证共享样本中的字符串 ID 能绑定为 Long，并核对普通服务调用和携带 generation 的受保护分支。它无法验证消费端发出的媒体类型。
- `CouponUseConsumerTest` 已检查单次 POST、完整 URL 和样本 JSON 树，但直接用 mapper 写请求体，绕过 Spring 转换器。即使缺少 Content-Type，现有断言也能通过。

## 实施边界

沿用 `PointsReserveConsumerTest` 的 SpringEncoder 和 FeignHttpMessageConverters，优先注册使用项目 JsonMapper 的 Jackson 转换器，保留 `JacksonConfig` 的 Long 字符串序列化。继续按 `coupon-use-v1.json` 比对字符串 `"9007199254740993"` 和订单号 `ORD-42`，保留次数、方法和 URL 断言。

从模拟 Client 捕获的最终请求中忽略头名大小写汇总 Content-Type，要求恰好一个值，不去重。解析后严格匹配 application/json 的类型和子类型，允许参数，避免通配符误通过。禁止手设请求头掩盖回归。保留响应桩和原样本。手工组装的转换器顺序可能与运行环境不同，结论仅覆盖请求编码，不涵盖线上装配、响应解码或真实用券写入。
