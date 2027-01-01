# 仓库 ADD 入队审查

**结论：通过。** 两个基线均可仅新增 `StockAdditionEventTest`，用 Mockito 调用真实 `addStock`，无需修改生产代码或连接外部服务。

对比本地 `7fec00df` 与远端基线 `a5ec9d04`，`ecommerce-warehouse` 生产代码一致。后者仅新增 ADJUST 入队与发布端测试。`StockServiceImplTest` 已覆盖非托管仓拒绝和已有行成功，但初查、重读返回同一对象，聚合键和消息使用宽泛匹配，无法发现旧快照或错误行 ID。

建议在托管仓下验证三条路径：

- 已有行更新成功后按行 ID 重读。用独立快照，让数量区别于旧值和旧值加增量，确保事件采用重读结果。
- 新行用 insert 回填独立行 ID，检查仓库、SKU 和库位与入参一致，总量和可用量等于入库量，锁定量和安全库存为零。
- 更新零行应抛出 `STOCK_CONCURRENT_UPDATE`，Outbox 无调用。

两条成功路径均检查仅入队一次，逐项核对 `physical_stock`、行 ID 字符串、`warehouse-stock-changed`、仓库、SKU、总量、可用量、锁定量、`ADD`、本次增量及非空时间。已有行场景需让总量与增量不同，才能检出误发总量。
