# 普通下单积分预占成功响应审查

本次审查对照远端 `origin/master` 的提交 `a12bffa`，核查 `POST /api/v1/internal/member/points/reservations` 的成功响应。建议继续计划 B。[08 清单](remaining-options.md)的十一组契约中，积分预占和释放仅覆盖请求。会员的 `points-reserve-v1.json` 是请求体，订单的 `PointsReserveConsumerTest` 只比对出站请求。会员的 `MemberInternalControllerTest.shouldReservePoints` 已断言 HTTP 200、预占号和积分数，未断言业务码、状态。订单的 `OrderCheckoutPointsReservationTest` 模拟客户端返回 Java 对象。尚缺双端共享的成功响应 JSON 校验。

## 成功条件与风险

普通模式下，`MemberInternalController.reserve` 未注入 CheckoutDriver，使用 `Result.ok` 包装 `PointsReservationServiceImpl.reserve` 的结果。新建记录状态为 `RESERVED`，幂等重放也要求记录处于该状态且未过期。响应直接映射记录的 reservationNo、reservedPoints 和 status。

启用积分且抵扣积分为正时，`OrderCheckoutImpl.reservePointsIfNeeded` 通过 `MemberClient.reservePoints` 获取响应。响应和 data 必须存在，code 必须为 200，reservedPoints 必须等于本次抵扣积分，reservationNo 必须非空且非纯空白。订单保存预占号，未校验 status。若会员已预占，但字段错配导致订单在保存预占号前失败，失败补偿可能因缺少预占号而跳过释放。

## 建议验证

沿用验券响应模式，由会员独持一份 v1 成功样本。用真实控制器和模拟服务序列化，订单按 Feign 方法声明的 `Result<MemberPointsReserveResponse>` 泛型解码。两端独立断言业务码、固定非空预占号、与请求一致的积分数 350 和协议状态 `RESERVED`。另检查 JSON 中积分为整数，避免类型转换掩盖差异。将样本中的 reservedPoints 改名应使两端各自失败，还原后复测。范围限普通模式成功响应，无法据此证明实际扣减、补偿或跨服务联调成功。
