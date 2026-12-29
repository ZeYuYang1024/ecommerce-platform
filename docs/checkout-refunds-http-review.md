# 内部退款证据分页 HTTP 契约审查

基线 `7fec00d`。支付模块的 `RefundLedgerMySqlTest.accessAndBounds` 直接调用 `CheckoutRefundController.refunds`，手传分页值，只断言状态码。路由、请求头、参数默认值或响应字段变化，以及拒绝前误查账本，都可能漏检。商家退款接口测试不覆盖此入口。

建议用 standalone MockMvc 和模拟的 `RefundLedger`，在请求中写明 `GET /internal/checkout/v2/refunds` 和 `X-Checkout-Token`，避免与生产常量同步变化。

- 两个调用方配置不同的合法令牌。订单令牌省略参数，核对仅调用一次 `page(null, 0L, 100)`。会员令牌传 32 字符的 `orderNo`、非零 `cursor` 和 `limit=500`，核对三个实参。两例均检查 HTTP 200、`code=200`、`data.items[0].refundNo` 和字符串 `data.nextCursor` 的具体值。账本按最新关联 ID 翻页，返回游标可与入参不同，末页为 null。
- 缺失、错误、重复同值请求头或两令牌均未配置时应返回 403。用错误令牌搭配非法游标验证鉴权优先，否则参数校验提前也可能通过单项测试。
- 合法令牌下，分别传空白或 33 字符订单号、负游标或 `9223372036854775808`、上限 0 或 501，应返回 400。该溢出值符合 19 位格式，可触发 long 解析失败。每个 403 和 400 用例均用 `verifyNoInteractions(ledger)` 排除查询。

以上方案覆盖 MVC 绑定和响应序列化，无法验证部署时的令牌注入或数据库分页正确性。保留原账本测试。
