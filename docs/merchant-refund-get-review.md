# 商家退款结果 GET 审查（A）

基线 `7fec00d` 的 `MerchantPaymentController` 正确将必填的 `X-Merchant-Id`（Long）和两个路径值传给 `manualRefundResultByMerchant(merchantId, orderNo, requestId)`。商家控制器测试仅覆盖列表、退款 POST 和金额校验。`76668f4` 的 `AdminRefundHttpTest` 只验证管理员入口，无法发现商家 GET 误调两参数 `manualRefundResult` 的回归。

`PaymentServiceImplTest` 已验证先检查整单归属，拒绝时不查 Outbox，通过后才查结果。归属响应为空、业务码非 200 或数据非 true 时，服务抛出 `BusinessException(PAYMENT_NOT_FOUND)`。`GlobalExceptionHandler` 返回 HTTP 200、业务码 50010001、消息“支付记录不存在”，响应省略 `data`。退款状态 `FAILED` 仍是查询成功，业务码为 200。

建议为 `GET /api/v1/admin/merchant/payment/{orderNo}/refund-requests/{requestId}` 补独立 MockMvc 测试，变换商家头和路径值，逐项验证三参数调用且未调用管理员方法，检查成功与失败的 `status`、`refundNo`、`failureReason` 及空值，并验证越权响应无退款数据。

缺头和非数字头均在参数绑定阶段被拒绝。缺头异常按 `ErrorResponse` 返回 400，类型转换异常可能落入通用 500 分支。两者应验证请求被拒绝且服务零调用，避免将 500 固化为接口约定。

## 商家退款结果 GET 读取隔离审查（A）

两基线的 `manualRefundResultByMerchant` 均先校验整单归属，再读取退款结果。建议按计划 B 补齐从 HTTP 入口到真实服务的回归测试。

- 本地 `7fec00df` 的 `PaymentServiceImplTest` 直接调用服务，覆盖拒绝及放行路径，未经过商家 GET 入口。
- `origin/master`（`154105c9`）新增的 `MerchantPaymentControllerTest` GET 用例和 `MerchantRefundResultHttpTest` 均模拟支付服务。跨商家异常由测试预设，无法证明真实服务会阻断读取。`MerchantRefundOwnershipHttpTest` 已串联 MockMvc、控制器、全局异常处理和真实 `PaymentServiceImpl`，但只覆盖 POST。

保留 POST，在后一测试类中复用模拟下游和四组归属数据。

1. 归属为 false、响应为空、非 200 但数据为 true、数据为空时，仅调用一次 `merchantOwnsEntireOrder(merchantId, orderNo)`，其余下游零交互。断言 HTTP 200、业务码 50010001、消息“支付记录不存在”，且无 `data` 字段。
2. 归属为 200 且数据为 true 时，按序验证归属查询、Outbox 查询（`OutboxQuery("manual-refund", "order-refunded", null, orderNo + ":" + requestId)`，第 1 页、每页 1 条）、空页后调用 `manualRefundState(orderNo, requestId)`。断言 HTTP 200、业务码 200、`data.status` 为 `PENDING`。

## 本地离线验证（B、C）

在临时副本执行以下命令，三轮均使用相同测试集。

```sh
mvn -o -pl ecommerce-payment -am test -Dtest=MerchantRefundOwnershipHttpTest,MerchantRefundResultHttpTest,MerchantPaymentControllerTest -Dsurefire.failIfNoSpecifiedTests=false
```

- 初测 23 例全部通过。归属测试包含原有 6 例 POST 和新增 5 例 GET，另两个测试类分别为 5 例和 7 例。
- 仅在临时副本移除 `manualRefundResultByMerchant` 中的 `requireMerchantOrder(merchantId, orderNo)` 后，23 例中新增的 5 例全部失败，原有 18 例通过。四组拒绝用例均报告 `Status expected:<200> but was:<500>`，放行用例按序验证时报告 `Wanted but not invoked`，缺少 `merchantOwnsEntireOrder(2002L, "ORD002")` 调用。
- 还原临时副本后，23 例全部通过，无错误或跳过。仓库生产代码未改动，未访问生产环境。
