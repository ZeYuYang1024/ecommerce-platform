# 券报价双端精度审查

基线 `c6468b0f`。静态复核未发现阻塞 B、C 的问题。只需新增测试并按需重载测试辅助方法。券端必须为新用例单独配置转换器，否则默认 MVC 的数字响应会让字符串断言失败。保留旧例及其默认配置。

## 源码与配置

- common 的 `CheckoutV2.java:68` 中，用户、用户券和报价模板 ID 均为 long。请求将商家分摊复制到按 Long 排序的 TreeMap，金额经 money 处理。分摊和只要求不超过原价，丢键后仍可能通过校验。
- common 的 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 列出 `JacksonConfig`。其 PlatformJson 模块对 Long 和 long 注册 ToStringSerializer，未定制 Long 键或字符串 ID 反序列化。JSON 对象键本来就是字符串，须另验精确键值及绑定后的类型。
- 订单端 `CheckoutQuoteConsumerTest` 已覆盖短字符串、路由和令牌。`JsonClientTestSupport` 将公共 JsonMapper 的转换器置于首位供 SpringEncoder 使用。响应由测试自定义解码器按泛型读取，客户端桩固定返回 SUCCESS。
- 券端 `BranchController.quote` 鉴权后直接将请求交给 ledger 并包装结果。`CouponQuoteHttpTest` 的 standaloneSetup 未加载公共配置，旧例收发短数字，另建的 mapper 只读取到期时间。

## 建议与验收

两端使用同一份字面量请求，原价 40.35。用户、用户券、模板分别为 `"9007199254740995"`、`"9007199254740997"`、`"9007199254740999"`，模板只出现在响应。商家 `"9007199254740992"` 对应 28.01，`"9007199254740993"` 对应 12.34。两键经过 binary64 舍入会重合。

1. B 重载 client 以接收独立手写成功响应，旧例继续传 SUCCESS。对捕获的请求字节解析 JSON 树，与字面量树比较，区分字符串和数字，忽略字段顺序。禁止从请求回显生成响应。解码后比较完整 Quote，含两个 Long 键对应的 BigDecimal、模板、折扣、摘要及到期时间。
2. C 参照 `CouponVerifyProviderTest:77–81`，用可关闭的 AnnotationConfigApplicationContext 加载 JacksonConfig，获取 JsonMapper 并通过 setMessageConverters 安装 JacksonJsonHttpMessageConverter。携带报价令牌提交原始字符串请求，独立构造 QuoteRequest 做精确打桩及 verify。检查 HTTP 200、成功信封和实际响应树中的三个字符串 ID、完整双键金额及其余报价字段。避免把 ID 转为 long 后才比较响应。
3. D 离线跑两类测试，临时将一侧实际商家键从 993 尾号改为 992，保持预期不变，确认失败后还原复测。

本审查未运行 Maven。双端桩测试可验证指定转换器下的契约，无法证明部署时转换器顺序、完整 Feign 解码链、真实账本或浏览器行为。回退时撤销新增用例和配套测试辅助改动即可。
