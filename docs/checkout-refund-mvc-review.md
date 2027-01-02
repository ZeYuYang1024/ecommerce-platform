# 退款分页 MVC 授权矩阵复核

对照 `origin/master` 的 `331aa39c`，保留远端两类测试全文。本轮只需补充有效令牌与错误令牌同时出现的回归用例。现有生产代码已拒绝这类请求，无需修改。

## 远端已有覆盖

GET `/internal/checkout/v2/refunds` 由 `CheckoutRefundController.refunds` 处理。控制器读取全部 `X-Checkout-Token` 头值，数量不为 1 或唯一值未通过订单、会员任一授权时立即返回 403。随后才校验订单号和分页参数，校验通过后才调用 `RefundLedger.page`。

- `CheckoutRefundControllerTest` 已覆盖两方单令牌成功、默认分页、边界、响应游标及非法参数。拒绝场景包括缺头、单个错误值、重复订单令牌、订单与会员两个有效值，以及单头逗号拼接。缺头或单个错误值叠加非法参数时仍返回 403。
- `rejectsRepeatedPaginationParameterAfterAuthorization` 已覆盖重复的同值和异值参数。缺头返回 403，单个有效会员令牌返回 400。
- `CheckoutRefundTokenConfigurationTest` 已验证最大长度令牌可用，以及配置无效时拒绝该值且另一方仍可访问。每次请求只发送一个令牌。

## 增量缺口

已有双值用例中的两个值均有效，无法发现先过滤错误值再检查数量的回归。用两个独立头值分别验证以下顺序，防止实现只取首值或末值。

| 调用方 | 有效值在前 | 错误值在前 |
| --- | --- | --- |
| 订单 | `ORDER, WRONG` | `WRONG, ORDER` |
| 会员 | `MEMBER, WRONG` | `WRONG, MEMBER` |

1. **B** 对四种排列分别省略分页参数，验证头值顺序不影响拒绝结果。
2. **C** 对每种排列分别重复 `cursor`（17/17、17/23）或 `limit`（1/1、1/2），每次只重复一个参数。鉴权失败仍应返回 403，不能先返回分页错误 400。

所有新增请求均可复用 `assertForbidden`，断言 HTTP 403、空响应体和 `verifyNoInteractions(ledger)`。补齐后复测上述两个测试类。
