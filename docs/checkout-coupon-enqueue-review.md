# 默认收银台券补偿入队失败审查

仅修改 `OrderCheckoutTransactionTest.couponCompensationFailureKeepsOriginalBusinessError` 即可验证告警。默认路径先写 `order-created`，再于用券前注册事务同步。用券失败触发回滚，`afterCompletion` 在 `STATUS_ROLLED_BACK` 时调用 `CouponReleaseOutboxService.enqueue`，以 `REQUIRES_NEW` 尝试写入 `coupon-release`。入队异常由 `OrderCheckoutImpl.enqueueCouponReleaseQuietly` 捕获并记录 WARN，调用方仍收到原业务错误。

`OrderMySqlFixture.Trace` 的线程本地 hook 在执行前传入映射名和带占位符的 SQL。现有 `writes=2` 已排除跳过第二次插入尝试，但看不到绑定的 topic。若其他写入占据第二次，或告警被删除，原错误与零记录断言仍可能通过。

建议保留两次尝试计数、原错误及回滚断言，单独计数用券失败后执行前的注入，要求恰一次。从实际用券请求取得券 ID 和非空订单号，用 ListAppender 核对该类的入队失败 WARN 恰一次、完整业务字段及异常链中的注入原因。在 finally 中移除 hook、解绑并停止监听。这样可关联故障与补偿路径，无法直接验证 SQL 参数或后续投递。隔离 MySQL 运行及屏蔽告警的反向验证由计划 C 执行。
