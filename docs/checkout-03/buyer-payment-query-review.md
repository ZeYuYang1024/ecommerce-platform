# 买家支付查询双入口审查

直接核对 `origin/master`（`a489a7d2`）。`PaymentController` 的旧入口 `GET /api/v1/payment/{orderNo}` 和新入口 `GET /api/v1/payment/orders/{orderNo}` 都将 `X-User-Id` 绑定为 Long，调用 `queryByOrderNoForUser(userId, orderNo)`，返回 `Result.ok(payment)`。

`PaymentControllerTest` 的成功用例在旧入口只查业务码和用户 ID，新入口还查消息、支付号和订单号。`PaymentIdentityHttpTest` 检查身份委托和部分响应字段。两者均未覆盖双入口五状态的完整 JSON 类型和值。

## 建议样本与验证边界

按 `PaymentServiceImpl.statusText` 取 0 待支付、1 已支付、2 退款中、3 已退款、4 已关闭。每个入口各跑五例。待支付和未付款关闭样本要求 `paidAt` 键存在且为 null，已支付和两种退款样本保留支付时间。

沿用 `AdminReconciliationControllerTest` 加载公共 `JacksonConfig` 的方式，用 standalone MockMvc 和模拟服务即可离线验证。逐例核对请求头与订单号仅委托一次、HTTP 200、业务码 200、消息 `success` 和以下十个 data 字段。

- `id`、`userId` 分别为字符串 `"9007199254740993"`、`"9007199254740995"`，请求头使用后者。
- `paymentNo`、`orderNo`、`payMethod` 分别用字符串 `PAY123`、`202605091200000001`、`alipay`。
- `amount` 为数值 19.87，`status` 为整数，`statusText` 为对应中文字符串。
- `createdAt` 用字符串 `2026-05-09 12:00:00`，非空 `paidAt` 用字符串 `2026-05-09 12:01:02`。

独立写定期望，避免用被测序列化器生成期望 JSON。模拟返回 PaymentVO 只验证控制器委托与响应序列化，服务映射和归属校验需由服务测试验证。
