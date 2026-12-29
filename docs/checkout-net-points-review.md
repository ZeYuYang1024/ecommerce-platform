# 普通下单券后积分上限审查

基线 `9b8e662` 包含 `f78492d`，两者的 `OrderCheckoutImpl` 和 `OrderCheckoutBehaviorTest` 内容一致。普通下单走 `OrderCheckoutImpl.place`，按服务端 SKU 计价，验券后将余额传入 `calculatePointsDeduction`。该方法的形参虽名为 `originalTotal`，实际按券后余额判断，抵扣超过余额才在写单前抛出 `ORDER_FORBIDDEN`。

现有行为测试覆盖原价 50 元时折扣 −0.01、0、50、50.01 元，未启用积分。`OrderCheckoutPointsReservationTest` 的超额拒绝用例未用券。`OrderCheckoutTransactionTest` 已覆盖用券后 1900 积分抵清及调用顺序，但即使误传原价，等额成功仍会通过。缺口是抵扣低于原价却超过券后余额的拒绝路径。

可复用 `couponDiscountRequest` 和 `OrderCheckoutFixture`，开启积分并固定 1000 积分（100 分/元，抵 10 元）。两例均用 `verifyCouponAgainstServerTotal` 确认按 50 元验券。

- 折扣 40.01 元，余额 9.99 元。断言上述错误码，订单和明细均未插入，无积分预占、用券或 Outbox 事件。误传原价应使此例失败。
- 折扣 40 元，余额 10 元。模拟有效预占和用券成功，核对写入的原价、折扣、积分数、抵扣金额、比例及零应付，确认预占和用券各一次。将比较改为大于等于应使此例失败。

本次仅静态审查。模拟依赖可验证写入参数与调用，四服务联调及放量仍待验证。
