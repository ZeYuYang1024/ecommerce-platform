# 券释放消息发布契约审查

## 从补偿到发送

下单失败时，`OrderCheckoutImpl.enqueueCouponReleaseQuietly` 调用 `CouponReleaseOutboxService.enqueue`，以 `REQUIRES_NEW` 独立提交，入库异常只记日志。`OrderLifecycleImpl` 也会写入同一主题。`OutboxServiceImpl` 将 DTO 序列化到 `message_outbox.payload_json`。

`OrderOutboxPublisher.publishPending` 领取租约后，按 `coupon-release` 选择 `CouponReleaseMessage`，反序列化再调用 `syncSend`。若分支遗漏，会落入默认的 `OrderInventoryMessage`，可能解析失败或丢失券 ID。即使 MQ 确认，也无法据此推断解券成功。

## 覆盖缺口

`OrderCheckoutTransactionTest` 检查补偿落库。`OrderBaselineMySqlTest` 还用真实转换器和模拟 producer 比对 wire JSON，但按主题存入 Map 会覆盖重复发送，且只返回 `SEND_OK`。`OrderOutboxPublisherTest` 已测库存消息未确认及推荐消息路由，尚未独立验证券消息传给模板的 Java 类型、发送次数和租约回写。

## 建议在 OrderOutboxPublisherTest 补齐

1. 用单行模拟批次和已领取的租约，复用 `runPublisher()` 的真实发布器与 JsonMapper。主题写死为 `coupon-release`，按历史入库格式直接提供 `{"userCouponId":"901","orderNo":"ORD-C7"}`。避免用当前常量和 DTO 回生成输入，防止改名后测试同步漂移。
2. 每种回执都捕获 `syncSend(String, Object)` 实参，断言目标为上述字面值、运行时类型恰为 `CouponReleaseMessage`，分别校验 `userCouponId == 901L` 和订单号等于 `ORD-C7`。用 `verifyNoMoreInteractions` 排除模板额外调用。仅断言失败可能让解析异常或桩未命中返回 null 的情况误通过。
3. `SEND_OK` 仅调用一次 `markSent(same(lease))`。复用 `unconfirmedResults()` 覆盖空结果、空状态及三种非成功状态，仅调用一次 `markFailed`，核对原租约和完整未确认原因。两路都排除其他租约或相反的终态调用。
4. 离线运行全类，确认无跳过。临时把券分支映射到库存 DTO，确认新增发送断言失败，恢复后复测。此验证仅到模板调用与租约回写，不覆盖真实 MQ 或消费者。
