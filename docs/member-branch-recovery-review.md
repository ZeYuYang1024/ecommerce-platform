# 会员积分分支恢复查询审查

## 双基线结论

计划 B、C 可用独立的 standalone MockMvc 测试完成，无需修改运行时代码。7fec00df 与 ff4cbb7c 的会员 CheckoutDriver、MemberLedger、MemberLedgerTest 和公共 CheckoutV2 一致。两版的 MemberLedgerTest 在账本层覆盖中止，无法验证 HTTP 状态和响应体。7fec00df 尚无 CheckoutDriverAuthTest，ff4cbb7c 新增该测试，合法 GET 只读 HELD，非法令牌在业务调用前被拒绝。其 ABORTED 成功断言走 POST abort，两版均缺少合法 GET 对缺失和中止的区分。新测试应自建夹具，避免依赖后一版的测试类。

## 请求和断言

用真实 CheckoutDriver，将注入的 HttpServletRequest 代理到 RequestContextHolder 中的当前请求。通过 MockEnvironment 配置 checkout.v2.tokens.order-member-get，使用单个匹配的 X-Checkout-Token 请求固定路径 GET /internal/checkout/v2/branches/{key}，保留 auth("get") 校验。模拟账本和其余业务依赖。

| MemberLedger.get(key) 返回值 | 预期响应 |
| --- | --- |
| null | HTTP 404，响应体长度为零 |
| 已中止回执 | HTTP 200，外层 code 为 200，data.identity 的八个字段逐项匹配，data.state 为 ABORTED，data.code、data.receiptNo 与夹具相同，data.decisionVersion 为值相等的 JSON 整数 |

两例均验证 ledger.get(key) 恰好一次，账本无其他调用，订单、支付、旧接口、权益、补偿及 JDBC 均无交互。这也能排除路径未匹配导致的假阳性 404。

## 回执依据与风险

可用 CheckoutV2.identify("intent1", "order1", 42L, POINTS, null) 生成 id，以 id.branchKey() 请求。MemberLedger.prepare 在积分不足时写入 POINTS_INSUFFICIENT，abort 保留 reason，缺少回执号时生成 UUID。get 仅在 reason 为空值时返回 OK。因此可构造以下回执来检出控制器硬编码 OK 的错误。

```java
new Receipt(id, State.ABORTED, "POINTS_INSUFFICIENT",
    "b10972d9-2873-4d31-9c26-77ff8a20ed9f", null, null, null, 7L)
```

CheckoutV2.Receipt 要求中止回执号非空且决策版本为正。只反序列化为 Long 可能放过字符串版本，应先检查 JSON 节点类型。若将中止映射成 404，恢复方会丢失已中止的证据及其版本。上述测试仅验证控制器契约，不验证数据库写入、并发或跨服务恢复。
