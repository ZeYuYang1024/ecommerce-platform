# 商家对账 HTTP 与 JSON 契约审查

**计划 B 可行。** 静态核对基线 `1e4a3e5d` 后，建议仅调整 payment 模块的 `MerchantReconciliationControllerTest`。旧审查 `merchant-reconciliation-binding-review.md` 基于 `b0bdf3bc`，其中的分页四例、路径两例和大 ID 精确调用已落地（对账测试第 135–178 行）。沿用这些用例，更新响应断言即可。

## 序列化与成功响应

对账测试第 41–44 行只注册了真实异常处理器。参照 `MerchantSettlementControllerTest.java` 第 42–48 行，用 `AnnotationConfigApplicationContext(JacksonConfig.class)` 获取 `JsonMapper`，通过 `JacksonJsonHttpMessageConverter` 注入 standalone MockMvc，保留 `GlobalExceptionHandler`。

common 模块 `JacksonConfig.java` 第 44–45 行将 Long 和 long 序列化为字符串。`ReconciliationVO.java` 第 13 行的 id 为 Long。参照结算测试第 89–92 行，使用 Hamcrest `is(...)` 同时约束值和类型，避免转换掩盖差异。

- 对账测试第 48–78、94–132 行的列表 `data.records[0].id` 和详情 `data.id` 分别按夹具断言为 `"1"` 或 `"73"`。显式分页的 current、size 也要改为 `"3"`、`"17"`。保留批次号及冲突查询下以请求头为准的调用验证。
- 第 165–178 行断言详情 ID 为 `"4294967302"`，保留 `only()` 验证服务按顺序收到 `4294967301L`、`4294967302L`。成功码仍为数字 200。

## 参数类型错误

`MerchantReconciliationController.java` 第 22–30 行从请求头绑定 Long 商家 ID，分页为 int，详情路径为 Long。每例只使一项转换失败。

| 输入 | 非数字与正溢出 | 其他条件 | 例数 |
| --- | --- | --- | --- |
| X-Merchant-Id | invalid、9223372036854775808 | 列表和合法详情路径各测两值，均带 merchantId=2001，防止回退到查询参数 | 4 |
| page 或 size | invalid、2147483648 | 合法商家头，另一分页项保持合法 | 4 |
| 路径 id | invalid、9223372036854775808 | 合法商家头 | 2 |

第 193–200 行已有两个非数字头用例，扩展为四例即可。common 模块 `GlobalExceptionHandler.java` 第 45–47 行将类型不匹配映射到 HTTP 400。`Result.java` 第 5–9、32–36 行定义 int 类型的 code，失败时 data 为空且由 NON_NULL 省略。参照结算测试第 117–128 行，十例统一断言 HTTP 400、`jsonPath("$.code", is(400))`、message 精确等于 `Invalid request parameter type`、`jsonPath("$.data").doesNotHaveJsonPath()`，并调用 `verifyNoInteractions(reconciliationService)`。显式 null 也应判失败。

缺头（第 183–188 行）保留 HTTP 400、数字码 400 和服务零交互，不套用类型错误文案。不可见详情（第 82–90 行）保留 HTTP 200、数字业务码 50010006 和服务调用。本审查未运行测试，运行结果由计划 C 验证。
