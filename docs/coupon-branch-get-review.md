# 券分支 GET 审查

离线对比 `7fec00df` 与 `d9094941`，券 checkout 实现、`CheckoutV2` 和 `CouponCheckoutMySqlTest` 相同。两版均缺少券服务端分支 GET 的无库 HTTP 回归。

- MySqlTest 直接调用 `branches.get` 检查 HELD、SPENT。鉴权用例直接调用 prepare/abort 鉴权，`realHttpAndFeignUseDedicatedTokens` 走报价、预占和旧用券 POST，HELD 来自预占响应。
- 后一版新增 `BranchControllerTest`（prepare、abort、outcome）、`CouponLegacySealHttpTest` 和 `CouponQuoteHttpTest`。把 get 令牌用于其他路由的拒绝用例，仍无法验证查询权限。

## 建议回归

用 standalone MockMvc 装配真实 `BranchController` 和 `CheckoutAuth`，模拟三个业务依赖。固定 `GET /internal/checkout/v2/branches/{key}` 和 `X-Checkout-Token`，为 `checkout.v2.tokens.order-coupon-<操作>` 分别配置不同的 32 位字母串。

- get 令牌通过时，仅调用一次 `branches.get(key)`，核对原始路径键。200 的 `data.identity` 核对 protocol、branchKey、intentId、orderNo、userId、asset（COUPON）、resourceId、payloadHash。核对 `data` 下的 state（HELD）、code（OK）、receiptNo、templateId、discount（BigDecimal）、usedAt（Instant）和 decisionVersion（初次预占为空）。
- 合法令牌查未知键时，让同一次精确查询按 `CouponBranches.get` 的缺行行为抛出 `ResponseStatusException(HttpStatus.NOT_FOUND)`，由 MVC 映射 404。此用例只验证 HTTP 映射。
- quote、prepare、abort、outcome、seal、legacy 令牌，以及缺失、空白、重复同值和逗号合并的请求头均应返回 403。断言 branches、ledger、legacy 零交互，确保鉴权先于查询，避免泄露键是否存在。
