# 支付单条 Outbox 重试静态审查

继承后 HEAD `18f213ed` 与本地 `origin/master`（`f7557de7`）的树均为 `516f896c`。计划可行，现有实现已传播写入异常。两版均缺少从单条 HTTP 请求到 Mapper 写失败的回归测试。AdminPaymentControllerValidationTest 模拟支付服务，覆盖单条 0/1 和批量异常，PaymentServiceImplTest 模拟 Outbox 服务。

建议用 standalone MockMvc 注册真实 AdminPaymentController、PaymentServiceImpl、OutboxServiceImpl 和 GlobalExceptionHandler，模拟 Mapper 及无关依赖。照 OutboxServiceImplTest 在 `@BeforeAll` 用 MybatisConfiguration 创建 MapperBuilderAssistant，设置 currentNamespace 后调用 `TableInfoHelper.initTableInfo(assistant, OutboxMessage.class)`。否则 Lambda 更新条件可能在进入 persist 前就构造失败。

对 `POST /api/v1/admin/payment/outbox/retry` 传 `{"messageId":42}`。每例验证 `update(null, wrapper)` 恰好一次，首参用 isNull() 匹配。返回 0/1 时应为 HTTP 200 且 data 分别为 0/1。分别抛 Spring DataAccessException 子类与 MyBatis PersistenceException 时，断言 resolvedException 为 OutboxPersistenceException、operation 为 retryMessage、cause 与原异常同一实例。通用处理器应返回 HTTP 500、code 500、message 为 `Internal server error`，响应全文不含异常中的敏感标记。仅检查 500 会漏掉原异常直接透传的回归。
