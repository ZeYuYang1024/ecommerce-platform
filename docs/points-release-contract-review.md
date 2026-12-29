# 默认收银台积分释放契约审查

**结论：建议补双端请求测试。** 两端 POST 映射及三个字符串字段一致，现有测试未覆盖 Feign 编码与 MVC 绑定。可沿用购物车测试的本地截获方式，无需修改运行时代码。

`OrderCheckoutImpl` 在方法内捕获运行时异常且无活动 `LegacyScope` 时调用 `releaseReservedPointsQuietly`。预留号为空白或 null 时跳过，调用异常只记警告，返回值未检查，补偿失败可能留下未释放的预留。`OrderCheckoutTransactionTest` 已核对模拟客户端参数和原异常传播，另测了方法返回后外层回滚不会触发该释放。`PointsReservationServiceImplTest` 直接调用服务。保留这些测试，无需重复模拟事务或账本。

1. 会员测试资源保存唯一 v1 JSON。订单侧独立构造参数，以真实 `MemberClient` 和本地 Feign Client 核对 `POST /api/v1/internal/member/points/reservations/{reservationNo}/release` 及完整 JSON 树。正常样本路径与正文预留号一致，订单号与预留号不同，固定 `reason=ORDER_CREATE_FAILED` 和 `idempotencyKey=release:<订单号>:ORDER_CREATE_FAILED`。
2. MockMvc 将原文交给未注入 CheckoutDriver 的 `MemberInternalController.release`，断言 HTTP 200、业务码 200 和服务仅调用一次，按独立期望核对三个字段。另仅改变路径预留号，验证路径覆盖正文且其余字段不变。覆盖行为会掩盖正文缺失预留号，因此订单侧必须比较完整正文。注入驱动时控制器会抛出 Denied，超出本次范围。

本次仅静态审查。后续可临时错拼样本的 `idempotencyKey`，确认双端均失败并还原复测。该方案不验证部署编码器、网络或真实账本。
