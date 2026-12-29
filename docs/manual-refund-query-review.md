# 04 手工退款查询基线审查

**可行。** 只需扩展 PaymentServiceImplTest，使用 Mockito 替代 Outbox 和订单客户端，执行真实的 manualRefundResult 和 JSON 解析。支付读取本地结果，订单 AfterSaleService.manualRefundState 仍按拒绝记录、请求记录的顺序查订单 Outbox。此基线无法证明迁表后历史记录完整。

原测试第 96 行已精确桩设组合键及分页，但同一用例先查空页再查成功页。空页依赖 Mockito 默认返回 null，直接返回 UNKNOWN 也能通过。成功页只检查状态和退款号，无法发现多余的订单调用或错误的失败原因。

## 建议修正

拆分独立场景，每例核对一次 `queryMessages(new OutboxQuery("manual-refund", "order-refunded", null, "ORDER-1:original-id"), 1, 1)`。手工请求的 outcomeKey 取 manualRefundKey，保留原始请求号。用 ManualRefundResult 记录相等性一次核对三个字段。

| 数据来源 | status | refundNo | failureReason |
| --- | --- | --- | --- |
| 支付 publishRefundResult | SUCCESS | REF-1 | null |
| 支付 publishRefundFailure | FAILED | null | 支付状态不支持此次退款 |
| 空页，订单 200 且 data 为 REJECTED | REJECTED | null | 当前订单状态或剩余可退金额不支持此次退款 |
| 空页，订单 200 且 data 为 PENDING | PENDING | null | null |
| 空页，订单 200 且 data 分别为 UNKNOWN、未识别字符串、null | UNKNOWN | null | null |
| 空页，响应为 null 或非 200 携带 REJECTED | UNKNOWN | null | null |

本地命中时禁止调用订单客户端。按 OrderRefundedMessage 的 refundStatus、refundNo、failureReason 构造 JSON，保留成功样本省略原因，失败样本显式写入空退款号。订单侧 manual-refund-rejected.json 的载荷是拒绝文案，不能用作支付失败事件。

空页逐例验证仅调用一次 `manualRefundState("ORDER-1", "original-id")`，排除额外调用。非 200 携带有效状态可检出跳过响应码判断的错误。变异验证宜分别改动查询键、失败原因读取和响应码判断，在隔离副本确认对应测试失败后恢复并离线复跑全类。
