# 收银台退款证据查询 HTTP 测试审查

**结论：设计通过。** 已核对基线 `7fec00d`，本次仅评审设计。

- **入口与调用方**　支付服务 `CheckoutRefundController.refunds` 通过 `CheckoutV2` 映射 `GET /internal/checkout/v2/refunds`，读取 `X-Checkout-Token`。订单侧 `RefundRecovery` 经 `CheckoutPeers` 使用 `order-payment-refund`，会员侧 `CheckoutDriver` 经 `CheckoutPayments` 使用 `member-payment-refund`。两方均支持全量分页和按订单查询。
- **覆盖缺口**　`RefundLedgerMySqlTest:214–221` 直接调用控制器，已检查缺头、会员凭据成功、limit=501 和重复头。调用方测试模拟支付客户端。两者均未验证支付端 MVC 路由、参数绑定、默认值及响应序列化。
- **可行性**　支付模块已有 Spring Boot 测试依赖，父 POM 保留参数名。用 standalone MockMvc 加载真实控制器并模拟 `RefundLedger`，无需数据库或网络。请求写死路径和头名，使用两枚不同的 32 位虚构字母串。分别验证默认调用 `page(null, 0L, 100)` 和 32 字符订单号、`Long.MAX_VALUE`、500 的组合，核对 HTTP 200、证据内容和下一页游标。
- **拒绝分支**　缺失、错误、重复凭据或双空配置应返回 403，混入非法参数仍优先鉴权。鉴权通过后，空白或超长订单号、游标格式错误或溢出、limit 为 0、501 或格式非法应返回 400。所有拒绝请求均断言账本零调用。空字符串 cursor、limit 会触发 MVC 默认值，应与非法格式分开。
