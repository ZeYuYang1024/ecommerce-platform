# 积分预占请求静态审查

**结论：可实施。** 基线 `457e216`。可沿用 `CheckoutCartConsumerTest` 的跨模块样例读取、平台 Jackson 和本地 Feign 捕获方式，无需改生产代码或依赖。

## 调用与缺口

- 订单侧 `OrderCheckoutImpl.reservePointsIfNeeded` 仅在启用抵扣且使用积分为正时调用 `MemberClient.reservePoints`，发送 `POST /api/v1/internal/member/points/reservations`。两端 DTO 均含 `userId`、`orderNo`、`sceneType`（`ORDER_DEDUCTION`）、`points`、`idempotencyKey`（`reserve:` 拼接订单号）。`OrderCheckoutPointsReservationTest` 在 mock 客户端处检查用户、场景和积分，未验证实际报文。
- 会员侧 `MemberInternalController.reserve` 未注入驱动时直调 `PointsReservationService.reserve`。实现按幂等键查记录，重放时核对用户、订单及积分等条件。现有 `MemberInternalControllerTest.shouldReservePoints` 用小数字用户 ID 和 `any()` 桩检查响应，字段漏绑仍可能通过。
- 注入 `CheckoutDriver` 时走另一分支，校验 legacy 鉴权、唯一的 `X-Checkout-Generation`、场景、幂等键及来源状态后调用 `ledger.legacy`。默认分支测试不覆盖这些条件。

## 建议验收

1. 在会员测试资源中只保留一份 v1 契约样例。公共 `JacksonConfig` 将 Long/long 写为字符串，Integer 保持数字。选用 `"9007199254740993"` 验证超过 2^53 的奇数用户 ID，`points` 用整数。
2. 订单端以独立常量构造请求，用真实接口、`SpringMvcContract` 和平台映射器捕获方法、路径及完整 JSON 树，与样例严格比较。直接构造 DTO 无法发现结算组装逻辑回归。
3. 会员端 MockMvc 将样例原文交给真实控制器，断言 HTTP 和业务成功，捕获唯一一次服务调用并按独立常量逐项核对五字段。绑定可能发生类型转换，线上报文类型由订单端树比较约束。
4. 双端离线测试通过后，仅临时改名样例中的 `idempotencyKey`，确认两端各自失败，恢复后复测并留存日志。该验证仅覆盖本地请求映射，部署、积分落库及事务补偿均在范围外。
