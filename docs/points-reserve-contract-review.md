# 积分预占契约审查（457e216）

**建议通过计划 A，继续 B、C。** 两端路由与 DTO 一致。OrderCheckoutImpl 仅在启用积分且实际抵扣积分为正时预占，要求业务码 200、data 存在、reservedPoints 等于实际抵扣积分且 reservationNo 非空白。status 属于响应契约，当前不参与金额判断。

订单侧 OrderCheckoutPointsReservationTest 和 OrderCheckoutTransactionTest 模拟 MemberClient，无法发现线上 JSON 字段漂移。MemberInternalControllerTest 使用小数字 ID 和任意参数匹配，仅检查 HTTP 状态与两个响应字段，未验证服务收到的完整请求。

## 测试约束与建议

- 会员测试资源唯一维护 v1 请求和成功响应。两端使用 JacksonConfig 的 Jackson 3 JsonMapper。userId 选超过 2^53 的 Long，JSON 中为十进制字符串，points 和 reservedPoints 为整数。固定 orderNo、sceneType 为 ORDER_DEDUCTION、idempotencyKey 为 `reserve:订单号`。
- 参考 CheckoutCartConsumerTest，用 SpringMvcContract 和真实 MemberClient 接口在本地截获 `POST /api/v1/internal/member/points/reservations`，比较完整请求树。按方法实际返回泛型解码响应，独立断言 code、message、reservationNo、reservedPoints、status，避免从样例反推期望值。
- MockMvc 显式使用平台映射器，原文提交样例，保持 CheckoutDriver 未注入。捕获并核对普通服务唯一一次调用的五个参数及 Long 精度。验证 HTTP 200 和响应稳定字段，忽略动态元数据。
- 离线 Maven 跑双端定向测试和既有控制器回归。分别改名 idempotencyKey、reservedPoints，每次确认两端因契约断言失败，恢复后核对哈希并复测。仅涉及测试与文档，禁止生产操作、网络服务和数据库。覆盖范围不含真实联调、CheckoutDriver 分支或持久化幂等性。
