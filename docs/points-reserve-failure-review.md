# 积分预占失败响应审查

建议采纳。基于 `664d83c` 静态核查，`MemberInternalController.reserve` 直接调用预占服务，或经 `CheckoutDriver.reserve` 和 `MemberLedger.legacy` 校验后进入同一服务。`PointsReservationServiceImpl.reserve` 在会员档案缺失、可用积分为空或不足时抛出 `BusinessException(MemberErrorCode.POINTS_INSUFFICIENT)`，业务码为 `10020010`。同文案的 `INSUFFICIENT_POINTS`（`10020002`）不适用于此分支。

公共 `GlobalExceptionHandler.handleBusinessException` 返回 `Result.fail(e.getErrorCode())`，默认 HTTP 200，响应体为 `{"code":10020010,"message":"积分不足"}`。`Result` 的 `NON_NULL` 会省略 data，解码后 `getData()` 为 null。

`PointsReserveConsumerTest` 只解码成功响应。`OrderCheckoutPointsReservationTest` 直接模拟已构造的失败 Result，绕过了 Feign 解码。建议保留成功用例，用内存客户端返回上述 HTTP 200 响应，经真实 `MemberClient.reservePoints` 和平台 JsonMapper 按方法泛型解码，断言结果非空、业务码和中文消息完全匹配、data 为空。这样能核对 `OrderCheckoutImpl.remoteBusinessException` 所依赖的字段。空 data 本身无法证明泛型载荷类型，仍需成功用例覆盖。
