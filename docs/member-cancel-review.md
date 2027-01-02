# 会员取消积分释放审查（A0）

本地 `7fec00df` 与 `origin/master@379ebfd0` 的 `MemberOrderPaymentService` 源码相同。两端的 `MemberLedgerTest.lifecycle` 涉及取消和释放结果，未单独验证真实 `cancel` 的调用顺序和释放参数。远端 `MemberOrderPaymentServiceTest` 只调用 `confirmPayment`，`OrderCancelledConsumerTest` 和 `OrphanPointsReservationJobTest` 均模拟支付服务，无法发现服务内部误释放。

建议独立新增 `MemberOrderCancellationTest`，避开远端同名支付测试，回退时可单独删除。用六个 Mockito 模拟依赖构造真实服务，按需用 `ReflectionTestUtils` 注入 `gate`。

- 用 `InOrder` 验证 `check → lockOrder(orderNo) → selectOne`。拒绝时断言同一异常且六个依赖零交互，缺省门禁也应走通释放。捕获查询条件，初始化 PointsReservation 表元数据后核对 order_no 等值条件及绑定值，避免仅用 any() 漏掉错单。
- 无记录、CONFIRMED、RELEASED 均不释放。RESERVED 仅释放一次，使用不同的预占号和订单号，逐项核对预占号、`ORDER_CANCELLED`、`ORDER:<订单号>:RELEASE`。释放失败应抛出原异常实例。
- 各分支排除额外调用，包括确认、积分及成长值奖励、退款结算。模拟依赖只能验证服务行为，无法证明事务回滚、数据库锁效果或实际幂等性。
