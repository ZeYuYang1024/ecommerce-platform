# 下单后购物车清理接口绑定审查

**结论：设计可行。** 本地基线 `7fec00df` 落后本地跟踪的 `origin/master`（`238bf2f1`）397 个提交。两版的 `CheckoutCartController`、`CheckoutCartLine`、`CheckoutCartProviderTest` 和请求样例 `checkout-cart-lines-v1.json` 内容一致。

两版提供方测试均只覆盖成功绑定（含两行顺序和大整数）及缺少用户头。订单侧消费者测试检查出站契约，Redis 集成测试检查有效请求的清理行为，均未验证下列绑定失败时服务零调用。

## 建议补齐八个用例

复用 standalone MockMvc、真实控制器和模拟的 `CartService`。以用户头 17、`POST /internal/cart/orders/42` 和两行 JSON 样例为基准，保留原有对照，每次只改一项，保持 `Content-Type: application/json`。每例同时断言 HTTP 400 和 `verifyNoInteractions(service)`。

| 输入 | 独立用例 |
| --- | --- |
| `X-User-Id` | `abc`、`9223372036854775808`（Long 正溢出） |
| 路径 `orderId` | 同上两值，保留路径段以命中路由 |
| 请求体 | 零字节、截断的 JSON、单个行对象代替数组、仅将第二行 `skuId` 从 `"57"` 改为 `"abc"` |

两个标识均为 Long。MVC 须先读完整个必填的 `List<CheckoutCartLine>` 才能调用控制器，因此末例保留有效首行，可验证次行转换失败时首行也未传给清理服务。控制器未启用请求体级联校验，空数组、负数等业务约束不在本次范围内。

本次为静态审查。用例落地及合并远端后均应离线运行 `mvn -o -pl ecommerce-cart -am -Dtest=CheckoutCartProviderTest -Dsurefire.failIfNoSpecifiedTests=false test`，核对该类原有两例和新增八例均执行且无失败、错误或跳过。
