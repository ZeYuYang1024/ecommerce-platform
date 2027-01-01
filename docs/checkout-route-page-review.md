# 过期路由分页回归静态审查

建议在 `CheckoutV2MySqlTest` 增加三轮 `scan()` 用例。`missingWorkBeyondFirstPageIsRebuilt` 验证的是 `repair` 的分类型 `cursors`，`repairFailureCannotSkipExpiry` 只覆盖单条过期。`CheckoutRecovery.decisions` 另用实例字段 `after`，按 `order_no > after` 升序取 100 条，满页记末键，短页清空。已关闭行会退出候选集，单看最终总数可能漏掉游标失效。

## 数据与断言

沿用本机隔离 MySQL 和模拟参与方，保持桶启用且代次不变。用同一 BUYER、102 个不同 nonce 和 `request(null, false)` 调用真实 `RoutedCheckout.issue`，确认 102 条 REGISTERED 且无意图。按 MySQL 的 `ORDER BY order_no` 保存键序 K1 至 K102。以数据库 `now(6)` 加减一天设置过期时间，初始仅 K1 在未来，不依赖发号顺序或睡眠。

| 调用 | 扫描前调整 | 累计关闭 | 仍注册 |
| --- | --- | --- | --- |
| 第一次 | 无 | K2 至 K101 | K1、K102 |
| 第二次 | 仅将 K1 设为过去 | K2 至 K102 | K1 |
| 第三次 | 无 | 全部 | 无 |

每轮按 intent_id 左联路由与意图，逐键核对全部 102 行。关闭行应为 CLOSED，意图订单号一致且为 ABORT / EXPIRED，注册行应无意图。扫描内部调用 `attempt(..., true)` 会主动关闭注册，测试端只读库，避免代为推进。`safe` 会捕获单行异常，扫描正常返回不足以证明成功。

## 隔离与变异

`OrderMySqlFixture` 全类共享上下文，逐例清表不会重置游标。建议用真实依赖新建独立 CheckoutRecovery，三轮复用同一实例，保持夹具手动扫描，避免后台调度干扰。沿用资源锁和环境开关。

若满页后仍从头查，第二轮会提前关闭 K1。若短页保留末键，第三轮 K1 仍注册。两种变异应分别在对应轮失败。以上是静态预期，实际运行及变异验证留给计划 C，仅限本机隔离库。
