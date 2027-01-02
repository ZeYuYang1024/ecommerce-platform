# 支付 Outbox 只读审查

静态比对 7fec00df 与 8f0f7fb8，两个版本的 AdminPaymentController、OutboxQuery、控制器单测和参数校验测试均逐文件相同。列表和汇总当前都传入 `OutboxQuery("payment", topic, status, aggregateId)`，未发现范围偏差。

两版 AdminPaymentControllerTest 直接调用方法，用 `any()` 匹配查询，列表显式传入 1、10。PaymentServiceImplTest 自行构造查询，校验测试覆盖重试。8f0f7fb8 新增的 AdminPaymentRetryScopeTest 只验证批量重试。上述测试均无法检出两个 GET 的 HTTP 参数绑定或查询组装偏差。

建议用 standalone MockMvc 和模拟 PaymentService 各测全筛选、无参数两种请求，共四例。

- GET `/api/v1/admin/payment/outbox` 验证自选分页和默认 page=1、size=10，检查 `$.data.records[0].aggregateId`。
- GET `/api/v1/admin/payment/outbox/summary` 检查 `$.data.failedCount`。

每例断言 HTTP 200 和 `$.code == 200`，捕获唯一一次服务调用的查询，逐项核对 aggregateType 固定为 payment、topic、整数 status 和 aggregateId。无参数时后三项均为 null。用不同的 topic 和 aggregateId 检出错位，并验证无额外交互。列表漏传字段或汇总错域均应触发断言失败，变异验证留待测试阶段。
