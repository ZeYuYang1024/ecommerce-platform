# 批量 SKU 成功契约独立审查

**计划 A 通过。** 审查前 HEAD 为 `047fe048ddfe48df3a90eceaafe393f27c15d9bd`，即目标提交。该合并补的是履约摘要 Feign 测试。现有 ProductControllerTest 直调方法并检查局部路由注解，未验证 HTTP 参数绑定和 JSON。订单测试替换了商品调用，未验证 ProductSpuClient 的请求生成与泛型解码。补测能覆盖 CheckoutSnapshot、OrderCheckoutImpl、OrderInternalApiImpl 和 AfterSaleService 共用的接口。

## 验收边界

- 商品侧维护唯一静态样本 `sku-batch-v1.json`，两端独立写明输入和预期业务值。用 MockMvc 和公共 JacksonConfig 请求 `GET /api/v1/internal/products/skus/batch?ids=A&ids=B`，A、B 代表两个不同的数字。核对 SKU 和 SPU 查询实参，使用不同 SPU、商户和状态，反序返回 SPU 以检验按 ID 关联。按 skuId 匹配并检查总数和唯一性，selectBatchIds 不保证顺序。
- 检查 HTTP 200、code 200、message 为 success 和 data 两项。skuId、spuId、merchantId 使用超过 2^53−1 的十进制字符串，逐项核对 skuName、spuName、image、数值 price 和整数 spuStatus。spec 一项为字符串，另一项为 null 时键须省略。仅忽略动态字段。
- 订单侧用 SpringMvcContract 捕获真实客户端的一次 GET，核对路径和两个同名 ids 参数。内存返回同一样本，按 Feign 提供的 Type 用公共配置解码为 `Result<List<SkuBatchVO>>`，检查元素类型、Long、BigDecimal 和各字段值。解码可能容忍类型转换，线上 JSON 类型和缺键由商品侧严格断言。
- 后续离线 Maven 双端正测后，仅改变样本中一项 merchantId 的值，确认两端均因该值不符失败，恢复后复测。本次仅静态审查，未执行上述验证。范围限非空成功响应，不涉及数据库、生产调用、运行时代码、资金或库存状态。
