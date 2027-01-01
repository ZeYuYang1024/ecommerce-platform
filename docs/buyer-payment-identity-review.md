# 买家支付身份来源审查

**建议新增独立的 PaymentIdentityHttpTest。** 两个基线的 PaymentController 和 GlobalExceptionHandler 相同，均缺少买家身份头与查询参数冲突时的 HTTP 回归。

- 本地 7fec00d 的 PaymentControllerTest 已覆盖新旧 GET 按用户查询、缺头和跨用户查无订单。
- 后续基线 1154456 还覆盖 POST 支付成功、默认值、缺头及请求体验证。PaymentUserQueryTest 检查服务层订单归属；MerchantReconciliationControllerTest 的冲突用例针对商家对账。两者都无法验证买家路由如何绑定 userId。

在 `/api/v1/payment` 下，对 `POST /pay`（合法请求体）、`GET /{orderNo}` 和 `GET /orders/{orderNo}` 各执行以下三种请求，均携带有效的查询参数 `userId`。

| X-User-Id | 预期 HTTP / 业务码 | 服务断言 |
| --- | --- | --- |
| 与查询值不同且超过 Integer.MAX_VALUE 的 Long | 200 / 200，核对响应身份和订单号 | 仅调用一次 pay 或 queryByOrderNoForUser，核对头部身份与订单号 |
| 缺失 | 400 / 400 | 无交互 |
| 非数字 | 500 / 500 | 无交互 |

沿用 standalone MockMvc、真实 GlobalExceptionHandler 和模拟 PaymentService 即可离线验证。非数字头按现有异常兜底推断为 500，待定向测试实测。仅刻画当前行为，不改生产代码，不连接数据库或外部服务。
