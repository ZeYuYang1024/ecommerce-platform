# 退款查询 HTTP 测试审查

**结论：通过。** 基线 `7fec00df` 上，计划 B、C 可用 standalone MockMvc 和模拟的 `RefundLedger` 完成，无需修改资金逻辑或连接数据库。

## 已有覆盖与缺口

`ecommerce-payment` 的 `RefundLedgerMySqlTest.accessAndBounds` 受 `PAYMENT_TEST_PORT` 限制，直接调用控制器，仅断言缺头 403、会员令牌 200、limit=501 返回 400、重复头 403。调用方手填 0 和 100，绕过了 Spring 默认值绑定。未发现该入口的 MVC 测试，现有断言也无法发现订单令牌失效、错误访问账本或响应字段丢失。商家手工退款走另一入口。

## 建议验收用例

按 `CheckoutRefundController.refunds` 和公共模块 `CheckoutV2`，请求 `GET /internal/checkout/v2/refunds`。根 POM 已启用参数名保留，支付模块已有 standalone 测试先例。

- **200** 用两个不同的 32 位字母数字测试串分别配置订单和会员令牌。订单请求省略所有参数，会员请求传 32 字符订单号、9223372036854775807、500。分别核验仅调用一次 `page(null, 0L, 100)` 和 `page(orderNo, Long.MAX_VALUE, 500)`。按 `Result.ok` 核验 `$.code` 为 200、`$.data.items` 内容和 `$.data.nextCursor` 字符串值。至少一例返回非空明细和非空游标，避免空数组掩盖数据丢失。
- **403** 覆盖缺失、错误、同一合法值重复发送两次的 `X-Checkout-Token`，以及两项配置均为空时发送格式合法的令牌。另用错误令牌搭配非法 limit，锁定鉴权优先级。重复头要传两个值，逗号拼接只会测试单值不匹配。
- **400** 固定合法令牌，每次只改变一个参数。订单号用纯空格或 33 字符，cursor 用 -1 或 9223372036854775808，limit 用 0、501 或非数字。19 位溢出能进入 `Long.parseLong` 异常分支，20 位会被正则提前拒绝。空串可能触发 Spring 默认值，不宜替代非数字用例。

每个拒绝用例独立验证 `verifyNoInteractions(ledger)`。离线 Maven 定向执行时核对目标类执行数大于零、失败和错误及跳过均为零。该验证范围限于 MVC 路由、绑定、控制器和响应序列化，无法证明生产过滤链、配置注入或数据库分页正确。
