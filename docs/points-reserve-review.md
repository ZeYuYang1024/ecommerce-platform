# 积分预留成功响应审查（457e216）

双端路由与字段当前一致，可仅用测试锁定 v1 成功响应。主要缺口是订单测试绕过了 JSON 解码，两个模块的 DTO 单独改名仍能编译。

## 调用路径与风险

- 会员端 `ecommerce-member` 的 `controller/internal/MemberInternalController.reserve` 接收 `POST /api/v1/internal/member/points/reservations`，通过可选的 CheckoutDriver 或直接调用预留服务，返回 `Result.ok(PointsReserveResponse)`。成功时业务码为 200，message 为 success。
- 订单端 `ecommerce-order` 的 `client/MemberClient.reservePoints` 声明返回 `Result<MemberPointsReserveResponse>`。两端分别定义字符串 reservationNo、整数 reservedPoints 和字符串 status。`checkout/OrderCheckoutImpl.reservePointsIfNeeded` 要求响应及 data 非空、业务码为 200、预留积分等于抵扣积分且预留号非空白。字段改名可能导致解码失败或收银台拒绝预留结果。status 当前不参与判断，丢失时收银台校验无法发现。

## 已有覆盖与建议

- 会员 `MemberInternalControllerTest` 已用 MockMvc 验证 HTTP 200、预留号和积分，未断言业务码、message 和 status。可沿用模拟服务，按会员测试资源中唯一的 v1 JSON 逐项核对稳定字段和值，忽略动态元数据。
- 订单 `OrderCheckoutPointsReservationTest` 和 `OrderCheckoutTransactionTest` 直接模拟客户端返回对象。可复用 `client/CheckoutCartConsumerTest` 的 SpringMvcContract 和内存传输，断言 POST 与完整路径，返回同一文件的字节。购物车示例的解码器固定返回成功，积分测试需用 Jackson 按 Feign 提供的泛型解码，并独立断言包括 status 在内的预期值。

仅将样本中的 reservedPoints 改名时，会员字段比较和订单积分断言均应失败。该方案无需生产改动或新增运行依赖，覆盖 HTTP 契约，不验证驱动分支及真实账本行为。
