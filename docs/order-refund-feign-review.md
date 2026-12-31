# 订单退款恢复 Feign 契约审查（de23c4a9）

已逐一比对 7fec00df 与 de23c4a9，订单侧 CheckoutPeers.java、RefundRecovery.java 和公共模块 CheckoutV2.java 在两个版本中均无差异。

## A 覆盖缺口

支付侧 CheckoutRefundControllerTest 已验证令牌、参数默认值、关联和字符串游标，RefundLedgerPageTest 已覆盖分页边界。订单侧 CheckoutV2MySqlTest 模拟 CheckoutPeers.Payment，无法发现 Feign 查询键漂移、空参数误发或泛型解码错误。支付端允许省略 orderNo，但空白订单号会返回 400，全局扫描需验证实际出站请求。

## B 建议补一个订单消费者测试

沿用 CheckoutCartConsumerTest 的 SpringMvcContract、内存 Client 和 JsonClientTestSupport 的 JsonMapper，无需服务或数据库。每次断言一次 GET /internal/checkout/v2/refunds，X-Checkout-Token 仅一个值且等于传入令牌。路径和键名使用字面值，完整比较查询键值对，保留重复项、忽略顺序。

| RefundRecovery 场景 | 全部查询参数 |
| --- | --- |
| 第 82 行全局扫描，存储游标为 null | limit=100 |
| 全局扫描，显式传入字符串 0 | cursor=0&limit=100 |
| 第 119 行指定订单首查，cursor 为 null，支付端默认 0 | orderNo=O1&limit=100 |
| 指定订单续查 | orderNo=O1&cursor=23&limit=100 |

固定成功 JSON，核对解码目标 Result<RefundPage>、业务码及 items 中 RefundEvidence 的单号、用户、金额、类型、状态、时间、原文和 associations 中的 Association 字段。首页样本使用字符串 nextCursor="23"，末页 items=[] 且省略 nextCursor，断言解码为 null。消费者测试只能验证终止信号的解码，恢复循环仍由业务测试覆盖。
