# 库存预占事件发布静态审查

本地基线 `7fec00df` 是 `origin/master`（`5a4b7502`）的祖先，落后 620 个提交。两端的 `ecommerce-inventory` 模块及下述三个公共 DTO 无差异。当前发布器选型正确，缺口在预占分支的回归测试。

`InventoryMessageServiceImpl:62` 在逐项扣库存并标记事件已处理后，调用 `enqueue("inventory", orderNo, OrderInventoryMessage.RESERVED_TOPIC, message)`。服务测试已验证入队。`InventoryOutboxPublisher:48–51` 将 `order-stock-reserved` 解码为 `OrderInventoryMessage`，按原主题同步发送。原发布器测试仅使用 `order-paid`，即使预占分支误用 `OrderPaidMessage` 也无法发现。两类消息都有字符串字段 `orderNo`、`transactionId`、`idempotencyKey`，但支付消息没有 `items`，错选类型可能导致明细丢失或解码失败。

建议用真实 Jackson 解码固定 JSON，捕获发送参数，核对主题、类型、三个字符串及两条不同的 `OrderItemMessage` 明细（`Long skuId`、`Integer quantity`）。`SEND_OK` 只对原租约调用 `markSent`，发送未确认时只对原租约调用 `markFailed`，原因应为 `RocketMQ send unconfirmed: <状态>`。同批首条 JSON 非法时应跳过发送并仅标记该条失败，后条仍应发送并完成自己的租约。
