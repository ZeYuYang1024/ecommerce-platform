# 普通下单积分预占状态审查

静态审查基线 `7fec00d`。建议在 `OrderCheckoutImpl.reservePointsIfNeeded` 的 data 非空检查之后，用 `!"RESERVED".equals(response.getData().getStatus())` 拒绝异常成功响应。当前代码只检查响应、业务码、data、积分数与预占号。若返回相同积分数和有效格式的预占号，即使状态是 RELEASED，订单仍会绑定该号并继续用券。

## 兼容性

`MemberInternalController.reserve` 直接调用积分预占服务，或经 `CheckoutDriver.reserve` 校验后进入 `MemberLedger.legacy`。两条成功路径均调用 `PointsReservationServiceImpl.reserve`。新记录写入 RESERVED，幂等重放要求状态精确匹配 RESERVED 且未过期（若有过期时间），响应直接复制记录状态。确认写入 CONSUMED，释放写入 RELEASED。CONFIRMED 在这里属于未知值。

`MemberClient.reservePoints` 返回的 DTO 已有 status，共享成功样本和普通下单成功桩均使用 RESERVED。严格比较兼容本仓库当前生产者。旧版本或代理若漏传、改变大小写或添加空白，将导致积分下单失败，发布前需核对实际响应。未使用积分或抵扣为零的路径提前返回。状态仅代表响应时的快照，无法排除随后过期或并发释放。

## 事务和补偿

`place` 已写订单、明细和库存事件，可能也已验券。畸形 200 应沿用现有异常分支，传 null 给 `remoteBusinessException`，使用 ORDER_FORBIDDEN 和 `points reservation failed`。异常在返回预占号前抛出，跳过绑定及用券。经 Spring 事务代理调用时，运行时异常向外传播，触发本地事务回滚。

普通路径的 catch 从订单读取预占号，此时尚未赋值，释放助手会直接返回。不要用异常响应里的号码释放，无法确认其归属或是否仍可释放。存在 LegacyScope 时此处跳过直接补偿，应保留外层处理。会员端可能已提交真实预占而响应损坏，本地回滚无法退回远程积分。新预占设置一小时有效期，不能据此断言自动退款成功，需按订单号和幂等键核对残留预占。

## 测试缺口

`OrderCheckoutBehaviorTest.shouldRejectInvalidPointsReservation` 的八种异常未单独改变状态。建议固定 200、PR1 和匹配积分数，分别传 null、空串、纯空白、RELEASED、CONSUMED、CONFIRMED、未知值、reserved 和带空格的 RESERVED。验证预占一次、抛出业务异常、未绑定、未用券、未直接释放，以精确 RESERVED 验证正常绑定及用券。Mockito 交互断言无法证明数据库回滚或远程积分恢复。本次仅审查，未改运行时代码和测试。
