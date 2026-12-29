# 08 验券失败响应复核（655a55f）

建议采纳双端共享样本方案。异常 200 兜底已在审查基线 `655a55f` 生效。本轮检查远端非 200 业务码能否保留。

店铺券通过可用性检查后，若订单小计表缺少模板所属店铺，`CouponServiceImpl.verify` 抛出 `COUPON_MERCHANT_NOT_IN_ORDER`。小计为负或超过订单总额也触发同一码。真实异常经 `GlobalExceptionHandler` 返回 HTTP 200，响应体为 `{"code":70010011,"message":"订单没有该店铺的商品","data":null}`。`OrderCheckoutImpl.verifyCoupon` 将该响应交给 `remoteBusinessException`，保留远端码和消息。

`CouponServiceImplTest` 已检查异常枚举，`CouponVerifyProviderTest` 和 `CouponVerifyConsumerTest` 仅覆盖请求与成功响应。建议在券端保存唯一静态 v1 失败样本，双端沿用平台 Jackson。

- 券端用合法请求调用 `POST /api/v1/internal/coupons/verify`，仅让验券服务桩抛上述业务异常。MockMvc 接入真实 `InternalCouponController` 和全局处理器，断言 HTTP 200 并逐字段比对样本，包括显式存在的 null 字段。
- 订单端让内存 Feign 返回 HTTP 200 和同一文件的原始字节，调用 `CouponClient.verify`，独立断言上述业务码、中文消息和空数据。该测试只验证传输与解码，不覆盖下单流程。

本轮不验证真实网络通信。
