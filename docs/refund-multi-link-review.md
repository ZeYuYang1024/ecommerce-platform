# A0 退款多关联 HTTP 契约审查

`RefundLedgerMySqlTest.partialThenFullAndMultipleLinks` 证明该场景可达。订单 A（payA，userId 为字符串 "701"）实付 17，超额 18 失败不入页，手工退款 3、4、10 后累计 17。补偿及售后复用第三笔退款号，补偿重试不增加关联。建议在追加关联后沿用前两笔后的游标，limit=2，末页仅一项 FULL/SUCCESS，paidAmount、refundAmount、cumulativeRefundAmount 分别为数字 17、10、17，nextCursor 显式为 null。

`PaymentServiceImpl` 和 `AfterSaleRefundRequest.outcomeKey()` 决定请求键。`RefundLedger.page` 按最新关联 ID 分页，按 page.id 合并同笔事实，按 link.id 升序返回全部关联。HTTP 样本应逐项保留五个字段。

| origin | requestKey | afterSaleId | manualRefundKey | refundAttempt |
|---|---|---|---|---|
| "MANUAL" | "A:third" | null | "A:third" | null |
| "COMPENSATION" | "A" | null | null | null |
| "AFTER_SALE" | "9:2" | "9" | null | 2 |

`RefundLedger.record` 保留该退款号首次成功的证据。originalMessage 应为第三笔手工事件的 JSON 字符串，保留 manualRefundKey 和原始 refundAttempt 数字 0（分页关联才转为 null），幂等键为 `payment-refund:A:<refundNo>`。固定示例退款号与时间，外层 occurredAt 使用 Instant 表示首次事件时间。

旧 MySQL 测试在追加前检查末页，追加后查整页核对来源顺序和原文。三端旧 HTTP 样本每笔至多一条关联，首景 V2 混填手工键和售后 ID，不能作为本场景模板。建议支付端独立构造并严格比较完整 JSON，订单和会员用真实客户端解码同一文件，独立断言单项末页、金额、原文及有序列表全值，确保漏掉中间补偿也会失败。
