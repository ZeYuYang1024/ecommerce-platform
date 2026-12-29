# 商家整单归属查询契约审查

**基线 `9bf57be` 两端声明一致，建议补共享样本和离线双端测试。** `OrderInternalController:51–53` 与支付 `OrderClient:26–28` 均使用 `GET /api/v1/internal/orders/merchant/owns-entire-order`，查询参数为 `merchantId`（Long）和 `orderNo`（String），返回 `Result<Boolean>`。控制器依靠 Java 参数名绑定，Feign 显式指定参数名，单侧重命名就可能导致请求失败。

`OrderInternalApiImpl:123` 在订单不存在或归属校验报 `ORDER_FORBIDDEN` 时返回 false，其他业务异常继续抛出。false 是成功响应中的拒绝结果。`PaymentServiceImpl:408` 仅放行非空、业务码 200 且 data 为 true 的响应，否则抛出 `PAYMENT_NOT_FOUND`。订单 MySQL 用例直接发请求，支付服务测试模拟 OrderClient，均无法检出真实 Feign 发错参数或解码类型漂移。

## 建议验收

- 沿用手工退款 GET 模式，在订单测试资源中维护唯一 v1 样本，固定方法、路径、参数和两态完整信封 `{"code":200,"message":"success","data":true}` 与对应的 false。独立断言 data 为 JSON 布尔值及各自预期值，避免字符串被 Jackson 自动转换后误通过。
- 订单端用真实控制器、MockMvc 和平台 Jackson，模拟 OrderInternalApi。逐态校验 HTTP 200、完整 JSON 树及精确入参调用一次，防止模拟对象默认 false 掩盖漏调。
- 支付端用 SpringMvcContract 构建真实 OrderClient，内存 Client 核对 GET、路径和解码后的查询键值对，忽略顺序并保留重复次数，拒绝缺项、重复和额外项。用 SpringDecoder 解码两态，核对 code、message 及 Boolean 类型和值。
- 后续离线验证可分别反转控制器结果、改错 Feign 参数名，确认对应侧失败，恢复后复跑并留存日志。范围限于 HTTP 契约，不验证数据库归属算法或线上链路。无需改运行时、依赖或数据库，删除新增样本和测试即可回退。
