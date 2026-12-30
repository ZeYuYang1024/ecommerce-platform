# 商家退款结果 GET 读取隔离审查（A）

两基线的 `manualRefundResultByMerchant` 均先校验整单归属，再读取退款结果。建议按计划 B 补齐从 HTTP 入口到真实服务的回归测试。

- 本地 `7fec00df` 的 `PaymentServiceImplTest` 直接调用服务，覆盖拒绝及放行路径，未经过商家 GET 入口。
- `origin/master`（`154105c9`）新增的 `MerchantPaymentControllerTest` GET 用例和 `MerchantRefundResultHttpTest` 均模拟支付服务。跨商家异常由测试预设，无法证明真实服务会阻断读取。`MerchantRefundOwnershipHttpTest` 已串联 MockMvc、控制器、全局异常处理和真实 `PaymentServiceImpl`，但只覆盖 POST。

保留 POST，在后一测试类中复用模拟下游和四组归属数据。

1. 归属为 false、响应为空、非 200 但数据为 true、数据为空时，仅调用一次 `merchantOwnsEntireOrder(merchantId, orderNo)`，其余下游零交互。断言 HTTP 200、业务码 50010001、消息“支付记录不存在”，且无 `data` 字段。
2. 归属为 200 且数据为 true 时，按序验证归属查询、Outbox 查询（`OutboxQuery("manual-refund", "order-refunded", null, orderNo + ":" + requestId)`，第 1 页、每页 1 条）、空页后调用 `manualRefundState(orderNo, requestId)`。断言 HTTP 200、业务码 200、`data.status` 为 `PENDING`。
