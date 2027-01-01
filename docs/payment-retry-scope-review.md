# 支付 Outbox 批量重试范围复核

本地 `7fec00df` 是远端 master `6ff8bc27` 的祖先，已用 `git ls-remote` 核实远端。两版的 AdminPaymentController、OutboxRetryRequest、OutboxQuery 及既有控制器测试一致。建议在远端基线上补隔离 HTTP 测试。

控制器第 59–68 行当前完整传递筛选条件。AdminPaymentControllerTest 用 `any()` 匹配查询，AdminPaymentControllerValidationTest 已检查非法输入和返回数量，但成功路径未核对查询。若组合条件漏传 aggregateId，同主题、同状态的其他聚合也可能被重投，现有成功断言仍可通过。

- 沿用 standalone MockMvc、真实 MVC 校验和 GlobalExceptionHandler，仅 mock PaymentService。分别仅传 topic、status、aggregateId，再覆盖三者组合，使用易区分的值和不同正数 limit。
- 成功时断言 HTTP 200、code 200 和 data 影响数。捕获唯一一次调用，逐项核对 payment、三项筛选（缺省为 null）及 limit，排除额外交互。
- 正数 limit、无 status 且两字符串均为纯空白时，断言 HTTP 400、code 400、消息 `retry batch requires a filter` 和服务零调用。

离线验收应确认漏传 aggregateId 时测试失败，恢复后支付回归通过。此测试只覆盖 HTTP 到服务的参数传递，无法验证实际重投范围。无需生产操作，回退仅删除新增测试及本文。
