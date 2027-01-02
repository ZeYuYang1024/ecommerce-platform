# 管理端对账查询参数绑定审查

**建议按计划 B 补充六个失败请求和一个有效详情请求。** 本地快进至 `a404916c` 后核对了支付模块与公共模块。旧基线 `7fec00df` 缺少参数类型不匹配的专用处理，提交 `52cffdc6` 已补齐该映射。无需修改生产代码。

## 覆盖缺口

基线测试中，只有支付模块的 `AdminReconciliationControllerTest` 引用了该控制器或完整路由。五个用例覆盖触发对账、默认分页、显式分页、大 ID 差异详情和批次不存在。最后一种仍返回 HTTP 200。该类使用平台 Jackson，但 standalone MockMvc 未注册共享异常处理器。`AdminReconciliationQueryTest` 在服务层测试查询，公共模块的 `GlobalExceptionHandlerTest` 手工构造异常并直接调用处理器。两者都无法验证真实请求能否在调用服务前被 MVC 拦截并返回约定的 JSON。

## 请求与断言

`AdminReconciliationController` 将类级路径 `/api/v1/admin` 与方法路径组合。以下均为 GET，每个输入单独请求一次，列表省略另一参数以使用默认值。

| 路径 | 参数及类型 | 非数字 | 正向溢出（最大值加一） |
| --- | --- | --- | --- |
| `/api/v1/admin/reconciliation` | 查询参数 `page`，int，默认 1 | `abc` | `2147483648` |
| `/api/v1/admin/reconciliation` | 查询参数 `size`，int，默认 10 | `abc` | `2147483648` |
| `/api/v1/admin/reconciliation/{id}` | 路径变量 `id`，Long | `abc` | `9223372036854775808` |

公共模块的 `AutoConfiguration.imports` 列出 `GlobalExceptionHandler`。其 `handleArgumentTypeMismatch` 将 `MethodArgumentTypeMismatchException` 映射为 HTTP 400，响应体应含数字 `code=400` 和固定 `message="Invalid request parameter type"`。`Result` 使用 `NON_NULL`，每例应以 `doesNotHaveJsonPath()` 确认 `$.data` 完全缺失，并以 `verifyNoInteractions` 检查整个 `ReconciliationService` mock。只检查 HTTP 状态会漏掉错误体退化。

固定错误文本是客户端响应契约的一部分。无论哪个参数转换失败，客户端都能收到一致的提示，无需解析框架异常。六个用例都应精确匹配完整的 `message`，确保提示不回显用户输入，也不附带底层转换异常的细节。

## 离线验证边界

新类 `AdminReconciliationBindingTest` 使用真实控制器、standalone MockMvc 和显式注册的共享 advice，沿用旧测试从 `JacksonConfig` 获取的 `JsonMapper` 与 `JacksonJsonHttpMessageConverter`。用同一配置请求详情 `/api/v1/admin/reconciliation/42`，让 mock 返回 ID 为 42、批次号为 `REC042` 的对象。检查 HTTP 200、数字 `code=200`、`message="success"`、字符串 `data.id="42"` 和批次号，并用 Mockito `only()` 验证仅调用一次 `getReconciliationDetail(42L)`。平台将 Long 序列化为字符串。

本次为静态审查。后续离线联跑新旧两类，确认无失败或跳过。standalone 测试不验证应用启动装配、过滤链或数据库行为，也不为可转换的零值和负数新增范围限制。
