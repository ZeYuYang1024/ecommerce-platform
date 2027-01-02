# 手工退款申请失败测试审查

**结论：可行。** PaymentServiceRefundValidationTest 仅测超额拦截。PaymentServiceImplTest 已测提交成功，授权与结果回查的失败用例未覆盖 PaymentServiceImpl.requestManualRefund 第 184–185 行。现有四个 Mockito 依赖足以隔离这两条分支，未注入 ledger 时跳过来源校验，本组不验证跨域归属。

## 用例与风险

refund 和 refundAfterShipment 各测两种回复，共四例。使用状态 1、合法分币金额、固定请求 ID 和首尾带空格的原因。均断言 BusinessException。

- 空回复应映射到 REFUND_REQUEST_UNAVAILABLE（50010007），核对枚举消息。
- 非 200 回复选用与不可用码不同的业务码及自定义消息，逐项核对原码、原文，避免把拒绝误判为可重试故障。

Mockito 未匹配时可能默认返回 null，单看异常会漏掉命令错误。每例验证一次 selectOne 和一次精确提交，核对订单号、请求 ID、去除首尾空格的原因、金额及发货标志（依次为 false、true）。验证后对两个 Mapper、OrderClient 和 OutboxService 执行 verifyNoMoreInteractions，排除重复提交和额外写入。

## 验收

离线 Maven 运行 PaymentServiceRefundValidationTest 与 PaymentServiceImplTest。临时副本分别改错空回复错误码、丢弃拒绝消息，每次仅引入一处变化，确认对应两入口均因目标断言失败。恢复后重跑两类全绿，确认生产代码无差异。
