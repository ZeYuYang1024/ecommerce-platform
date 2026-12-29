# 订单 JSON 写请求测试审查

计划可行。当前 HEAD 与计划基线 c007866 的文件内容一致。五组注册相同，前三组及 PointsReserve 用工厂方法，PointsRelease 内联。包内测试工具可统一注册 JacksonConfig、FeignHttpMessageConverters 和定制器，用上下文的 JsonMapper 将 JSON 转换器置首，刷新后通过该上下文的 provider 构造 SpringEncoder。每例用 try-with-resources 独立关闭，避免静态共享或默认转换器抢先处理大整数。

五组均保留单次 POST、完整 URL 和请求样本 JSON 树等值断言。各自保留以下差异。

| 测试 | 保留范围 |
| --- | --- |
| CheckoutCart | 订单路径 42、X-User-Id 为 17、购买行、解码类型 `Result<Void>`、成功空数据及 HTTP 200 下业务码 409 |
| CouponUse | 字符串形式的超大券 ID、订单号 ORD-42、Result.ok() 桩 |
| CouponVerify | 字符串 ID、数值商户小计、按返回类型解码、折扣与模板 ID、70010011 响应缺少 data 且解码为空 |
| PointsReserve | userId 字符串、points 整数、按返回类型解码、预留号与数量及状态、未知字段兼容、积分不足 10020010 |
| PointsRelease | 路径与正文预留号、ORDER_CREATE_FAILED、幂等键、Result.ok() 桩 |

CouponVerify 和 PointsReserve 的独立响应测试仅加载 JacksonConfig，保持原样。两处桩不验证响应解码。

CouponVerify、PointsRelease 直接取 Content-Type 并用 includes，可能漏掉不同大小写的重复头。沿用其余三组的策略，忽略头名大小写汇总全部值，限定唯一值，解析后用 equalsTypeAndSubtype 精确匹配 application/json。边界测试用能同时保存不同大小写键的 Map，验证混合大小写及参数通过，缺失、跨大小写重复、错误类型和通配符失败。
