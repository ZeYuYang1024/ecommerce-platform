# 退款证据分页 HTTP 测试设计审查

**结论：通过（基线 `7fec00d`）。** 真实 `CheckoutRefundController` 配合独立 MockMvc 和模拟 `RefundLedger` 能补齐请求绑定、鉴权顺序与响应序列化的缺口。此结论仅针对设计。

## 依据

- `RefundLedgerMySqlTest.accessAndBounds` 直接调用控制器，只检查缺头、会员令牌成功、上限 501 和重复头的状态码。它显式传入分页值，无法发现路由、默认值或 JSON 变化。商家退款查询走另一接口。
- 订单端 `CheckoutPeers` / `RefundRecovery` 与会员端 `CheckoutPayments` / `CheckoutDriver` 均按 100 条全量扫描或按单查询，依赖 `items` 和字符串 `nextCursor` 续页。订单端还会拒绝不变的非空游标。

## 验收建议

1. 固定 `GET /internal/checkout/v2/refunds` 和 `X-Checkout-Token` 字面量。按 `CheckoutV2.authorized` 使用两个不同的 32 位合成字母数字令牌。两者均验证省略参数时仅调用一次 `page(null, 0L, 100)`，以及 32 字符单号、`Long.MAX_VALUE`、500 原样传递。
2. 用普通游标验证 HTTP 200、`code=200`、`data.items` 中的退款号、订单号及关联键，并断言 `data.nextCursor` 是前进的数字字符串。`RefundLedger.page` 只取关联 ID 大于游标的记录，建议最大游标用空末页，避免构造不可能的续页。
3. 缺头、错误、重复（含两个各自有效的值）、双令牌未配置均应返回 403。无权时叠加非法游标仍应为 403。有效令牌下，空白或 33 字符单号、负游标、19 位溢出值 `9223372036854775808`、限制 0 或 501 分别返回 400。建议再测 `limit=01`，锁定格式校验。每个拒绝用例均验证账本零交互。

本地静态审查未运行应用。模拟账本无法验证 SQL 分页、启动配置、网关隔离或跨服务恢复闭环。
