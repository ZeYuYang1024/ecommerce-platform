# 普通下单验券金额精度审查

建议仅在 `OrderCheckoutImpl.verifyCoupon` 的范围判断中增加 `discount.stripTrailingZeros().scale() > 2`。命中即抛 `ORDER_FORBIDDEN`，通过则返回原值。无券分支、独立的 V2 报价、积分及退款逻辑保持不变。

- **正常响应兼容**。普通验券走 `CouponServiceImpl.verify`。FLAT 和 FULL_REDUCTION 取模板减免额，DISCOUNT 按适用金额乘以（1 − 折扣率）并用 HALF_UP 保留两位。三类均以订单总额或指定商户小计封顶。按分计价时，封顶也不会引入不足一分的尾数。
- **写入风险**。`docs/init.sql` 中模板减免额、门槛和订单原价、券抵扣、实付均为 DECIMAL(10,2)，折扣率为 DECIMAL(5,2)。迁移 `2026-11-29-order-coupon-checkout.sql` 同样规定券抵扣为两位。当前范围校验放行后，订单直接保存折扣，并以原价减券再减积分计算实付。原价 50.00、无积分时，折扣 1.005 与实付 48.995 若分别四舍五入，会合计 50.01。
- **覆盖缺口**。`OrderCheckoutBehaviorTest` 已测异常响应、越界 −0.01 和 50.01，以及零抵扣和全额抵扣核销。建议补测范围内 0.001 和 1.005，复用写前拒绝断言，确保不插订单及明细、不核销、不预占积分、不写 outbox。另测 1.2300 正常核销、实付 48.77，防止直接按原始 scale 误拒。
