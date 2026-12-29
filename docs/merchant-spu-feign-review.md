# 08 商家 SPU 回查审查（A0）

订单查询和整单归属校验通过 OrderMerchantScope.loadMerchantSpuIds 调用 ProductSpuClient.getSpuIdsByMerchant。商品端 ProductController 接收 GET /api/v1/internal/spu-ids?merchantId=…，ProductServiceImpl 按商家筛选 SPU。旧明细依赖返回的 SPU 列表判断归属，已记录商家范围的明细直接比对商家 ID。

MerchantSpuConsumerTest 已检查注解、样本解码和同一商家的两次 mock 调用。MerchantSpuProviderTest 直接调用控制器。两端均未观察 Feign 生成的请求，无法排除固定传入 42 或查询参数拼装错误。

建议保留原覆盖，沿用 SkuBatchConsumerTest 的 SpringMvcContract 和内存 Client，将真实 Feign 代理注入 OrderMerchantScope。用两个不同商家各调用一次，在调用后逐条断言 GET、完整 URL 和无正文。两次均返回 HTTP 200，复用商品端唯一的 merchant-spu-ids-v1.json，失败副本只改 code 为 500。测试解码器用平台 Jackson 按 Feign Type 解码，核对两次解码均保留 101 和 9007199254740993，再断言成功返回两项、业务失败返回空，避免解码异常被捕获后误判通过。

方案可离线实施，仅覆盖测试解码器与内存请求，不验证生产解码器、网络或数据库。
