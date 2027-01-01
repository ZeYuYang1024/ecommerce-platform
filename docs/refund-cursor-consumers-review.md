# 退款全局续页游标消费契约复核

**结论：两端各补一例可行，未发现重复覆盖。** 支付端 `CheckoutRefundControllerTest.returnsEvidenceAndAdvancingStringCursor` 已验证订单、会员两种令牌下按订单查询的长游标及响应字符串类型。订单 `CheckoutRefundConsumerTest` 和会员 `CheckoutPaymentsContractTest` 仅覆盖省略游标、显式零和短值 `23`。扫描测试模拟支付调用，无法验证 Feign 实际发出的查询串。

两个客户端的 `cursor` 和共享 `CheckoutV2.RefundPage.nextCursor` 均为 String。保留原测试，复用各自的 `fetch` 即可通过 SpringMvcContract 构造请求、用项目 JsonMapper 解码模拟响应，并以无序精确匹配检查原始查询参数，无需改生产代码。

1. 全局查询传入 `null` 订单号，原始参数仅含 `cursor=9007199254740993` 和 `limit=100`。返回非空明细及 `"nextCursor":"9007199254740995"`，断言明细非空和游标精确值。
2. 直接将 `page.nextCursor()` 传给第二次全局查询，独立写死预期参数 `cursor=9007199254740995` 和 `limit=100`，断言末页明细为空且游标为 null。两次均排除 `orderNo`。

两个奇数均超过 2⁵³，经过 double 舍入会改变值。独立字面量可防止请求和期望同步失真。此测试覆盖客户端解码与再次发参，生产扫描循环和跨服务联调仍需单独验证。
