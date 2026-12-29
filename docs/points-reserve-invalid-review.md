# 普通下单积分预占异常响应审查

静态核查 e53f99a。全仓测试中未发现通过普通下单 `OrderCheckoutImpl.place` 验证空响应或异常成功响应的用例。`OrderCheckoutPointsReservationTest` 覆盖跳过预占、成功及失败码，但失败桩 `Result.fail` 同时缺少 data，无法单独验证非 200 判断。`OrderCheckoutBehaviorTest`、`OrderCheckoutTransactionTest` 和两组 MySQL 基线覆盖正常返回、后续失败补偿或超时。会员端测试与预占契约测试覆盖服务端行为、请求和成功解码，均不能证明下单侧拒绝异常值。

## 可行用例

复用 `OrderCheckoutBehaviorTest.shouldAllowPointsExactlyCoveringAfterCouponAmount` 的带券场景，验券通过，券后 10 元抵扣 1000 分。正常对照用 `Result.ok(dto)` 返回 1000、PR1、RESERVED，验证绑定 PR1 后用券。异常组每次只改一项。

- 整体返回带类型的 null，或用 `Result.<MemberPointsReserveResponse>ok()` 返回 200 空 data。
- 保留 PR1，令 Integer 字段 `reservedPoints` 为 null 或 999。
- 保留 1000 分，令 `reservationNo` 为 null、空串或纯空白（如空格加制表符）。
- 可另对完整成功对象调用 `setCode(500)`，单独检验失败码。

每例断言抛出 `BusinessException`，核对预占恰好一次且订单号与插入订单一致、积分为 1000。用可匹配 null 的 `any()` 验证从未调用 `setPointsReservation`、`couponClient.use` 和 `memberClient.releasePoints`，避免遗漏空参数调用。

## 限制

预占发生在订单、明细和库存事件写入后。Mockito 只能核对调用，不能证明事务回滚或远程补偿。`remoteBusinessException` 会沿用非空响应的码和消息，异常成功响应可抛出携带 200 和 success 的异常，不宜统一断言 ORDER_FORBIDDEN。当前守卫未检查 status。
