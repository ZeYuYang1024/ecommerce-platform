# 08 普通收银台积分预占请求审查

**可实施。** 两端路径和 DTO 一致，可沿用[用券请求测试](remaining-options.md)的离线方式，无需改运行时代码。按 [03 设计](checkout-03/design.md)区分 legacy 与 v2，本次只审查普通下单的预占请求。

## 源码与风险

`OrderCheckoutImpl.reservePointsIfNeeded` 仅在启用积分且抵扣快照的 pointsUsed 为正时调用 `MemberClient.reservePoints`。其 POST 路径与 `MemberInternalController` 的类、方法映射拼接结果一致，为 `/api/v1/internal/member/points/reservations`。

| JSON 字段 | 订单构造值 | 会员 PointsReserveRequest |
| --- | --- | --- |
| userId | 用户 ID，平台 JacksonConfig 将 Long 写成字符串 | Long |
| orderNo | 本次生成的订单号 | String |
| sceneType | ORDER_DEDUCTION | String |
| points | 快照 pointsUsed，JSON 整数 | Integer |
| idempotencyKey | `reserve:` 拼接同一订单号 | String |

`PointsReservationServiceImpl.reserve` 按幂等键查重，复用时核对用户、订单和数量。键名漂移可能使查重失效，数量错传可能导致拒绝或错误预占。注入 CheckoutDriver 时控制器改走驱动，另校验授权、generation、场景、幂等键及来源。

## 测试缺口与建议

- `OrderCheckoutPointsReservationTest` 核对用户、场景和数量，`OrderCheckoutTransactionTest` 已核对五个 Java 值，但两者均模拟 MemberClient，无法发现 HTTP 映射或序列化变化。
- `MemberInternalControllerTest.shouldReservePoints` 内联数字 userId，以 `reserve(any())` 返回固定响应，只断言状态和响应字段。服务单测直接传 DTO，均未证明订单发出的五字段正确绑定。
- 会员测试资源维护唯一静态 v1 JSON。参照 `CouponUseConsumerTest`，用 SpringMvcContract、平台映射器和真实 MemberClient 接口，以独立常量构造请求，本地断言仅一次 POST、完整路径及整棵 JSON 树。会员 standalone MockMvc 提交同文件原文，不注入驱动，捕获唯一一次服务 reserve 入参，用独立常量逐字段核对。仅改样本 idempotencyKey 键名时两端均应失败。

该方案只验证请求，不执行下单构造、驱动鉴权或真实扣减，不验证响应、幂等行为或跨服务联调。
