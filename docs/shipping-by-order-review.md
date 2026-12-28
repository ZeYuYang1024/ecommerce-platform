# 买家查轨迹前的运单定位契约审查

**设计通过（基线 `2ab77cb`）。** 建议按计划补齐成功响应的双端测试。物流的 `ShippingServiceImplTest` 检查订单号对应的内部 ID 和查无运单分支，订单的 `BuyerLogisticsControllerTest` 用对象桩验证先查订单 42、再查运单 72。两者都绕过了 JSON 转换。

`InternalLogisticsController.getByOrderId` 返回 `Result<ShippingOrderVO>`，订单侧的 `ShippingOrderLookupVO` 只声明 `Long id`。`OrderQueriesImpl.buyerTracking` 检查响应、状态码和 data 后，直接把 `data.id` 传给 `getTrackingByShippingId`。若字段改名且未知字段被忽略，下一次查询可能收到 null。

## 验收要点

- 双端核对 `GET /api/v1/internal/logistics/shipping/by-order/{orderId}`。物流侧合并类和方法路径，按实际参数名解析未显式命名的 `@PathVariable Long orderId`，验证服务桩收到该值。Feign 侧检查显式绑定的 `orderId`。
- 物流维护唯一的 `contracts/shipping-by-order-v1.json`。用公共 `JacksonConfig` 序列化真实控制器响应，逐项与样本核对整数 `code=200`、字符串 `message="success"`、对象 `data` 和字符串 `data.id`。Long 按字符串输出，建议用 `"9007199254740993"`，与订单 ID 区分。样本可含 `orderId`、`providerName`，避免沿用履约摘要测试的整树相等断言。
- 订单侧用 `LogisticsClient.getShippingByOrderId` 的实际泛型返回类型读取同一样本，扩展外层和 data 字段后再读一次。两次都断言固定的运单 ID，避免从样本动态推导期望值。

后续仅将样本的 `data.id` 改名为 `shippingId`，应观察到双端失败，恢复后复绿。本次为源码和测试设计审查，未执行变异验证。范围不含异常映射、真实网络和数据库。
