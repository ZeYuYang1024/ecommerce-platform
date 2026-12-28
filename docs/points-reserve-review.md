# 积分预占成功响应 v1 独立审查

基线 `457e216`。计划 A 核查通过，B、C 可行。两端 DTO 独立定义，适合用一个成功样本防止字段漂移，无需改运行时代码、依赖或数据库。

## 调用与状态

- 订单 application.yml 默认开启积分抵扣，每元 100 分。`OrderCheckoutImpl` 在用户选择积分且抵扣分数为正时，经 `MemberClient.reservePoints` 调用 `POST /api/v1/internal/member/points/reservations`。订单要求响应及 data 非空、code 为 200、reservedPoints 等于抵扣分数、reservationNo 非空白。订单不校验 status。
- `MemberInternalController.reserve` 用 `Result.ok` 包装结果。未注入 CheckoutDriver 时直调预占服务。按 `CheckoutGuard.Serving`，开启 checkout.v2.enabled 或配置非空 checkout.v2.tokens.member-order-source 会启用驱动，经鉴权、代次及来源检查后由账本 legacy 方法调用同一服务。
- `PointsReservationServiceImpl` 新建记录为 RESERVED，幂等重放要求用户、订单、分数匹配，状态仍为 RESERVED 且未过期。两端数据字段均为 String reservationNo、Integer reservedPoints、String status。

## 缺口与验证建议

现有 `MemberInternalControllerTest` 检查 HTTP 200、预占号和分数，订单测试使用本地响应对象，缺少两端共用的 JSON 验证。建议会员测试资源只保存一份样本。

```json
{"code":200,"message":"success","data":{"reservationNo":"PR1","reservedPoints":120,"status":"RESERVED"}}
```

会员端模拟服务返回值，直接调用真实控制器，用公共 JacksonConfig 的 JsonMapper 比较完整 JSON 树。订单端沿用 TrackingConsumerTest 的相邻模块路径和反射方式，按 reservePoints 的泛型返回类型读取同一文件，逐项断言 code 和三个业务字段的具体值。

分别临时更改两端字段的 JSON 名称，确认对应测试因断言失败，恢复后复跑两端定向测试。此验证仅覆盖成功响应体，不证明 HTTP、鉴权或两条业务路径实际运行成功。
