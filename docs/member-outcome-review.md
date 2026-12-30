# 会员 outcome HTTP 回归独立审查

**结论：设计可行，建议按 B、C 补齐控制器回归。** 本次仅静态核对，未运行 Maven、未合并远端、未操作生产。

## 基线与缺口

审查前 HEAD 与本地 master 均为 `7fec00df16f062d561748505f2eccf89cd4b8b4e`，本地跟踪引用 origin/master 为 `927c8a2f0b73a866a60984e84af52fdf31d7c275`。`git rev-list --left-right --count HEAD...origin/master` 返回 0、273。两树的会员 checkout 主代码、CheckoutOrders、CheckoutPayments 与公共 CheckoutV2 相同。会员 checkout 测试目录仅远端新增 CheckoutDriverAuthTest，覆盖 prepare、abort、get。MemberLedgerTest 中的 orders.outcome 是回查桩，无法验证入站 HTTP 鉴权。建议独立新增 MemberOutcomeHttpTest，避免依赖本地缺少的远端测试类。

## 请求与停止位置

用真实 CheckoutDriver 和 standalone MockMvc，固定 `POST /internal/checkout/v2/outcomes/{orderNo}`、`X-Checkout-Token`。沿用远端测试的请求代理，从 RequestContextHolder 读取当次 servlet 请求，保留重复头。用 tools.jackson 的 ObjectMapper 序列化合法 Outcome 并指定 application/json，避免 MVC 先因绑定失败返回 400。

MockEnvironment 中各键统一加 `checkout.v2.tokens.` 前缀，分别配置不同的 32 位可见 ASCII 字母串。CheckoutV2.authorized 要求配置值长 32–256、可见 ASCII 且不含逗号。入站只接受单值 order-member-outcome。

| 场景 | HTTP | 允许的业务调用 |
| --- | --- | --- |
| 缺头、单个错误值、已配置的 order-member-prepare 值、两个相同的正确值，逐例验证 | 403 | 无 |
| 正确头，路径订单号与正文不同 | 409 | 无，路径判断短路 |
| 正确头，同单正文 revision 1，latest 仅 revision 改为 2 | 409 | 仅 orders.outcome 一次 |
| 正确头，latest 与正文完整相等，源匹配，退款页为空 | 200 | 下列四步各一次 |

Denied 和 MemberLedger.Conflict 由控制器分别映射为 403 和 409。latest 比较整个 record，仅改变 revision 可隔离失败原因。错误分支应验证所有业务依赖无额外交互，避免下游桩缺失触发相同的 409 而误判通过。

## 成功夹具与断言

以下构造符合 CheckoutV2 的约束。id 由真实积分参数生成，Source 使用合法摘要。决策版本与通知修订号分别取值。

```java
var id = identify("intent1", "order1", 42L, new Points("ORDER_DEDUCTION", 100), null);
var t = new Outcome("order1", "intent1", 42L, 2L, Target.PAID,
    true, false, false, null, 100, new BigDecimal("10.00"), null,
    new BigDecimal("0.00"), false, Set.of());
var s = new Source("order1", 42L, Origin.V2, Phase.ACCEPTED, null,
    "intent1", Decision.COMMIT, 1L, Map.of(Asset.POINTS, id.payloadHash()), null, 100);
var ack = new Ack("order1", "intent1", 42L, Asset.POINTS, 2L, "receipt1");
```

按顺序核验，以下反引号中的令牌名代表各自配置值。

1. orders.outcome("order1", `member-order-outcome`) 返回 Result.ok(t)。
2. orders.source("order1", `member-order-source`) 返回 Result.ok(s)。订单、意图、用户、积分、券均一致，决策为 COMMIT。
3. payments.refunds("order1", null, 100, `member-payment-refund`) 返回 Result.ok(new RefundPage(List.of(), null))。即使无退款也会查第一页，null 游标结束循环。
4. ledger.apply(t, List.of()) 仅一次，直接返回 ack。断言响应 code 为 200，data 的 orderNo、intentId、userId、asset、revision、receiptNo 与 ack 全部一致。

对全部 mock 业务依赖收尾执行 verifyNoMoreInteractions，含旧订单客户端、权益、补偿和 JDBC。该测试只能证明单次请求的调用边界。真实账本幂等、非空退款证据、分页与服务启用条件仍需各自验证。结合 remaining-options.md 和 checkout-03/implementation-final.md 的验收范围，本项不支持放量结论。
