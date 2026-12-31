# 08 批量订单对账 HTTP 契约审查

基线 `8f1fc599`。建议推进双端离线测试，成功空结果须用非空订单号列表查询未命中。

## 已有覆盖与缺口

- `OrderBaselineMySqlTest` 已覆盖 POST `/api/v1/internal/orders/reconciliation` 的混合命中和空请求。空数组得到 HTTP 200、业务码 400。`OrderInternalApiImpl.reconciliationByOrderNumbers` 限制每批 1 至 100 项，合法查询无匹配才返回成功空列表。无需重复数据库用例。
- `ReconciliationServiceImpl` 调用 `OrderClient.getOrdersByNumberForRecon`。现有同名服务测试通过 mock 返回成功空列表，未执行 Feign 请求编码或泛型响应解码。商家订单号测试可复用共享样本的读取方式，未覆盖本接口。

## 测试建议

1. 订单侧维护共享 JSON。MockMvc 调用真实 `OrderInternalController`，核对传给 `OrderInternalApi` 的完整列表和顺序。支付侧参考 `ManualRefundConsumerTest`，以 SpringMvcContract、SpringEncoder、SpringDecoder 和内存 Client 驱动真实 OrderClient，核对方法、路径、JSON 媒体类型及原始字符串数组，例如 `["00123","9007199254740993"]`。
2. 两端使用平台 JacksonConfig 和 `com.ecommerce.common.dto.ReconOrderVO`，订单模块同名 DTO 缺少 updatedAt。核对成功码及非空、空数组，逐项检查 orderNo 字符串、amount 小数、status 整数、updatedAt 字符串（默认 `yyyy-MM-dd HH:mm:ss`）及解码值。只忽略外层动态时间戳。查询未指定排序，多行按订单号匹配。
3. 订单端独立构造返回对象，支付端独立指定期望值，避免从样本同时生成输入与断言。后续离线 Maven 定向验证时仅改共享金额，确认双端均失败，恢复后复跑。

本测试仅验证双端 HTTP 契约，不验证真实数据库或服务发现。
