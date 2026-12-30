# 支付域商家订单范围独立审查

基线 `7fec00df`。静态审查通过，建议按设计合并读取逻辑。支付模块三个 `loadMerchantOrderNos` 均直接采信 `listOrderNosByMerchant` 的非空 data，未检查业务码。若失败响应携带其他商家的订单号，可能误展示支付、结算或对账数据。`PaymentServiceImpl:407` 的 `requireMerchantOrder` 已要求 200 且归属为真，可沿用成功码约定，保留退款的独立归属判断。

| 实现及基线行号（入口 / 读取） | 空范围时应保持的行为 |
| --- | --- |
| PaymentServiceImpl 382 / 497 | 跳过支付分页查询 |
| SettlementServiceImpl 151 / 221 | 跳过支付和退款查询 |
| ReconciliationServiceImpl 228 / 300 | 跳过批次和明细查询 |
| ReconciliationServiceImpl 249–258 / 300 | 先查主记录，缺失时直接返回 null。主记录存在但范围为空时返回 null，跳过明细查询 |

三列表均保留 page、size，total 为 0。包内无状态工具应单次调用现有客户端，仅在响应非空、code 为 200 且 data 非空时采信列表，对账继续使用 HashSet。异常仍返回空范围，调用故障与无订单在返回值上无法区分。

## 测试缺口

三个服务测试已覆盖四入口成功路径，缺少失败携带有效订单号的拒绝断言。建议四入口用同一订单号对照 200 与非 200，详情预置主记录，Mockito 验证上表查询边界及客户端调用次数。补测空响应、null 数据、空列表与调用异常，列表使用非首页参数核验分页。移除成功码判断后，四个失败用例均应转红。
