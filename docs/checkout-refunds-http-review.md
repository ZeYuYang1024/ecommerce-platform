# 退款证据分页 HTTP 复核

初审基线为 `7fec00d`。本次合并以 `origin/master` 的 `72f3854` 为准，完整保留其 20 个用例。双配置下的订单和会员默认分页、边界参数、退款证据和续页游标、鉴权优先级及非法参数均沿用远端测试。远端另有双空配置拒绝非空订单令牌的用例。

订单侧 `RefundRecovery` 和会员侧 `CheckoutDriver` 都按全量或指定订单读取，每页请求 100 条，依赖 `nextCursor` 续读。两个令牌的配置默认值均为空字符串，因此需要分别验证只配置一方时的访问行为。

## 本次新增 8 个用例

通过 standalone MockMvc 请求 `GET /internal/checkout/v2/refunds`，使用合成令牌。空头值表示显式传入空字符串，与远端已有的缺头用例分开验证。

| 已配置令牌 | 返回 200 的 X-Checkout-Token | 返回 403 的 X-Checkout-Token |
| --- | --- | --- |
| 仅订单 | 订单令牌 | 会员令牌、空字符串 |
| 仅会员 | 会员令牌 | 订单令牌、空字符串 |
| 均未配置 | 无 | 空字符串 |

两个成功用例均验证仅调用一次 `RefundLedger.page(null, 0L, 100)`，检查成功响应包装、空列表和字符串游标。五个拒绝用例均验证账本零交互。
双配置下，使用有效会员令牌传入 `limit=abc`，验证返回 HTTP 400 且账本零交互。

## 离线验证

```sh
mvn -o -pl ecommerce-payment -am -Dtest=CheckoutRefundControllerTest -Dsurefire.failIfNoSpecifiedTests=false test
```

28 个用例全部通过，失败、错误、跳过均为 0。验证范围限于控制器 HTTP 契约，未连接数据库或外部服务。

## bf11abd4 鉴权优先级复核

控制器先鉴权再校验参数。错误令牌搭配非法参数的测试仅覆盖 `cursor=invalid`，无法发现单独提前校验 `limit` 或 `orderNo` 的回归。建议分别用错误令牌搭配 `limit=abc` 和 33 位订单号，断言返回 403 且账本零交互。现有有效会员令牌用例已对这三组相同输入断言返回 400 且账本零交互。
