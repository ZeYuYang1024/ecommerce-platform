# 下单后购物车清理请求审查（A）

审查基线 `7ca8ca4` 与本地 `origin/master`（`a3599a5`）的 Git 树相同。两端源码声明一致，建议补双端请求契约测试，保留现有业务测试，无需改运行时。

## 缺口与风险

- 订单侧 `OrderCheckoutTest` 验证传给模拟 `CartClient.removePurchased` 的 Java 参数。`OrderCheckoutBehaviorTest` 还使用了相同的用户和订单 ID，无法识别二者互换。两者均未检查 Feign 编码后的请求。
- 购物车侧 `CartCheckoutRedisIT.cleanup` 手写单行请求，固定 SKU 为 1、追加计数为 0。`CartServiceImplTest` 直接传入多行对象。两者都无法证明订单端发出的头和 JSON 与控制器绑定一致。
- `CartServiceImpl.removePurchased` 用 SKU 定位商品，用 `lineId` 跳过已替换的行，再根据 `addedCount` 保留下单后新增的数量。字段丢失或错配可能导致漏清或误扣，共享 DTO 也可能让两端同步改名而未被发现。

## 设计结论

由购物车测试资源维护唯一的 `checkout-cart-lines-v1.json`，订单测试直接读取，避免复制或从 DTO 生成预期值。根为数组，两行使用不同的 SKU、数量和行标识。按平台 `JacksonConfig`，`skuId`（含超过 2^53 的奇数）和 `addedCount`（零及非零）为字符串，`quantity` 为数字，`lineId` 为字符串。

1. 订单测试独立构造两行参数，以真实 `CartClient`、`SpringMvcContract` 和平台 Jackson 编码，在本地 Feign `Client` 截获请求。用不同 ID 断言 `POST /internal/cart/orders/{orderId}` 的实际路径及唯一的 `X-User-Id` 值，按 JSON 树比较完整正文，保留类型与行序差异。
2. 购物车 MockMvc 将样本原文交给真实 `CheckoutCartController`，断言 HTTP 200 和 `$.code = 200`，精确核对 `CartService.removePurchased(userId, orderId, lines)` 一次及每行独立预设的四个值。仅去掉用户头时应返回 400，服务零调用。

本地编码器只能证明指定映射配置下的请求形态，无法验证部署时 SpringEncoder、拦截器、网络传输或 Redis 写入。后续可离线将样本中的 `lineId` 临时改名，要求双端均失败并在恢复后通过。本次仅静态复核，未执行该实验。
