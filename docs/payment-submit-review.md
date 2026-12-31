# 支付提交 HTTP 边界审查

本地开发起点 `7fec00d` 落后 `origin/master`（`5c26801`）119 个提交。两版的支付模块主代码、`PaymentControllerTest`、公共 `GlobalExceptionHandler` 和 `Result` 均一致。远端已有内部退款分页和商家退款 HTTP 测试，但两版的 `PaymentControllerTest` 都只有 5 个 GET 用例，未覆盖 `POST /api/v1/payment/pay`。

## 静态核对与回归预期

`PaymentController.pay` 将必填的 `X-User-Id`（Long）和经 `@Valid` 校验的 `PayRequest` 传给 `PaymentService.pay`，再用 `Result.ok` 包装返回的 `PaymentVO`。建议沿用 standalone MockMvc、真实异常处理器和模拟服务。

| 请求条件 | HTTP / 响应体 code | 服务调用与断言 |
| --- | --- | --- |
| 用户头和完整请求体 | 200 / 200 | 调用一次，核对用户 ID、orderNo、orderId、非整数 BigDecimal 金额和自定义 payMethod。检查 data 中的 paymentNo、orderNo、userId、amount、payMethod、status |
| 金额为 0，省略 orderId 和 payMethod | 200 / 200 | 调用一次，核对 orderId 为 null、payMethod 为 wx_jsapi 和金额为 0 |
| 缺少用户头，其余有效 | 400 / 400 | 缺头异常由通用处理器按 Spring ErrorResponse 状态返回，服务无交互 |
| 分别传空白 orderNo、遗漏 amount 或传负金额 | 400 / 400 | 分别触发 @NotBlank、@NotNull、@PositiveOrZero，由 handleValidation 处理，服务无交互 |

## 风险与范围

只检查模拟响应会漏掉用户、金额或渠道绑定错误，应直接核对服务入参。默认渠道来自 DTO 字段初值，显式传 null 可能覆盖初值，不能替代省略字段的用例。零金额通过 MVC 校验不代表真实支付成功。以上为源码审查预期，未验证网关身份可信性、订单归属、实际扣款或数据库行为。
