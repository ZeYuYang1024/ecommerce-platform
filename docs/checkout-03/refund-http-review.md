# 退款凭据分页 HTTP 审查

基线 `7fec00df`。建议按设计补支付端 standalone MockMvc 回归，无需改运行时代码。支付模块已有 `MerchantReconciliationControllerTest` 可参考。

## 路由和覆盖缺口

订单端 `CheckoutPeers` 和会员端 `CheckoutPayments` 都使用 `CheckoutV2.REFUNDS`。支付端 `CheckoutRefundController.refunds` 映射到 `GET /internal/checkout/v2/refunds`，要求恰好一个 `X-Checkout-Token` 值。测试应写死路径和头名，避免共享常量变动时测试同步漂移。

支付端 `RefundLedgerMySqlTest.accessAndBounds` 依赖数据库，直接调用方法，仅覆盖缺头、会员凭据成功、limit 为 501 和重复头。手传参数绕过了 MVC 路由和默认值绑定，也未检查订单端授权、响应序列化及拒绝后是否访问账本。

## 建议断言

- 两个调用方各用不同的合成凭据。按 `CheckoutV2.authorized`，配置值须为 32～256 个可见 ASCII 字符，排除空格和逗号。分别验证省略参数时调用 `page(null, 0L, 100)` 和传入 32 字符订单号、`Long.MAX_VALUE`、500 时的精确调用。各调用一次，断言 200 和 `$.data.nextCursor` 的字符串值。
- 缺头、错误值、重复同值、两项配置均无效应返回 403。无效配置可用空串和与请求头相同的短串，检验配置格式校验。错误凭据同时带非数字 limit 仍应返回 403，防止改为数值绑定后 MVC 提前返回 400。
- 已授权时，空白或 33 字符订单号、负游标、`9223372036854775808`、limit 为 0、501 或非数字均应返回 400。该溢出值恰为 19 位，可命中解析异常分支。所有拒绝场景均验证账本零交互。

本次仅做本地静态核对。模拟账本可验证控制器传参与返回值，无法验证 SQL 分页、网关转发或实际凭据注入。
