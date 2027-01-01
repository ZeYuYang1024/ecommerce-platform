# 平台对账 HTTP 边界独立审查

**结论：可实施。** 本地核对 `7fec00d` 与 `ff53b72`，两版支付对账 Java 文件、公共 `Result` 与 `JacksonConfig` 一致。两版均有服务实现测试和商家控制器测试，后者走 `/api/v1/admin/merchant/reconciliation` 与商家专用方法。两版测试均未直接覆盖平台控制器或平台路由，无法检出平台方法误调和分页传参错误。

建议新增 `AdminReconciliationControllerTest`，用离线 MockMvc、平台 Jackson 和模拟的 `ReconciliationService` 覆盖下列五例。基路径为 `/api/v1/admin/reconciliation`，每例验证目标方法仅调用一次且无其他服务调用。

| 请求 | 服务调用 | 响应核查 |
| --- | --- | --- |
| POST 基路径/run | `runReconciliation()` | `data.batchNo` |
| GET 基路径 | `listReconciliations(1, 10)` | 默认分页及 `data.records` |
| GET 基路径?page=2&size=7 | `listReconciliations(2, 7)` | 显式分页及记录内容 |
| GET 基路径/{id} | `getReconciliationDetail(id)` | 大 Long 原值传入，响应 ID 为字符串，核对 `details[0].diffReason` 和数值金额 |
| GET 基路径/{id}，记录缺失 | 同上，返回 null | HTTP 200、业务码 200、消息 `success`，省略 `data` |

服务查无记录时返回 null，控制器仍调用 `Result.ok(null)`。公共 `Result` 标注了 `NON_NULL`，建议用 `jsonPath("$.data").doesNotHaveJsonPath()` 排除显式 null。平台 Jackson 也将分页中的 long 值序列化为字符串。

本次只审查现有 HTTP 行为。对账业务口径、鉴权和生产放量不在验证范围内。
