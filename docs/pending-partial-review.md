# 支付迟到的部分退款补结算审查

A0 结论：两基线均缺少真实入口测试，A1 可行。会员模块中，`7fec00df` 的测试未调用 `settlePendingPartialRefund`，`3a638690` 仅在 `MemberOrderPaymentServiceTest` 第 93、134 行验证 mock 调用。两版 `RefundCompensationServiceImpl` 及其单测分别相同，可沿用 Mockito 注入真实实现。

- 用 InOrder 验证同一订单先 `lockOrder` 再 `partialRefundAmount`。累计为 null、零、负数时跳过全退查询。正额再查 `isFullyRefunded`。前三种及已全退均应与权益 mapper 和服务零交互。
- 正例取订单 O1、用户 7L、总额 100、累计退款 25、未全退、无预占。奖励积分 103、成长值 83，按比例向下取整得 25、20。已有成长流水 -6，应精确验证以下调用，且不退回消费积分。

```java
pointsService.reverseEarn(reward, "O1", 25, "ORDER:O1:EARN_REVERSED:25");
growthService.add(7L, -14, "ORDER_REFUND", "O1", "ORDER:O1:GROWTH_REVERSED:20", "退款扣回成长值");
```

积分传累计目标，成长值仅补扣差额，两项业务键均用累计目标。静态审查仅确认调用设计，Mockito 无法证明真实事务、锁或并发行为。
