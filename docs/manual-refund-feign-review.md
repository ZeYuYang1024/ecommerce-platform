# 手工退款 Feign 契约独立审查

**结论：建议按计划补支付端离线消费者测试。** 基线 `7fec00df` 的支付端 `OrderClient` 与订单端 `AfterSaleController` 在方法、路由及返回类型上对应。现有样本和编解码组件足以实施，无需修改生产代码或复制样本。本次仅做静态审查，未运行测试。

## 基线缺口

支付端 `PaymentServiceImplTest.manualRefundRequestV1` 和内部类中的 `manualRefundStateV1` 使用反射与模拟客户端，能检查声明和业务调用，但无法观察 Feign 展开路径后的请求、实际 JSON 字节和响应泛型解码。订单端 `ManualRefundRequestProviderTest` 与 `AfterSaleServiceTest` 已通过 MockMvc 使用下列样本，覆盖的是服务端入口。两侧之间仍缺支付客户端实际生成 HTTP 请求的证据。

## 可行方案与判定标准

沿用支付端 `MerchantOwnershipConsumerTest` 的 `JacksonConfig`、`FeignHttpMessageConverters`、`SpringMvcContract` 和 `SpringDecoder`。参照订单端 `JsonClientTestSupport`，将同一上下文的转换器 provider 传给 `SpringEncoder`，本地依赖也有该构造器。绑定真实 `OrderClient`，仅替换底层 `Client`，在此检查请求并返回 HTTP 200 和 JSON 响应，避免联网。

样本从支付模块相对路径 `../ecommerce-order/src/test/resources/contracts/` 读取，依赖模块工作目录。样本没有定义路由，预期路径应独立写出。

- **POST** 精确匹配 `/api/v1/internal/orders/ORD-42/manual-refunds`，无查询串，媒体类型为 `application/json`，允许字符集参数。分别用 `full-1 / cancel order / null / false` 和 `partial-2 / damaged item / BigDecimal("12.34") / true` 构造命令，将请求体解析为 JSON 树，与 `manual-refund-request-v1.json` 的 `before`、`after` 完整比较。不要从样本反序列化生成输入。缺失 `amount` 与显式 null 必须能区分。控制器返回 `Result.ok()`，按 `Result` 的 NON_NULL 规则回送 `{"code":200,"message":"success"}`，断言解码后两字段及空 data。
- **GET** 精确匹配 `/api/v1/internal/orders/ORD-42/manual-refunds/REQ-7`，用不同标识捕获路径变量互换，检查无查询串、无请求体。逐项回送 `manual-refund-state-v1.json` 中的 REJECTED、PENDING、UNKNOWN 对象，断言 `Result<String>` 的 code 为 200、message 为 success、data 等于对应状态名。UNKNOWN 也是成功响应中的业务状态。

## 风险与边界

后续验收应分别在临时副本扰动 POST 和 GET 路径，确认对应断言失败并在还原后复测。该方案无法验证服务发现、线上拦截器、降级、退款落库或历史状态兼容性。回滚仅需移除新增测试和审查文档。
