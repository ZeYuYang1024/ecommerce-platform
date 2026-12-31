# 购物车清理 Feign 身份精度审查

本次从 `7fec00df16f062d561748505f2eccf89cd4b8b4e` 通过 `git merge --ff-only origin/master` 快进至 `6ae9ccdeb1abc8390d8b7b4ba3b5d8fdb274d0b6`。以下结论基于该提交的静态审查。

**结论**　订单端缺少大整数身份在 Feign 请求中的精度断言。两端接口均使用 Long，所查调用点未见缩窄转换，现有证据不足以认定生产请求已丢失精度。

## 调用链及影响

订单侧 `OrderCheckoutImpl.java:339` 将 `userId`、`order.getId()` 和待清理行传给 `CartClient.removePurchased`。该接口与购物车侧 `CheckoutCartController.removePurchased` 均声明 POST `/internal/cart/orders/{orderId}`，用户来自 `X-User-Id`，订单来自路径，请求体为 `List<CheckoutCartLine>`。

控制器按原顺序转交两个标识。`CartServiceImpl.java:281–293` 以用户标识定位购物车，将 `:checkout:` 和订单标识追加到购物车键生成回执键，已有回执时跳过清理。用户标识失真可能选错购物车，订单标识失真可能让不同订单误用同一回执。

## 两端覆盖

`CheckoutCartConsumerTest.sendsPurchasedLinesWithUserHeaderAndOrderPath` 使用 SpringMvcContract 和内存客户端捕获唯一请求，只校验用户 17、订单 42。请求体中的大 SKU 只验证 JSON 编码。即使两个身份参数之一先转 int 再转 long，小值仍会通过。HTTP 200 下的业务失败用例验证 409 和消息，未检查大值传输。

`CheckoutCartProviderTest.bindsPurchasedLinesInOrder` 用 MockMvc 直接构造十进制请求，验证服务收到精确标识和有序行，并检查成功响应。另有缺失用户头、非法或越界标识、异常请求体的拒绝测试。MockMvc 绕过订单端 Feign，无法验证发送端生成的文本。

| 用户头 | 订单路径段 | 覆盖目的 |
| --- | --- | --- |
| 17 | 42 | 保留现有小值 |
| 9007199254740993 | 9007199254740995 | 两个不同的奇数均超过 2^53，可暴露经 double 转换的舍入 |
| 9223372036854775807 | 9007199254740995 | 用户达到 Long.MAX_VALUE |
| 9007199254740993 | 9223372036854775807 | 订单达到 Long.MAX_VALUE |

## 后续验证建议

设计 B 写明两组大值，基线接收端实际有三组。建议发送端成功路径采用上表全部四行，分别覆盖请求头和路径上界。每行断言仅一次 POST，用户头仅含原始用户参数的完整十进制串，完整 URL 严格等于 `http://ecommerce-cart/internal/cart/orders/` 拼接原始订单参数的十进制串。保留 JSON 类型、请求体样本、响应类型及内容、业务失败用例。

阶段 C 可在隔离副本中分别只缩窄传给客户端的用户或订单参数，期望值始终取原始输入。检查对应大值在头或 URL 断言处失败，小值仍通过，恢复后离线复测双端。本次 A 未执行 Maven 或变异验证。两端独立测试不覆盖真实网络、网关转发或 Redis 清理全链路。
