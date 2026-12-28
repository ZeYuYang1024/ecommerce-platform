# 会员积分预占成功响应审查（457e216）

双端定义当前一致，缺口是没有用同一份成功 JSON 验证两端。建议按计划 B 补测试，保留现有下单规则。

## 响应与下单条件

`MemberInternalController.reserve` 与 `MemberClient.reservePoints` 均映射到 `POST /api/v1/internal/member/points/reservations`。会员用 `Result.ok` 包装 `PointsReserveResponse`，订单声明返回 `Result<MemberPointsReserveResponse>`。两份 DTO 分别定义了字符串 `reservationNo`、整数 `reservedPoints` 和字符串 `status`。

`OrderCheckoutImpl.reservePointsIfNeeded`（488–518 行）仅在启用积分且实际抵扣积分为正时调用。响应和 data 必须非空，code 必须为 200，reservedPoints 必须等于实际抵扣积分，reservationNo 必须非空白。通过后返回预占号。status 只需在成功样本中校验，下单逻辑未读取它。

## 测试缺口与建议

- `MemberInternalControllerTest.shouldReservePoints` 断言 HTTP 200、预占号和积分数，未断言业务 code 和 status。订单侧 `OrderCheckoutPointsReservationTest`、`OrderCheckoutTransactionTest` 直接模拟客户端返回 Java 对象，无法发现订单 DTO 的 JSON 映射漂移。
- 在会员测试资源中保留唯一 v1 样本。会员端独立构造返回对象，比较 MVC 实际输出与样本。订单端按客户端方法的实际泛型读取同一文件并断言 DTO 值。
- 两端先检查 JSON 节点类型和值，避免反序列化把数字字符串转成整数而漏报。可沿用现有用例的整数 200、120 和字符串 `PR1`、`RESERVED`，允许额外字段及动态元数据。将样本的 reservedPoints 键改名时，两端都应断言失败。
