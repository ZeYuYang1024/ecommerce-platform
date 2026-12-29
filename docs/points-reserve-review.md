# 积分预占成功响应 v1 独立审查

POST `/api/v1/internal/member/points/reservations` 的两端 DTO 一致。会员 `MemberInternalController.reserve` 用 `Result.ok` 包装 `PointsReserveResponse`，订单 `MemberClient.reservePoints` 声明返回 `Result<MemberPointsReserveResponse>`。会员服务新建预占写入 `RESERVED`，幂等重放也要求该状态且未过期。

**下单风险**　`OrderCheckoutImpl.reservePointsIfNeeded` 要求响应及 data 非空、业务码 200、预占积分等于实际抵扣积分、预占号非空白。它未检查 status，因此其余条件满足时，错误状态也能通过。契约测试可发现状态漂移，运行时校验仍需单独评估。

**覆盖缺口**　`MemberInternalControllerTest.shouldReservePoints` 校验 HTTP 200、预占号和积分，未断言业务码和状态。`OrderCheckoutPointsReservationTest` 直接模拟客户端返回 Java 对象，无法发现 JSON 字段类型变化。

**建议**　两端共用会员测试资源中的一份成功 JSON。会员用真实控制器和服务桩比对序列化结果，订单按客户端方法的实际返回泛型反序列化并核对字段。两端独立检查原始 JSON 中 code 为整数 200、data.reservationNo 为非空白字符串、data.reservedPoints 为与抵扣量一致的整数、data.status 为字符串 `RESERVED`。将积分改成等值字符串时，两端都应失败，避免 Jackson 自动转换掩盖问题。
