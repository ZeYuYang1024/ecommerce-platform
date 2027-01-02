# 04 手工退款提交失败审查

**结论（7fec00df）：设计可行，建议补齐提交失败回归。** 支付服务已对空回复及非 200 回复抛出异常。现有测试仍可能放过吞掉失败、返回正常 PaymentVO 的改动。复用 PaymentServiceImplTest 的 Mockito 夹具即可，无需数据库或生产改动。

## 覆盖缺口

- PaymentServiceImpl.requestManualRefund（167–185 行）先校验支付状态、来源和金额，再向订单服务提交。manualRefundRequestV1 覆盖发货前后成功请求的序列化，商家授权及部分退款成功用例也使用成功回复。precisionBeyondCentsIsRejectedBeforeRequestingAnOrderClaim 在调用订单前就退出。
- ManualRefundResultTests 的 FAILED、REJECTED 和回退处理属于结果查询。refundAfterSale 属于异步执行。两者均无法证明同步提交失败会传给调用方。remaining-options.md 中的退款状态持久化和历史兼容仍需单独评估。

## 建议断言

每种回复均走两个公开入口。复用状态 1、金额 6999.00 的支付记录。发货前调用 `refund`，金额为 null、标记为 false。发货后调用 `refundAfterShipment`，金额为 12.34、标记为 true。各例显式指定不同的 clientRequestId 和带首尾空格的原因。

| 订单提交返回值 | BusinessException.getErrorCode().getCode() | 异常 getMessage() |
| --- | --- | --- |
| 整个回复为 null | REFUND_REQUEST_UNAVAILABLE（50010007） | 订单服务暂不可用，请重试 |
| OrderClientFallback 实际返回值 | 503 | 订单服务暂不可用，请重试 |
| 模拟独立业务拒绝 Result.fail(409, "订单状态不允许退款") | 409 | 订单状态不允许退款 |

1. 降级例用 `new OrderClientFallback().create(new IllegalStateException())` 创建客户端，通过 Mockito 的 thenAnswer 将实际订单号和命令转给它的 requestManualRefund。按表中固定值检查异常。空回复与降级文案相同，必须区分错误码。Result.ok() 的 data 也可为空，不能按 data 判失败。
2. 每例用 assertThrows 捕获 BusinessException。校验原订单号和完整 ManualRefundCommand，包括原请求键、去空格后的原因、金额和发货标记。期望值取自调用前的固定输入。精确 verify 一次后再执行 verifyNoMoreInteractions(orderClient)，防止换键或换订单重试漏检。空回复例尤其要防止 Mockito 默认 null 掩盖参数错误。
3. 验证 paymentMapper.selectOne 一次，再用 verifyNoMoreInteractions(paymentMapper) 排除额外写入，使用 verifyNoInteractions(refundMapper, outboxService) 排除退款落库和事件入队。该夹具未配置 RefundLedger，只能证明服务对这些依赖的调用行为。

验收时，吞掉异常应使抛错断言失败，统一改成不可用错误应使降级和业务拒绝的码值断言失败。本次仅做静态审查，未执行变异或联网联调。
