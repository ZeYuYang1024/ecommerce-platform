# 买家支付查询未命中审查（fa0d1931）

## 已有行为

`PaymentController` 的两个 GET 入口 `/api/v1/payment/{orderNo}` 和 `/api/v1/payment/orders/{orderNo}` 都将请求头 `X-User-Id` 与路径订单号交给 `PaymentServiceImpl.queryByOrderNoForUser`。查询参数 `userId` 不参与绑定。`requirePayment` 只调用一次 `PaymentMapper.selectOne`，条件为 `user_id = ? AND order_no = ?`。返回 null 即抛出 `PAYMENT_NOT_FOUND`，不再按订单号回查，外部无法据此区分订单不存在和归属不符。

`GlobalExceptionHandler` 捕获业务异常并返回 `Result.fail`，HTTP 200。平台 Jackson 将 Long 转为字符串，`code` 为 int，仍是数字。`Result` 的 `NON_NULL` 省略空的 `data`。完整响应为 `{"code":50010001,"message":"支付记录不存在"}`。

## 覆盖缺口与边界

- `PaymentUserQueryTest` 已验证命中和未命中的查询条件及绑定值，未覆盖 HTTP 响应。`PaymentControllerTest` 仅在 orders 路由模拟服务抛错，逐项检查状态、错误码和消息，未排除额外字段。
- `BuyerPaymentQueryHttpTest` 覆盖双路由五种成功状态，`PaymentIdentityHttpTest` 已覆盖缺失或非法身份头。
- 缺少双路由从有效身份头到未命中响应的联合断言。建议用与头值不同的查询参数 `userId`，接入真实控制器、服务、异常处理器和平台 Jackson，仅模拟 Mapper 返回 null。复用条件断言并排除其他 Mapper 调用，严格比对 HTTP 200 和完整 JSON。此测试只验证查询构造与响应契约，不验证数据库执行或网关对身份头的认证。
