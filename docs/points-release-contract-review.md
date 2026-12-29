# 08 普通下单失败的积分释放请求审查

**路径可达，建议补双端 HTTP 测试。** 在 `LegacyScope.current() == null` 时，`OrderCheckoutImpl` 启用积分且抵扣点数为正，预占成功后先把非空预占号写入订单对象。此后若用券返回失败，方法体捕获 `RuntimeException`，调用 `releaseReservedPointsQuietly` 后重抛原异常。没有有效预占号时跳过释放。方法返回后的提交失败不经过该捕获块。

`MemberClient.releasePoints` 与 `MemberInternalController.release` 均映射到 `POST /api/v1/internal/member/points/reservations/{reservationNo}/release`。两端 DTO 的三个字段均为字符串。

| 字段 | 普通下单取值 |
| --- | --- |
| reservationNo | 与路径一致，会员生成的 `PR` 加雪花 ID |
| reason | `ORDER_CREATE_FAILED` |
| idempotencyKey | `release:<订单号>:ORDER_CREATE_FAILED`，无 requestId 时订单号可用 14 位时间加 6 位数字 |

会员普通模式以路径覆盖正文预占号后调用服务。注入 `CheckoutDriver` 时直接拒绝。`PointsReservationServiceImpl.release` 按预占号和状态处理，未读取原因或幂等键。订单忽略释放返回值，释放抛出异常时只记日志。

## 覆盖缺口与验证方案

`OrderCheckoutTransactionTest.bodyFailureReleasesPointsThenCommitsCouponCompensationOnSeparateConnection` 已验证用券失败时模拟客户端收到完整参数，释放异常不覆盖原错误。会员服务单测直接传 DTO。两者均未经过 HTTP 映射。

- 沿用预占测试结构，仅在会员 `src/test/resources/contracts/points-release-v1.json` 保存样本。订单用独立常量构造参数，经真实 MemberClient 接口、SpringMvcContract 和平台 Jackson 本地截获，断言一次 POST、完整路径及整棵 JSON 树。
- 会员用 standalone MockMvc 向未注入驱动的真实控制器提交样本原文，捕获一次服务调用，用独立常量核对三字段。另让正文与路径预占号冲突，验证路径优先。正文预占号是否发出由订单侧断言保障。
- 仅改样本 reason 值应使两端均失败，还原后复测。该方案只验证请求契约，不能证明实际释放成功或补偿可靠性。
