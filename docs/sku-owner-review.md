# SKU 归属契约独立审查

基线 `457e216`，仅静态核对本地源码。A 确认存在测试缺口，B 可在测试范围内落地。

## A 现状与边界

- `ProductController.getSkuOwner` 与库存 `ProductClient.querySkuOwner` 均声明 GET `/api/v1/internal/sku-owner`，必填查询参数 `skuId`，返回公共 `Result<SkuOwnerVO>`。商品从 SKU 取 skuId、spuId，从 SPU 取 merchantId。未查到 SKU 和库存 Feign 降级均返回 `Result.ok(null)`。
- `StockServiceImpl.setStockForMerchant` 先验归属再调用 `setStock`。空 data、空归属商户或商户不匹配均抛出 `STOCK_FORBIDDEN`。现有 `StockMerchantServiceTest` 用代理验证跨商户拒绝和查询入参，绕过 HTTP 与 JSON。商品测试未找到该端点的直接契约断言。
- 校验只读取 data 并比较商户，未核对响应 code 或返回的 skuId。错误码携带同商户数据、错返同商户 SKU 均可能通过。成功样本无法排除这些风险，建议另案评估，保留本轮运行时边界。

## B 可行性与验收建议

1. 商品测试资源唯一维护 `sku-owner-v1.json`，固定 code 数字 200、message 为 success、data 三个互异且大于 2^53−1 的 Long 范围内十进制字符串。两端用独立预期值，避免从样本反推桩数据。库存从模块目录定位同一资源，验证单模块和根目录运行均可读取。
2. MockMvc 使用真实控制器及加载了 `JacksonConfig` 的消息转换器，确保配置属性已注入。核对 `getSkusByIds([skuId])`、`getSpuById(spuId)`，严格比较完整 JSON 树及类型。缺参应为 400 且服务零调用。建议补查无 SKU 时 data 为空且不查 SPU。
3. 库存用 `SpringMvcContract` 解析真实接口，内存 Client 截获请求，校验方法、路径及唯一查询项（含重复值检查）。返回样本并按 Feign 传入的实际泛型解码，逐项核对包装和三个 Long。仅做反序列化可能容忍数字与字符串互转，需保留商品端类型断言。
4. 离线执行双端测试和原跨商户用例。临时改名 merchantId 后确认两端均因契约断言失败，恢复样本并校验哈希后复测。该验证不覆盖真实服务发现、网络降级或完整写入流程。
