# 退款事实分页 HTTP 设计审查

**无阻塞。** 基于 `7fec00df` 静态审查，可按计划 B 使用独立 MockMvc 和模拟账本补测，无需修改运行时代码。

`RefundLedgerMySqlTest.accessAndBounds` 直接调用控制器，手填默认值，仅配置会员令牌。它覆盖缺失和重复令牌、会员成功及上限超界，但无法发现路由、MVC 默认绑定或 JSON 序列化回归。

- `CheckoutRefundController.refunds` 映射 `GET /internal/checkout/v2/refunds`。省略参数时应核对 `ledger.page(null, 0L, 100)`，边界请求应精确传入 32 字符订单号、`Long.MAX_VALUE` 和 500。成功响应核对 `code=200`、`data.items` 和字符串型 `data.nextCursor`。
- 按 `CheckoutV2.authorized` 使用两个不同的模拟令牌，各为 32–256 个不含逗号的可见 ASCII 字符。仅接受一个匹配订单或会员配置的 `X-Checkout-Token`。缺失、错误或重复均应返回 403，即使查询参数非法。
- 认证通过后，空白或超长订单号、非数字或溢出游标、分页大小 0 或 501 应返回 400。用 19 位的 `9223372036854775808` 覆盖解析溢出，20 位输入会提前被格式检查拒绝。所有拒绝场景均应验证账本零交互。
