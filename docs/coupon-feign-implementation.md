# 08 订单验券 Feign 成功响应解码实施记录

按[评审建议](coupon-feign-review.md)，订单端 `sendsStringIdsAndNumericMerchantSubtotals` 将券端成功样本原始字节作为内存 HTTP 200 响应体。测试 decoder 使用平台 JsonMapper，按 Feign 传入的 type 从响应流反序列化。

Feign 调用和独立反射绑定共用成功断言，检查业务码 200、消息 `success`、data 类型 CouponVerifyVO，以及 valid 为真、discount 数值等于 12.34、couponName 为“满百优惠券”、templateId 为 9007199254740997。保留单次 POST、完整 URL、请求 JSON 整树检查及反射绑定前的响应节点类型检查。

## 离线验证

在仓库根目录使用 JDK 21 和 Maven 4.0.0-rc-7 执行：

```sh
sha256sum ecommerce-coupon/src/test/resources/contracts/coupon-verify-success-v1.json
mvn -o -pl ecommerce-coupon,ecommerce-order -am -fae -Dtest=CouponVerifyProviderTest,CouponVerifyConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
```

成功样本 SHA-256 为 `d9d7677dae3ade24d5acedc11188b1e2015e0be284b462159107668276888edc`。构建成功，CouponVerifyConsumerTest 和 CouponVerifyProviderTest 各通过 2 项，无失败、错误或跳过。

本次仅验证测试 decoder，未覆盖生产解码配置、真实网络或降级行为。未改动生产代码和样本，变异测试留给独立验收。回退时撤销本次消费测试增量和本记录。
