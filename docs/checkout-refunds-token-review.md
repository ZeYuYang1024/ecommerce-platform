# 退款补查令牌审查

静态复核 `origin/master`（`0a31f3e4`）后，确认设计中的远端校正可行。保留既有用例和文档，只需补充控制器测试。

`CheckoutV2.authorized` 要求配置值为 32 至 256 个可见 ASCII 字符，且不能含逗号或空格。配置值不合规时，即使请求头与它完全相同也应拒绝。`CheckoutRefundController` 对订单和会员分别鉴权，任一侧有效即可读取。`CheckoutRefundControllerTest` 已覆盖空配置和错误请求头，尚缺非空非法配置与请求头同值的验证。

建议用 `@MethodSource` 将 31 字符、257 字符、合规长度内含逗号或空格这四类非法值分别放在订单侧和会员侧，共八组。逗号和空格放在字符串内部。每组用 `mvc(order, member)` 创建同一个测试实例，依次验证两次请求。

1. 只发送一个与非法配置同值的 `X-Checkout-Token`，断言 HTTP 403 和 `verifyNoInteractions(ledger)`。
2. 改用另一侧有效令牌，断言 HTTP 200、分页响应正确，且仅调用一次 `ledger.page(null, 0L, 100)`。

现有 `assertForbidden` 固定使用两侧合法配置，无法验证上述拒绝场景。
