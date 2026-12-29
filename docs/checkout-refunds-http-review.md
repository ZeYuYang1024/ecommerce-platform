# 退款证据分页 HTTP 复核

基线 `7fec00d`，结论为**可实施**。支付模块已有 `spring-boot-starter-test`，父 POM 保留方法参数名，支持控制器按名绑定。可用 standalone MockMvc 构造 `CheckoutRefundController`，注入模拟的 `RefundLedger` 和两枚不同的 32 位合成字母数字令牌，无需启动服务或连接数据库。

订单侧 `RefundRecovery` 和会员侧 `CheckoutDriver` 都按全量或指定订单读取，每页请求 100 条，依赖 `nextCursor` 续读。`RefundLedgerMySqlTest.accessAndBounds` 直接调用控制器，仅验证会员成功、缺头、重复头和上限 501，未验证路由、默认绑定、订单身份和响应序列化。

## 建议断言

- 固定 `GET /internal/checkout/v2/refunds` 和 `X-Checkout-Token` 字面值。两种身份各测省略参数和显式边界，分别验证仅调用一次 `page(null, 0L, 100)` 和 `page(32字符订单号, Long.MAX_VALUE, 500)`。断言 HTTP 200、`code=200`、`message=success` 和 `data.items`。默认请求用非空续页验证 `data.nextCursor` 为字符串，最大游标请求用空末页，避免虚构更大的游标。
- 缺头、错误令牌、重复同值头、两项令牌配置均空应返回 403。另将无效身份与非法参数组合，验证鉴权优先。单项配置为空时另一有效身份仍可访问。
- 有效身份下分别传空白或 33 字符订单号、负游标或 `9223372036854775808`、limit 为 0、501 或非数字，应返回 400。该溢出值为 19 位，可走到 Long 解析分支。所有拒绝均验证账本零交互。

本次仅静态复核。HTTP 测试覆盖参数传递和响应契约，实际 SQL 分页与关联去重仍由账本集成测试验证。
