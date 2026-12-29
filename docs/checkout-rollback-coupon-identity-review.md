# 收银台回滚后的券补偿归属

基于 `6011643` 本地静态审查。普通收银台的用券与补偿使用同一对券 ID 和订单号。现有 `OrderCheckoutTransactionTest` 的两处回滚测试只核对补偿行数，错券、错单或聚合字段写错仍可能通过。

## 从用券到落库

1. `OrderCheckoutImpl` 在有券、无 LegacyScope 且事务同步激活时，先注册回滚回调，再以请求的 `userCouponId` 和生成的 `order.orderNo` 调用 `couponClient.use`。用券失败抛异常时，方法内尝试释放积分并重抛。正常返回后外层标记回滚则不会进入该 catch。
2. 两条路径均由 `afterCompletion` 在 `STATUS_ROLLED_BACK` 时触发补偿。`CouponReleaseOutboxService.enqueue` 以 `REQUIRES_NEW` 独立提交，`OutboxServiceImpl` 序列化 `CouponReleaseMessage` 并写入 `message_outbox`。
3. 普通消费路径中，`CouponReleaseListener` 将载荷交给 `CouponServiceImpl.release`。`UserCouponMapper.releaseForOrder` 要求券 ID、已用状态和绑定订单号同时匹配。载荷错配会使目标券无法释放，聚合字段正确也无法弥补。

## 现有证据与建议

方法内失败用例还检查积分释放和独立连接，外层回滚用例检查会员调用次数。两者都检查订单、明细和创建消息回滚。入队失败用例验证告警和原异常，未产生可核对的补偿行。`LegacyCheckoutGapMySqlTest` 已覆盖类似的外层回滚，并用载荷模拟条件更新，但未核对聚合字段，也不能替代这两个用例的逐场景断言。

保留原断言，两处共用助手捕获唯一一次实际 `CouponUseRequest`。先独立核对券 ID 为夹具指定的 `901L`，订单号动态取得且非空白，防止用券和补偿同时传错券仍通过。事务结束后仅按 `topic='coupon-release'` 读取唯一行，断言 `aggregate_type='order'`、`aggregate_id` 等于用券订单号，解析 `payload_json` 逐项核对 `userCouponId` 和 `orderNo` 与用券请求一致。仅证明补偿入队，不证明投递或实际解券。
