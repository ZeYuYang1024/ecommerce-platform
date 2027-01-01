# 商家支付列表 HTTP 身份审查

**可行。** 只读比对 7fec00df 与 origin/master（b9c34d9f），两版的 MerchantPaymentController 和公共 GlobalExceptionHandler 一致。GET `/api/v1/admin/merchant/payment` 从必填的 Long 型 `X-Merchant-Id` 取商家身份，未绑定查询参数 `merchantId`。两版的 `shouldListMerchantPayments` 只验证头值 2001 和默认参数 (null, 1, 10)。后者新增的退款缺头测试未覆盖列表。

建议沿用独立 MockMvc、真实 GlobalExceptionHandler 和模拟 PaymentService，新建 MerchantPaymentListHttpTest。以下错误映射为静态推断，需离线运行确认。

| 请求 | 建议断言 |
| --- | --- |
| 头为 2001，查询 merchantId=9002、status=2、page=3、size=17 | HTTP 200、`$.code` 为 200、`$.data.records[0].paymentNo` 与桩记录一致。用 `verify(paymentService, only()).listByMerchant(2001L, 2, 3, 17)` 排除额外调用。 |
| 缺头，仍传 merchantId=9002 | MissingRequestHeaderException 实现 ErrorResponse，预期 HTTP 400、业务码 400。 |
| 头为 abc | MethodArgumentTypeMismatchException 未实现 ErrorResponse，预计走通用 500/500。断言 HTTP 为 4xx 或 5xx、数字业务码存在且非 200，避免固化 500。 |

两种失败均用 `verifyNoInteractions(paymentService)`。范围限于 MVC 参数绑定与调用，未验证网关对身份头的信任或数据库隔离，未接触生产环境。

## 本轮离线实测结果

独立 MockMvc 实测确认，缺少 `X-Merchant-Id` 时，即使传入查询参数 `merchantId`，仍返回 HTTP 400、业务码 400。头值为 `abc` 时返回 HTTP 500、业务码 500。两种请求均未调用 `PaymentService`。非数字头用例只要求 HTTP 为 4xx 或 5xx，且数字业务码不为 200，以便后续调整异常映射。

离线 Maven 定向运行新旧商家支付控制器测试，6 例全部通过。临时变异商家身份来源后，6 例中有 4 例失败，包括本轮新增的全部 3 例。完整还原变异后复测，6 例全部通过。全程未访问生产环境。
