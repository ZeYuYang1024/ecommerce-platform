# 全额退款非空末页审查

## 缺口

`RefundLedger.page` 按每笔退款最新的成功关联 ID 翻页，取大于游标的至多 limit + 1 组，再按关联 ID 展开。读完一组后即使结果集已耗尽，仍会把该组加入 items。只有还有下一组时才返回最后已收录的 ID。消费者应先处理本页，再根据 nextCursor 停止。

`RefundLedgerPageTest.exactlyFullOrderPageHasNoCursorDespiteExtraLinks` 已覆盖恰满且含 FULL 的非空末页。支付 `CheckoutRefundControllerTest`、订单 `CheckoutRefundConsumerTest` 和会员 `CheckoutPaymentsContractTest` 共享的两个样本只覆盖 PARTIAL 加游标 "23" 和空数组加 null。大游标测试也复用空末页。三端尚未共同验证 FULL 明细与 null 游标同时传输，无法排除解码后丢失末页明细的风险。

## 可达数据

`PaymentServiceImpl.publishRefundResult` 和 `compensate` 生成成功事件，`RefundLedger.record` 保留首笔成功事实及原始事件 JSON 字符串，重放可追加关联。按 `CheckoutV2.RefundEvidence`，FULL 要求累计等于实付，本次可小于累计。例如先退 3.00 再退 14.00，实付和累计均为 17.00。建议新样本选一次退清的独立订单，三项均为 100.00，状态 SUCCESS。

根据 `AfterSaleService`、`AfterSaleRefundRequest.outcomeKey()` 和账本读映射，以下为单条关联示例。读取时尝试次数 0 或 SQL NULL 均映射为 null。

| origin | requestKey | afterSaleId | manualRefundKey | refundAttempt |
|---|---|---|---|---|
| COMPENSATION | 订单号 | null | null | null |
| MANUAL | 人工退款键 | null | 同一人工退款键 | null |
| AFTER_SALE | "41:2" | "41" | null | 2 |

建议选 COMPENSATION。旧样本的 V2 和同时非空的售后、人工标识不符合上述写入路径，保留旧用例，避免照搬。

## 验收建议

1. 支付新增 `src/test/resources/contracts/checkout-refund-full-terminal-v1.json`。三端全局请求只传 cursor=23、limit=100，省略 orderNo，沿用各自凭证。支付独立构造单条证据，核对 `ledger.page(null, 23L, 100)`，用 `assertSharedPage` 比较实际 MVC 输出的 code 和完整 data，确保 nextCursor 显式为 null。
2. 订单、会员各用现有 fetch 和真实客户端读取样本，独立断言唯一明细的支付号、退款号、订单号、用户、三项金额、类型、状态、时间、完整关联及 originalMessage，并断言游标为空。期望值独立于样本解析结果。
3. 离线运行三端目标测试，单独调低样本 refundAmount，保持 FULL 累计约束有效，确认三端均因金额不符失败。恢复原文件后复测，保留旧用例。仅变更样本、测试及本文档，无需生产改动或外部数据库。
