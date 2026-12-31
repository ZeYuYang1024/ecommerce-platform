# 券分支写操作 HTTP 契约审查

**结论：设计可行，建议补测。** 基线 `7fec00df` 的 `CouponCheckoutMySqlTest` 已通过 HTTP 调用 prepare，也直接调用 `CouponBranches` 验证 prepare、abort 和 apply 的业务行为。券模块未见三条写路由完整验证凭据隔离、路径冲突和拒绝后零调用。直接调用业务层会绕过控制器的跨订单误写防护。

`BranchController` 先调用 `CheckoutAuth.require`，再用 `CouponLedger.check` 比对路径与请求体。以 `/internal/checkout/v2` 为前缀固定以下 POST 路径。

| 路径 | 凭据后缀 | 请求体比对值 | 转发方法 |
| --- | --- | --- | --- |
| `/branches/{key}/prepare` | prepare | `identity.branchKey()` | prepare |
| `/branches/{key}/abort` | abort | `identity.branchKey()` | abort |
| `/outcomes/{orderNo}` | outcome | `orderNo` | apply |

建议用 standalone MockMvc 加载真实控制器和鉴权，在 MockEnvironment 为 `checkout.v2.tokens.order-coupon-*` 配置三个不同的 32–256 位可见 ASCII 合成值，排除逗号。每条路由均验证以下行为。

- 凭据与路径匹配返回 200，按完整入参验证对应方法仅调用一次，排除额外调用。
- 凭据正确但路径变量与正文不符返回 409。保持路由模板和正文有效，避免 404 或反序列化失败掩盖校验。
- 分别使用另两种凭据、缺失、空白、重复同值或逗号合并的 `X-Checkout-Token` 均返回 403。错误凭据叠加路径变量不符仍须返回 403，以检出鉴权顺序颠倒。
- 所有拒绝场景均验证 CouponBranches、CouponLedger 和 LegacyCoupons 三个 mock 零交互。

该方案可离线验证控制器契约，无法覆盖开关装配、代理对重复头的处理或数据库一致性。建议在隔离副本移除路径校验、互换凭据后缀，分别确认用例失败，恢复后复测。
