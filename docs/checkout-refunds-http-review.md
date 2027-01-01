# 支付退款证据查询 HTTP 静态复核

工作分支与本地 master 基线均为 `7fec00df`。订单和会员客户端都调用 `GET /internal/checkout/v2/refunds`。计划与 `CheckoutRefundController` 的行为一致，未发现阻塞项。

## 既有覆盖

`RefundLedgerMySqlTest.accessAndBounds` 直接调用控制器，断言缺头、会员令牌成功、limit 为 501、重复有效头四种状态。参数由测试手填，无法发现 MVC 默认值、路由或 JSON 变化。`GatewayRouteConfigTest` 检查网关路径，也未验证支付端绑定和账本调用。

## 回归建议

- 用 standalone MockMvc 挂载真实控制器，模拟 `RefundLedger`。固定路径和头名 `X-Checkout-Token`，用两个不同的有效令牌分别验证订单、会员调用。核对 `page(null, 0, 100)` 和 32 字符订单号、`Long.MAX_VALUE`、500 的实参。用默认游标返回非空页，断言 HTTP 200、`code=200`、`data.items[0].refundNo` 和字符串型 `data.nextCursor`。
- 缺头、错值、重复有效头均应返回 403。无效配置可让请求头与 31 字符配置完全相同，另一路令牌保持不同，验证 `CheckoutV2.authorized` 的长度限制。无权且参数非法仍应返回 403。
- 授权后分别验证空白或 33 字符订单号、负游标、游标 `9223372036854775808`、limit 为 0 或 501 均返回 400。该溢出值能通过 19 位格式检查，覆盖解析异常分支。所有拒绝用例均断言账本零交互。

本次仅静态审查。MockMvc 方案不验证部署配置、完整过滤器链或实际 SQL 分页。
