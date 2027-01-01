# 08 支付对账按号补查归属审查

## A 核实结论

B、C 可行。本地 `7fec00df` 与 `origin/master@809b0c47` 的 `ReconciliationServiceImpl.runReconciliation` 均对支付和近期退款涉及的缺失订单号排序去重，每 100 个补查一次。响应通过外层检查后直接写入 `byOrder`，额外编号可制造差异，跨批编号可覆盖已取订单。仅检查全部缺失号仍会放过跨批覆盖。

两版 `OrderInternalController` 均将 POST `/api/v1/internal/orders/reconciliation` 转交 `OrderInternalApiImpl.reconciliationByOrderNumbers`。请求长度须为 1–100，按订单号 IN 查询并返回库中编号。未命中可少返或空返。`OrderBaselineMySqlTest` 已请求已知号与缺失号的组合及空请求。支付侧 `ReconciliationServiceImplTest` 覆盖单号空返回和初查失败，百条用例在初查已取齐，未验证跨批归属。

## B 消费端边界

复用本次发送的子列表，逐行检查后再写入。null 行、null 编号或不在本次列表的编号均走 `failSource`，状态 2，原因“订单数据读取失败，请重跑对账”，仅插入一次失败批次，零明细。避免在捕获运行时异常的区段内写失败批次，以免插入异常触发再次调用。保留合法重复号后值覆盖、初查窗口和分页行为。

## C 离线验收与回滚

新增独立服务测试，初查为空，准备 101 个不同支付订单号，捕获并核对排序后的 100+1 请求。第二批夹带首批编号应先红后绿，另测陌生号、null 行和 null 编号，断言失败原因及写入次数。合法两批应成功，空返回或子集应保留未命中号的 `PAYMENT_ONLY`。复跑原服务测试并核实与远端合并结果。本次仅静态审查，未执行 B、C。

严格匹配可能暴露库中编号与请求大小写不一致的问题。回滚时撤销消费者校验及对应新增测试，无需修改接口、配置或数据库。回滚会恢复跨批覆盖风险。
