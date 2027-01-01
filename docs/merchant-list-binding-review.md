# 08 商家支付列表参数绑定审查

基于 `d2b4900d` 静态审查，建议主审确认后仅补强 `MerchantPaymentListHttpTest`。无需修改生产代码。

## 覆盖缺口

- `MerchantPaymentController.listByMerchant` 从请求头读取 Long 商家 ID。可选的 Integer 参数 `status` 以及默认值为 1、10 的 int 参数 `page`、`size` 若在转换失败时被当成缺省值，可能放宽筛选或返回错误分页。
- 现有列表测试已覆盖成功绑定、商家头优先和缺头。非数字头用例允许 HTTP 500 和任意非 200 数字业务码。公共异常处理器单测和退款接口的严格断言均未验证列表查询参数的 MVC 绑定，未发现重复覆盖。

## 建议用例

沿用 standalone MockMvc 和公共 `GlobalExceptionHandler`。保留成功及缺头用例，收紧非法 `X-Merchant-Id` 携带冲突 `merchantId` 的用例。使用合法头分别传入非法 `status`、`page`、`size`，每次只破坏一个参数，包含整数溢出值 `2147483648`。避免用空串代替类型错误。

每个类型错误均核对 `MethodArgumentTypeMismatchException.getName()` 指向对应字段、HTTP 和业务码均为 400、`message` 为 `Invalid request parameter type`、响应体不含非法原值，并验证 `PaymentService` 零交互。
