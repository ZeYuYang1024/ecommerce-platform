# 支付退款分页 HTTP 复审

按设计最后修订，以 `origin/master` 的 `c13441d8` 为准。`CheckoutRefundControllerTest` 已用 standalone MockMvc 覆盖凭据、分页边界和响应契约。保留现有实现和测试，仅补充 `GET /internal/checkout/v2/refunds` 的混用参数用例。

## 实现与缺口

`SingleValueParameter.isRepeated` 将普通名和方括号别名的值数组长度相加，空字符串也计一次，总数大于 1 即拒绝。`CheckoutRefundController.refunds` 先鉴权，再检查重复，最后校验值并调用账本。当前实现已阻止混用。

`ambiguousAliases` 固定首值为 `"1"`，已覆盖普通名有效、别名为空。额外的 `@CsvSource` 只覆盖 cursor 和 limit 两名均空。同名重复的双空测试无法证明跨名称计数。

## 补测建议

复用 `rejectsAmbiguousAliasesAfterAuthorization`，对 orderNo、cursor、limit 分别按以下顺序传参，另补 `orderNo=&orderNo[]=`。

| 首个参数 | 第二个参数 |
| --- | --- |
| 普通名为空 | 方括号别名为 1 |
| 方括号别名为空 | 普通名为 1 |

每组先不带凭据断言 403，再带合法会员凭据断言 400。两次均检查空响应体及账本零交互。

Spring 优先绑定普通名。若漏计空普通名，cursor 和 limit 可能分别回落到 0 和 100，导致查询账本。建议隔离变异时重点核对这两例。空 orderNo 还有空白校验，单凭 400 无法证明重复检查生效。变异还原后离线运行完整测试类。
