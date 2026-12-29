# 收银台积分释放补偿审查

结论：方案可行。订单侧 `MemberClient.releasePoints` 返回 `Result<Void>`，会员侧 `MemberInternalController.release` 成功返回 `Result.ok()`。公共 `Result` 的成功码为 200，成功时 data 为空，不能据此判失败。

`OrderCheckoutImpl` 在创建订单捕获运行时异常且无 LegacyScope 时尝试释放积分，预留号为空白或 null 时跳过。当前只记录调用异常，忽略返回值。建议在原 try 内检查返回值，null 或业务码非 200 时仅 WARN 一次，保留 reservationNo、orderNo、reason，附业务码或 null 标识，不输出响应正文或 message。

验收覆盖失败码、null、200 和抛异常，确认有预留号时只调用一次、成功静默、异常沿用原日志、原下单异常照常抛出。用券场景应验证事务同步已启用且回滚后仍入队释放券。日志只能提示释放结果未确认，不保证积分解冻，本次不增加重试。
