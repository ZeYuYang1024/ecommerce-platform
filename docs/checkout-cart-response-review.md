# A0 购物车清理响应审查

结论：方案可行。提交 `45e0f44` 与 `f2dcc8b` 的文件树一致。本轮仅需测试、测试样本及审查文档，无需改动运行时代码或依赖。

`CheckoutCartController.removePurchased` 调用服务后返回 `Result.ok()`。提供端测试已验证 HTTP 200 和业务码，消费端测试却对空响应固定返回成功。`OrderCheckoutImpl.cleanPurchasedCart` 在实际调用购物车时直接返回 `CartClient` 的结果，因此现有请求断言无法发现消息变化或业务失败被解码为成功。

## 契约与风险

- 保留请求及缺少用户头的测试。购物车维护 `checkout-cart-success-v1.json`，分别检查 MockMvc 响应和样本的 JSON 树，要求整数 `code=200`、字符串 `message="success"`，允许新增字段。`Result` 默认省略空值，约定 `data` 可缺失或为 null。
- 订单端用 SpringMvcContract 传入的实际 Type 和 JacksonConfig 解码同一样本，独立断言 `Result<Void>` 及字段值。仅检查解码后的空值可能漏掉非空载荷，提供端须检查原始 JSON。
- 模拟 HTTP 200 携带业务失败码和消息，验证两者原样保留，防止固定成功的解码器误通过。该用例仅覆盖客户端解码，不能据此推断线上失败格式或异常处理行为。
