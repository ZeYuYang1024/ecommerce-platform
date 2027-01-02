# 收银台用券冲突响应审查

**结论：可离线补齐双端契约测试。** 静态核对本地 `7fec00df` 和 `origin/master`（`01ec4959`），两处普通用券冲突路径及测试缺口一致。

`POST /api/v1/internal/coupons/use` 在未配置 legacy 时调用 `CouponServiceImpl.use`。券已被另一订单使用会抛出 `COUPON_ALREADY_USED`。条件更新未命中且重查未确认同单已用时也抛此异常。同单已用则幂等成功。`GlobalExceptionHandler` 返回 HTTP 200，`Result` 省略空字段，完整响应为 `{"code":70010006,"message":"优惠券已使用"}`。订单端 `OrderCheckoutImpl` 在用券结果为空或业务码非 200 时中断下单，`remoteBusinessException` 保留本例的码和消息。

`CouponUseProviderTest` 覆盖普通和 legacy 请求转发，`CouponUseConsumerTest` 的解码器固定返回 `Result.ok()`。验券失败样本无法验证用券异常的序列化与解码。建议保留现有用例，在券端新增唯一静态 v1 冲突响应样本。

- 券端复用合法请求，令普通服务桩抛上述业务异常，核验参数 `9007199254740993L` 和 `ORD-42`。MockMvc 接入真实控制器、全局处理器和平台 Jackson，断言 HTTP 200 并比较完整 JSON 树。
- 订单端内存 Feign 以 HTTP 200 返回同一文件原始字节，用真实解码器调用 `CouponClient.use`，独立断言码、中文消息及 `data == null`。仅改样本业务码应使双端均失败，恢复后应通过。

本次仅做静态审查。上述测试验证响应契约，不覆盖数据库并发或下单回滚。
