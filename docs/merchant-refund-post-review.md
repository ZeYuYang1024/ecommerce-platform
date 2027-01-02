# 商家退款提交归属拒绝复核（A）

离线对照本地 `7fec00df` 与 `origin/master@7bd5d10f`，两版 `refundByMerchant` 均先调用 `requireMerchantOrder`，仅响应非空、code 为 200 且 data 为 true 时进入退款。可用 standalone MockMvc 串联真实 MerchantPaymentController、PaymentServiceImpl 和公共 GlobalExceptionHandler，模拟外部依赖。

两版 MerchantPaymentControllerTest 和 ValidationTest 均模拟 PaymentService。远端增加了提交参数捕获、缺头检查，MerchantRefundResultHttpTest 覆盖 GET 回查。两版 PaymentServiceImplTest 的 `rejectsRefundBeforePaymentLookup` 已直接验证四类拒绝，但无法发现 POST 接错服务方法或异常映射变化。

## 建议断言与风险

- POST `/api/v1/admin/merchant/payment/ORD002/refund`，传 `X-Merchant-Id: 2002` 和合法 JSON `{"clientRequestId":"req-42","amount":12.34,"reason":"damaged"}`。归属返回 200/false、整个响应为 null、503/true、200/null 时，均应为 HTTP 200、code 50010001、message「支付记录不存在」、data 为 null。业务异常处理器直接返回 Result，四种响应应一致，避免泄露订单归属。
- 每例精确验证 `merchantOwnsEntireOrder(2002L, "ORD002")` 一次且 OrderClient 无其他调用。支付和退款 Mapper、账本、事务及 Outbox 均应零交互。只验响应会漏掉绕过归属后查不到支付记录而返回同一错误的情况。
- 保持请求体合法，缺头时预期 HTTP/code 均为 400（ErrorResponse）。非数字头触发 MethodArgumentTypeMismatchException，按公共处理器兜底预计 HTTP/code 均为 500，消息为 `Internal server error`。两例均不得调用 OrderClient 或其他下游。非数字头被归为服务端错误有误报警风险，实际映射留待定向测试确认。
