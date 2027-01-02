# 支付前订单快照身份一致性审查

本审查基于远端快照 `origin/master@92feef2a`。文档提交以 `7fec00df` 为父提交，未包含远端同步变更。静态审查通过，建议按设计统一两条路径的身份校验。普通路径目前可把其他订单的快照 ID 与请求订单号、调用人写入同一笔支付，并按请求订单号发布 `order-paid`。即使金额相同、状态可支付，也应在事务前拒绝身份不符的快照。

## 供应方与历史兼容

- `OrderInternalController.internalGetByOrderNo` 将路径订单号和查询参数 `userId` 传给 `OrderInternalApiImpl.paymentSnapshot`。查询同时限定订单号与买家，未命中返回业务码 404。命中时 `orderSnapshot` 从同一条 Order 读取 id、orderNo、userId，直接写入 OrderInternalVO。
- 投影抽取前的 `3b9fdc9c^` 中，`OrderController.internalGetByOrderNo` 已按双字段查询。`toInternalVO(order, false)` 在判断是否装载明细前就写入三个字段。`7fec00df` 至本基线的 OrderInternalApiImpl 无差异。
- 订单端 `order-phase1/http/payment-projection.json` 含订单号及字符串买家 ID “55”。支付端 `PaymentSnapshotConsumerTest` 验证 Feign 解码后订单号匹配、买家为 55L，另一买家得到业务码 404。已核对版本无需新增协议字段或迁移。未检查线上数据，缺字段的历史响应将被拒绝。

## 校验位置与来源

保留 `PaymentServiceImpl.pay` 的来源核验、已支付检查、订单查询及响应检查顺序。账本未注入或未启用时 source 为空。启用时 `RefundLedger.verify` 校验凭据、来源响应、订单号及非空调用人的归属，V2 要求 COMMIT，非 V2 要求 CREATED。保留该调用和原异常语义，非空来源也要继续保证来源订单号与快照一致。

在业务码 200、data 和 id 均有效后，所有路径都要求快照订单号非空白且精确等于请求订单号，买家 ID 非 null 且按值等于调用人。避免两个 null 被判相等。失败统一抛 `PAYMENT_NOT_FOUND`，随后才允许检查状态、有效期、金额并进入支付事务。可选的 `PayRequest.orderId` 不参与比对，支付订单 ID 仍取自快照。此校验无法独立识别仅 ID 错误而双字段均匹配的响应。

## 单测验收

1. `PaymentServiceImplTest.PayTests` 已有两路径成功及失败业务码对照，错号、错人仅覆盖 V2。用 `preparePayment(false/true, ...)` 和 `payableOrder()` 构造业务码 200、有 ID、待支付、未过期且金额一致的响应。每次只改一个字段，两路径分别覆盖错号、错人、缺号、缺人。复用 `assertRejected` 核对精确错误码、查询实参、未启动事务、未插入支付、未调用 Outbox。旧实现预期仅普通路径新增的四个拒绝场景暴露缺口。
2. 公共 `buildOrder` 漏填 userId，应默认补 1L，缺人用例单独置空。否则 Outbox 故障、重复键和其他完整性异常用例无法到达写入分支。金额和状态用例只断言 BusinessException，可能误通过，建议分别锁定 `REFUND_AMOUNT_INVALID` 和 `PAYMENT_NOT_PAID`。
3. `RefundLedgerMySqlTest.captureAndManualFullBeforeOrderAcceptsPayment` 已设置订单号 C 与买家 701L，夹具无需改动。本审查仅阅读源码及样本，未运行数据库测试或支付流程。
