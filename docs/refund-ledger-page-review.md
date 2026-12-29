# 退款事实分页离线审查

实际交付基线为 `7fec00d`，远端静态审查快照为 `2908c76`。两个版本的 `RefundLedger.java` 和 `CheckoutV2.java` 均无差异。建议采纳计划，仅补离线回归。静态核查未发现分页实现需要修改。

## 覆盖缺口

`CheckoutRefundControllerTest` 模拟了账本返回值。已有 `RefundLedgerSourceTest`、`RefundLedgerAttemptTest`、`RefundLedgerFullRefundTest` 分别检查来源、尝试和全额事实查询。`RefundLedgerMySqlTest.partialThenFullAndMultipleLinks` 先翻页，再追加关联并用 100 条上限重查，未验证多关联退款恰在页尾且后面还有退款时的行为。

## 建议用例

- 调用真实 `RefundLedger.page`，由 JdbcTemplate 替身执行传入的 ResultSetExtractor。核对参数依次为游标、可选订单号、limit + 1。替身不能验证 SQL 过滤与排序，保留 MySQL 用例。
- 内层按每笔成功退款的最新关联 ID 分页，外层按该 ID、关联 ID 升序展开。全局取两笔，构造 A 单部分退款 3、同单再退 14 达到实付 17、B 单另一笔退款。三组使用不连续且超过 32 位的 ID。第二组按 MANUAL、COMPENSATION、AFTER_SALE 展开，三行共享同一页 ID 和事实字段。后续退款换单，避免同单全额后继续退款。
- 核对手工请求键与手工退款键一致，售后键 `9:2` 对应售后 ID 9、尝试 2，尝试值 0 映射为空。逐项检查支付、退款、订单、用户、金额与累计额、类型、成功状态、毫秒时间和事实原文。
- 首页应收齐第二组，游标为第二组 ID 的十进制字符串。用该游标续查只返回 B 单，无重复关联。限定 A 单时恰满两笔仍须收齐关联且无游标，空页也无游标。建议在隔离副本中将关联循环改成只读首行，确认断言能检出截断。
