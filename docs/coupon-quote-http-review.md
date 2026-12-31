# 券报价 HTTP 回归独立审查

HEAD `7fec00df` 是 `origin/master` `f4094b7d` 的祖先。两版 CheckoutV2 和券服务生产代码一致。CouponCheckoutMySqlTest 直调账本，网关测试只覆盖路径。origin/master 新增的 BranchControllerTest 和 CouponLegacySealHttpTest 覆盖分支写入与封存，两版均缺报价 HTTP 回归。CouponLedger.price 对商家券按商家 ID 取小计，需防止金额错绑。

## 建议夹具与断言

用 standalone MockMvc 装配真实 BranchController、CheckoutAuth 和 MockEnvironment，模拟 CouponLedger、CouponBranches、LegacyCoupons。为 `checkout.v2.tokens.order-coupon-quote` 和其他操作分别配置互异的 32 位字母串。固定 `POST /internal/checkout/v2/coupons/quote`、`X-Checkout-Token` 和 application/json，直接写请求，避免与生产常量或序列化同步漂移。

```json
{"userId":7,"userCouponId":81,"originalTotal":40.35,"merchantSubtotals":{"23":28.01,"11":12.34}}
```

- 正确令牌应返回 HTTP 200、code 200、message success。独立构造期望 QuoteRequest，用 Long 键和 BigDecimal 精确核对全部字段。仅调用一次 ledger.quote，无其他业务交互。逐项核对 data.request 全部字段及 data.templateId、ruleHash、discount、validUntil，使用固定时间并按时间值比较。
- 保持合法请求体，分别传其他操作令牌、缺头、纯空白、两个相同有效头、单头逗号拼接，均应返回 403。
- 使用正确令牌，仅将 originalTotal 改为 40.34，触发 QuoteRequest 小计之和超限，预期绑定阶段返回 400。两类失败均验证三个业务模拟对象零交互。

以上为静态审查，未执行 HTTP 回归。独立装配不验证条件注册或实际计价。
