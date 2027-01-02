# 首次对账窗口 GET 提供端审查

**结论**　两基线均可新增无数据库的 `WindowReconciliationProviderTest`，无需修改业务代码。以下为本地 Git 快照静态核查。

## 基线与覆盖

本地 `7fec00df` 与远端快照 `c095337f` 的 `AdminOrderController`、`OrderInternalApi`、公共 `ReconOrderVO`、`Result`、`JacksonConfig` 和 `OrderBaselineMySqlTest` 内容一致。MySQL 测试已有正常窗口、坏 start 配空 end（第 490–499 行）、双端点相等及单端点不筛选（第 713–733 行）。两版均缺少独立验证 GET 输出类型和参数传递的订单测试。

仅远端快照有支付端 `WindowReconciliationConsumerTest` 和订单端 `BatchReconciliationProviderTest`。前者检查 Feign 请求并解码预设单行及空数组，后者覆盖批量 POST，均未执行窗口 GET 控制器。

## 提供端契约与建议

- 用 standalone MockMvc 装配真实 `AdminOrderController`，模拟构造器依赖。按批量测试做法，用最小 Spring 上下文加载 `JacksonConfig`，将其 `JsonMapper` 交给 `JacksonJsonHttpMessageConverter`。
- 按支付样本发送无请求体的 `GET /api/v1/admin/orders/recon`，传入 `start=2026-03-04T12:03:04` 和 `end=2026-03-04T16:07:08`。控制器第 108–118 行用 `LocalDateTime.parse` 解析。精确验证 `OrderInternalApi.reconciliationByCreatedAt(startTime, endTime)` 的两个时间值及顺序。
- 断言 HTTP 200、JSON、数字 `code=200`，按 JSON 节点类型核对 `data` 数组唯一一行。使用 `com.ecommerce.common.dto.ReconOrderVO`，订单模块同名响应类缺少 `updatedAt`。

| 字段 | Java 类型 | JSON 样本 |
| --- | --- | --- |
| orderNo | String | `"9007199254740993"` |
| amount | BigDecimal | `123.45`（按数值比较） |
| status | Integer | `2` |
| updatedAt | LocalDateTime | `"2026-03-04 15:06:07"`（Jackson 默认以空格分隔） |

- 空列表仍返回成功，断言 `data` 为 `[]`。分别将 start、end 之一改为非法日期，另一端保持有效。两例均应返回 HTTP 200、数字 `code=400`，且内部 API 零交互。空串会跳过解析，不能用作坏日期。
