# 支付单值参数校验审查

**可实施。** `CheckoutRefundController.isRepeated` 与 `AdminSettlementController.generate` 中两次 `valueCount` 求和的规则等价。可在 `com.ecommerce.payment.controller` 内抽取包私有、无状态的静态判断，只传基础名。分别读取 `getParameterValues(name)` 和 `getParameterValues(name + "[]")`，缺失计 0，长度之和大于 1 即拒绝。同值、空串逐项计数，单值中的逗号不拆分。Spring 绑定可能只取基础名，不能仅检查绑定结果。

## 行为边界与 MockMvc 证据

- 退款 GET 先验证唯一且有效的令牌，再逐项检查 `orderNo`、`cursor`、`limit`。保留原绑定、默认值和格式校验。`CheckoutRefundControllerTest` 的 `rejectsRepeatedQueryParameterAfterAuthorization` 和 `rejectsAmbiguousAliasesAfterAuthorization` 覆盖原名重复、别名重复及混用，断言缺令牌时 403、授权后 400 空响应，均不访问账本。`acceptsSingleAliases` 验证逗号订单号原样传递、空分页回落到 0/100 且只查询一次。
- 结算仅检查 POST 的 `date`，保留 `SETTLEMENT_DATE_INVALID` 异常映射。`AdminSettlementControllerTest.shouldRejectMultipleDates` 的 7 组输入覆盖两种同名重复及混用，包括混用同值和空串，断言 HTTP 200、业务码 50010008 且服务零调用。`assertGeneration` 核对缺省 null、单原名或单别名原值只传一次。`assertList` 核对 GET 默认及显式分页，GET 不接入新判断。

两套用例可用于等价重构回归。结算同名双空未单独枚举，按数组长度计数可推得应拒绝。

离线基线验证通过，退款 93 例、结算 17 例，合计 110 例，无失败、错误或跳过。抽取后需重跑同两套测试。
