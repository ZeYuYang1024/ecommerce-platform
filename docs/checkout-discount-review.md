# 普通下单验券边界审查（ed625eb）

建议在 OrderCheckoutBehaviorTest 补四个金额断言，无需改生产代码。验券双端契约覆盖成功报文，现有普通下单用例验证原价 100 元抵扣 20 元。事务回调夹具已用零折扣走通用券，但未核对金额。未找到等额抵扣或上下越界的专项下单断言。

OrderController 调用 OrderCheckoutImpl.place。新单按服务端 SKU 单价乘数量汇总原价 T，传给 verifyCoupon。CouponServiceImpl 按适用金额封顶，订单端仍独立检查闭区间 [0, T]。可直接模拟验券成功且 valid=true 的响应，绕开上游封顶，验证本地保护。

使用非空券 ID、新幂等键、低于服务端价格的请求报价，每例核对 couponClient.verify 调用一次且原价为 T。

- 折扣为 -0.01 或 T + 0.01 时，断言 BusinessException 的错误码为 ORDER_FORBIDDEN。订单和明细均未插入，未入队 order-created、预占积分或用券。允许前置查询，拒绝用例无需预设插入成功。
- 不使用积分时，折扣为 0 或 T 均合法。核对原价、折扣及分别为 T 和 0 的应付金额。两例均应以该券 ID 和新订单号调用 use 一次。

本地模拟直接返回验券对象，并通过模拟的 Mapper 检查写入调用，因此无法证明客户端能正确解码真实远程响应，也无法证明数据库事务能在失败时回滚。
