# 下单后购物车清理的身份精度审查

基线 `495c5e02` 的静态审查未发现控制器截断 ID。缺口在于成功请求尚未验证两个合法大整数能否原样传到服务。

## 证据

- `CheckoutCartController.java:23–25` 将 POST `/internal/cart/orders/{orderId}` 的 `X-User-Id` 和路径参数绑定为 `Long`，按用户、订单、行列表的顺序调用 `removePurchased`。`CartServiceImpl.java:281–295` 用用户 ID 选购物车键，再拼接 `:checkout:{orderId}` 生成幂等回执。用户 ID 失真可能选错购物车，订单 ID 碰撞可能因已有回执跳过清理。
- `CheckoutCartProviderTest.bindsPurchasedLinesInOrder` 用 17 和 42 验证成功调用。超过 2^53 的 9007199254740993 只出现在请求体 SKU。非法或溢出输入的 400 与零调用断言无法发现合法值被截断。
- `CartServiceImplTest.RemoveTests` 用 1 和 9 直接调用服务，以模拟 Redis 连接或模板验证回执序列化、重放和后续加购保护，绕过 MVC。
- 订单端 `CheckoutCartConsumerTest` 以 17 和 42 发出请求。`OrderHttpBehaviorMySqlTest.java:206–215` 虽验证了买家 55 和订单 9007199254740993，但止于模拟的购物车客户端，未经过购物车控制器。

## 建议

仅扩展 `CheckoutCartProviderTest`，复用 standalone MockMvc 和 `contracts/checkout-cart-lines-v1.json`。用 9007199254740993 和 9007199254740995 作为不同的用户头与订单路径，再分别将其中一个换成 `Long.MAX_VALUE`。每例断言 HTTP 200、两个 ID 原值、完整有序行列表及仅一次服务调用，保留现有失败断言。可在隔离副本中分别将两个 ID 转为 int 再转回 long，验证各自能触发失败。该测试仅覆盖 MVC 到服务调用边界，不验证真实 Redis 或跨服务链路。
