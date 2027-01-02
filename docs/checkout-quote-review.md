# 结算优惠券报价消费者评审

基线 `0c68babc`，仅静态核查。两端声明一致。建议补订单侧 Feign 消费者测试，现有测试工具足以在内存中完成。

## 调用链与覆盖缺口

- 订单侧 `CheckoutSnapshot.java:133` 有券时传入 `config.token("coupon", "quote")` 和报价请求。回显请求必须相等，折扣直接参与实付计算，有效期会缩短默认 60 秒结算窗口。商家金额错配可能导致校验失败，时间解码错误可能改变可用窗口。
- `CheckoutPeers.Coupon.quote` 和券侧 `BranchController.quote` 共用 `CheckoutV2.QUOTE`，即 `POST /internal/checkout/v2/coupons/quote`。控制器在 `checkout.v2.enabled=true` 时启用，绑定 JSON 请求体，执行 `auth.require(request,"quote")` 后返回 `Result.ok(ledger.quote(body))`。
- `CheckoutV2MySqlTest:53,182,464` 注册模拟 Coupon 并预设报价，绕过 HTTP。`CouponCheckoutMySqlTest` 直接调用账本。`CouponQuoteHttpTest` 用独立 MockMvc 覆盖绑定、成功响应、错误操作令牌、缺失/空白/重复/合并头和小计超额。它使用数字 ID 样例，未显式装配项目 JacksonConfig，按 Instant 回读时间，无法证明订单代理实际发出的 JSON 或泛型解码正确。

## 建议的离线验收

1. 在订单 client 测试包参照 `CheckoutCartConsumerTest`，用 `JsonClientTestSupport.clientContext()` 获取项目 Jackson 3 JsonMapper 和 SpringEncoder，配合 SpringMvcContract、真实 CheckoutPeers.Coupon 代理和记录请求的内存 Client。只调用一次，断言捕获一次 POST，完整 URL 等于 `http://ecommerce-coupon/internal/checkout/v2/coupons/quote`，不带查询。固定字面值可发现共享常量漂移。忽略头名大小写汇总 `X-Checkout-Token`，要求唯一值严格等于传入的模拟令牌。用 `assertJsonContentType` 校验唯一 application/json，允许 charset。
2. common 的 `JacksonConfig` 为 long 和 Long 注册 ToStringSerializer。金额保留 JSON 数字，商家键为字符串。对完整请求做 JSON 树比较，忽略对象键顺序，避免按 DTO 回读掩盖类型变化。固定期望如下。

```json
{"userId":"7","userCouponId":"81","originalTotal":40.35,"merchantSubtotals":{"23":28.01,"11":12.34}}
```

3. 内存 Client 返回 HTTP 200 和独立手写的成功体，禁止从捕获请求或共享 DTO 生成。下面的 ID 按项目配置写成字符串。JacksonConfig 的自定义日期格式只涉及 LocalDate、LocalTime 和 LocalDateTime，未覆盖 Instant。用 UTC 样例验证时间点。

```json
{"code":200,"message":"success","data":{"request":{"userId":"7","userCouponId":"81","originalTotal":40.35,"merchantSubtotals":{"23":28.01,"11":12.34}},"templateId":"42","ruleHash":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","discount":3.25,"validUntil":"2035-01-01T00:00:00Z"}}
```

4. 先断言 Feign 传给 decoder 的 Type 等于 `ParameterizedTypeReference<Result<Quote>>` 所取类型，再按 `mapper.constructType(type)` 解码。逐项核对 code、message、两个 long ID、总额、完整 Long 键小计表、templateId、64 位 ruleHash、折扣与 Instant。金额用十进制字符串构造 BigDecimal。两笔小计之和等于总额，满足 QuoteRequest 允许小计之和不超过总额的约束。

## 边界与回退

消费者测试可发现映射、头、数字类型和返回签名回归。内存 Client 与显式 decoder 未验证部署令牌、实际 SpringDecoder 装配或跨服务通信。后续可离线定向运行 CheckoutQuoteConsumerTest，临时仅改客户端路径，确认 URL 断言失败后还原复测。无需数据库或生产环境。回退可独立删除新增测试及本记录。
