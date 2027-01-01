# 支付侧商家订单范围降级审查

基线 `55cba16a`，静态审查通过。建议仅将 `OrderClientFallback.listOrderNosByMerchant` 的成功空列表改为与相邻归属接口一致的 `Result.fail(503, "order service unavailable")`，data 为 null。503 是客户端降级结果的业务码。订单侧 `OrderInternalController:48` 正常无订单仍返回 200 和空列表。

支付模块生产代码只有 `MerchantOrderScope.load` 调用此方法。它只采信 200 且 data 非 null 的列表。非 200 即使携带订单号也会被拒绝，空响应、null 数据和调用异常均返回空范围。成功空列表和降级因此仍触发相同的提前返回。

| 消费点 | 空范围行为 |
| --- | --- |
| PaymentServiceImpl:384 | 返回空页，跳过支付分页查询 |
| SettlementServiceImpl:150 | 返回空页，跳过支付及退款查询 |
| ReconciliationServiceImpl:228 | 返回空页，跳过批次及明细查询 |
| ReconciliationServiceImpl:254 | 先查主记录，缺失直接返回 null。存在但范围为空也返回 null，跳过明细查询 |

三处空页均保留 page、size，total 为 0。符合[历史范围约束](payment-merchant-scope-review.md)，退款独立归属判断不变。商家仍无法从查询结果区分故障与无订单。

现有模拟客户端测试无法发现工厂误报成功。应直接断言真实工厂返回 503 且无数据，再经范围入口验证为空，并保留正常成功空列表用例。
本地实测建议用 `OrderClientFallbackTest` 验证降级工厂，并运行 `MerchantOrderScopeTest`、`PaymentServiceImplTest`、`SettlementServiceImplTest`、`MerchantSettlementFilterTest` 和 `ReconciliationServiceImplTest` 做回归。
