# 出库发货监听测试审查

**结论**　建议按 B/C 补充 Mockito 单测。对比任务基线 `7fec00df` 与本地 `origin/master`（`95a409fe`），物流主代码及收发 DTO 一致。两版仅仓库发布测试和公共 JSON 契约测试引用 OutboundShipped，后者基线的物流 Outbox 发布测试也未直接调用监听器。

## 优先验证

- 反射核对 `outbound-shipped`、`${spring.application.name}-consumer` 和 `onMessage` 的 `@Transactional`。直接调用真实方法，模拟 Mapper 与 Outbox。
- 同一消息投递两次，按 shippingId 先后返回独立的 PENDING、DISPATCHED 记录，确认两次查询、一次更新、一次入队。用 InOrder 核对顺序，在 updateById 的 Answer 内断言状态已变为 DISPATCHED 且 shippedAt 非空，避免事后读取可变对象掩盖赋值过晚。
- shippingId 为 null 或 0 时两个依赖均无交互。缺记录或更新返回 0 时断言 IllegalStateException 且无入队，非待发或空状态只读。入队失败用 assertSame 验证原异常外抛。

## 消息断言

精确核对 enqueue 的前三参 `shipping / shippingNo / shipping-dispatched`。让入站订单号、订单 ID 与物流记录不同，验证 shippingId、orderId、orderNo、trackingNo、shippingStatus、merchantId 均取自更新后的记录。当前未赋值 userId，预期为 null。wholeOrder 仅 true 映射为 true，覆盖 false 和 null。事务号仅在 null 时回退为 `outbound-shipped-{物流记录ID}`，空串原样透传。幂等键为 `shipping-dispatched:{shippingNo}`，occurredAt 非空。

建议隔离副本分别移除重复投递保护和更新行数检查，确认对应测试失败。以上仅验证串行调用与异常传播，无法证明真实事务回滚或并发幂等。
