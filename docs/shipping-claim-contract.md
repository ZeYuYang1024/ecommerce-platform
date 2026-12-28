# 发货占用写协议静态审查

物流端 `OrderClient.java:18–29` 与订单端 `AfterSaleController.java:106–130` 的四项映射一致。基础路径为 `/api/v1/internal/orders/{id}/shipping-claim`，`id` 为订单 ID，四项均要求查询参数 `shippingNo`，成功业务码为 200。

| 客户端方法 | HTTP 方法及路径 | 控制器分派 |
| --- | --- | --- |
| claimShipping | PUT 基础路径 | claims.claim(id, shippingNo, shippingId, managed) |
| confirmShipping | PUT 追加 `/confirm` | claims.confirm(id, shippingNo) |
| releaseShipping | DELETE 基础路径 | claims.releaseUnconfirmed(id, shippingNo) |
| releaseCancelledShipping | DELETE 追加 `/cancelled` | claims.releaseCancelled(id, shippingNo) |

仅占用请求另传查询参数 `shippingId` 和 `managed`。旧调用省略两者时，控制器分别传入 `null` 和 `false`。

## 释放语义与风险

`ShippingServiceImpl.java:198–233` 在提交前续租、提交后确认、回滚时普通释放。`ManagedOutboundService.java:85` 在托管出库取消时调用取消释放。`ShippingClaimMapper.java:39–40,76–80` 中普通释放要求 `expires_at IS NOT NULL`，取消释放要求 `managed = TRUE`。若取消误走普通路径，已确认的托管占用可能残留，接口仍可返回成功。

## 测试缺口与建议

`OrderHttpBehaviorMySqlTest.java:52–113` 已覆盖订单端四条路由、默认值及释放效果。物流端 `ShippingServiceImplTest` 和 `ManagedOutboundServiceTest` 模拟 OrderClient，无法发现 Feign 注解误指另一条合法路径。

建议用 SpringMvcContract 生成实际请求，逐项断言固定方法、路径和查询参数，再用独立 MockMvc 验证仅调用对应 claims 方法、实参和业务码。另发省略两个可选参数的占用请求。将取消释放临时改指普通路径时，测试应能检出。
