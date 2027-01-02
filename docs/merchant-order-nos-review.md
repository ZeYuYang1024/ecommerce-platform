# 商家订单号查询契约静态审查

基线 `8cc1afa2`。订单端 `OrderInternalController.java:46` 与支付端 `OrderClient.java:23` 一致，均以 GET 访问 `/api/v1/internal/orders/merchant/order-nos`，参数为 Long 类型的 `merchantId`，返回 `Result<List<String>>`。未见本接口共享样本或真实 Feign 编解码测试。

## 已有覆盖与风险

- `OrderControllerTest.java:81` 验证商家 100、两个订单号及内部调用。`OrderBaselineMySqlTest.java:751` 检查整单归属结果首项，`OrderHttpBehaviorMySqlTest.java:305` 检查缺参返回 400。
- `MerchantOrderScopeTest.java:26` 模拟客户端。`MerchantOrderScope.java:12` 将异常、非成功码和缺失数据都转为空列表。解码失败会让支付、结算和对账查询看似无数据。商家 ID 精度丢失则可能查询其他商家的订单。
- `MerchantOwnershipProviderTest` 和 `MerchantOwnershipConsumerTest` 可作参考，但验证的是整单归属布尔值。

## 建议验收

按计划 B/C 共用样本。用 9007199254740993 和 Long.MAX_VALUE 分别验证内部实参及 Feign 原始查询串中唯一的 merchantId，避免转成 Map 后掩盖重复参数。只替换传输，保留 SpringMvcContract 和 SpringDecoder。两端独立固定路径、成功码和完整列表期望，区分空数组与 null。检查样本和 MVC 响应的 JSON 元素确为字符串，避免解码器自动转换数字掩盖类型错误。保留前导零和超安全整数原文，忽略动态时间。单改样本订单号应使两端均失败，还原后复测。
