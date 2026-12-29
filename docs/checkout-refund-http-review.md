# 收银台退款分页 HTTP 审查

基线 `7fec00d`，设计 A 可实施。支付模块已有 starter-test，父 POM 开启参数名保留，可用 standalone MockMvc 加载真实 `CheckoutRefundController`，仅模拟 `RefundLedger`。无需改运行时或连接数据库。

## 协议与调用方

- `CheckoutV2` 定义 `GET /internal/checkout/v2/refunds`，只接受一个 `X-Checkout-Token`。匹配 `checkout.v2.tokens.order-payment-refund` 或 `checkout.v2.tokens.member-payment-refund` 即可。配置值须为 32–256 个可见 ASCII 字符，排除空格和逗号。单方空配置不影响另一方。
- 订单侧 `CheckoutPeers` 与 `RefundRecovery` 支持全局扫描和按单查询，会员侧 `CheckoutPayments` 与 `CheckoutDriver` 传可选订单号和游标。两侧均传 limit=100，依赖字符串 nextCursor 续页。
- 控制器先验头，再校验字符串参数。orderNo 可省略，传入时非空白且 Java 长度 ≤32。cursor 默认 0，限 1–19 位 ASCII 数字且不超过 Long.MAX_VALUE。limit 默认 100，范围 1–500，禁止前导零。

## 覆盖缺口与验收

`RefundLedgerMySqlTest.accessAndBounds` 直接调用方法，仅断言缺头、会员成功、501、重复头的状态码。网关路由测试也未执行支付 MVC 绑定。新增测试应写死路径、头名和参数名，使用两个不同的合成令牌。

1. 分别验证订单和会员成功。省略参数核对 `page(null, 0L, 100)`，显式传 32 位订单号、非零游标和 500 核对实参。断言 HTTP 200、code=200、message=success、data.items 数组及非空字符串 data.nextCursor。
2. 缺头、错头、重复有效头、双方空配置均应返回 403。错误令牌叠加非法数字仍应返回 403。
3. 有效令牌下逐项传空白或 33 位订单号、负游标、`9223372036854775808`（19 位，触发解析溢出）、limit 0 或 501，均应返回 400。所有拒绝场景断言账本零交互。

本次仅静态核查。后续离线测试覆盖 MVC 映射、绑定和响应序列化，数据库分页及跨服务通信另行验证。

## 补充回归

有效令牌下，显式传入 `cursor=&limit=` 时应按默认值调用 `page(null, 0L, 100)`。空字符串订单号、非数字游标和 20 位前导零游标（数值为 1）均应返回 400，且不调用账本。
