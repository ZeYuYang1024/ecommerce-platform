# 会员回查订单 Feign 契约审查

**建议补齐两条出站 GET 回归。** 会员侧 MemberOutcomeHttpTest 验证入站 POST，和 MemberLedgerTest 一样模拟了 CheckoutOrders。订单侧 CheckoutSourceHttpTest 覆盖提供端，CheckoutPaymentsContractTest 针对支付客户端。它们都无法发现会员订单客户端的路径、头参数或返回泛型漂移。

## 调用与提供端

会员 CheckoutDriver 将下表配置项（前缀 `checkout.v2.tokens.`）的值传给 CheckoutOrders。订单服务 CheckoutApi.java 中的 CheckoutInternal 要求单值 `X-Checkout-Token`，鉴权失败返回 403，查无订单数据返回 404。

| 方法与独立请求样本 | 会员令牌配置项 | 提供端成功响应 |
| --- | --- | --- |
| GET /internal/checkout/v2/sources/S1 | member-order-source | 异步查询路由，LegacyScope.source 组装 `Result<Source>` 的 data |
| GET /internal/checkout/v2/outcomes/O2 | member-order-outcome | CheckoutDriver.outcome 读取已存结果或旧单取消载荷，返回 `Result<Outcome>` |

## 可执行样本

沿用 CheckoutPaymentsContractTest 的 SpringMvcContract、内存 Client 和 JacksonConfig 的 JsonMapper，直接代理真实 CheckoutOrders。分别传入 32 个 A、32 个 B 作为测试令牌。每例仅捕获一次 GET，按上表字面值断言原始路径，不引用共享路径常量。按头名忽略大小写汇总后仅有一个正确令牌值，查询串和正文均为 null。

内存响应固定 HTTP 200，手写 JSON 外层为 `{"code":200,"message":"success","data":…}`。平台将 long 和 Long 写为十进制字符串，积分和金额用 JSON 数字。下列两段分别替换 data。

```json
{"orderNo":"S1","userId":"9007199254740993","origin":"V2","phase":"ACCEPTED",
 "generation":null,"intentId":"I1","decision":"COMMIT","decisionVersion":"1",
 "assetHashes":{"POINTS":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "COUPON":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"},
 "userCouponId":"9007199254740995","points":100}
```

```json
{"orderNo":"O2","intentId":"I2","userId":"9007199254740997","revision":"3",
 "target":"PAID","acceptedPaid":true,"cancelledOnce":false,"releaseCoupon":false,
 "userCouponId":"9007199254740999","points":200,"paidAmount":100.00,
 "refundOrigin":"manual","refundTotal":42.34,"fullSuccess":false,"refundNos":["R1","R2"]}
```

样本符合 CheckoutV2 构造约束，摘要仅用于校验格式。部分退款小于实付，保留 PAID。解码前核对 Feign 传入的完整泛型，再按该类型读取。逐项断言 code、message 和独立构造的完整 record，含枚举键、退款集合、超过 2^53 的精确整数及用字符串构造的 BigDecimal。

**盲区**　固定响应只验证消费端兼容性，无法发现提供端单独改变输出。直接传令牌也不验证配置选择、真实鉴权、服务发现、拦截器、默认解码器或错误响应处理。资产恢复和退款证据一致性仍需业务测试。本次仅静态审查。
