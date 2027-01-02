# 退款证据金额复核（修订 D）

只读核对 `origin/master`（`c9386c9f`）后确认，现有鉴权和分页测试可保留。仅需增强 `CheckoutRefundControllerTest.returnsEvidenceAndAdvancingStringCursor`，其四组参数已覆盖订单、会员两方的普通和大整数游标。

现有用例核对退款号、订单号、关联请求键和字符串游标，但未核对三项金额的值和 JSON 类型。当次与累计退款均为 1，即使互换也无法识别。

建议按 `CheckoutV2.RefundEvidence` 的构造顺序使用实付 10.75、当次 1.25、累计 3.50，满足当次 ≤ 累计 < 实付。对 `paidAmount`、`refundAmount`、`cumulativeRefundAmount` 分别断言数字类型和对应值，并补验 `paymentNo`、`userId`、`refundType`、`refundStatus` 和 `associations[0].afterSaleId`。后续可在临时副本中交换响应的当次和累计金额，验证四组均失败，恢复后复跑全类。
