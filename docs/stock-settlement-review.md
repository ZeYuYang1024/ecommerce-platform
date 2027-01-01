# 出库结算事件审查

**可行。** 本地 `7fec00df` 与 `origin/master@57db4950` 的仓储模块生产代码一致。两端仅 `OutboundServiceImplTest:165` 直接校验模拟服务的发货结算调用。远端新增的 ADD、ADJUST 和发布租约测试均未覆盖拆分结算。可只新增 `StockSettlementEventTest`。

## 验收与修正

- `OutboundServiceImpl:158,195` 分别传入 true 和 false。用真实 `StockServiceImpl`，模拟 `findByItem` 按 stockId 升序返回同仓同 SKU、不同库位的两笔分配，数量取 2、3。两条重读记录的三项数量均应有区别，避免串用快照仍通过。
- 按 `StockServiceImpl:161–180,198–211`，两种场景均逐笔验证更新、按 stockId 重读、入队。用跨 mock 的 `InOrder`，再用全局 `verifyNoMoreInteractions` 排除跳过的额外调用。聚合为 `physical_stock`，键取重读行 ID 的字符串，主题为 `warehouse-stock-changed`。分别断言 DEDUCT、RELEASE，变化量均依次为正数 2、3，核对仓、SKU、重读三数量和非空时间。binId 仅用于区分样本。
- 总量不符时断言 `OUTBOUND_ALLOCATION_INCOMPLETE`，库存映射器和发件箱均无调用。首笔更新返回 0 时断言 `STOCK_CONCURRENT_UPDATE`，允许且仅允许这一次更新，禁止重读和入队。
- 通配更新参数只能证明调用次数和顺序。若要声称逐笔命中对应库存，需另核对更新条件中的 ID。离线运行当前基线可用的新旧测试，临时改错事件期望确认失败后恢复复测。结论限于服务调用和事件内容，不涉及 SQL 执行、事务回滚或真实 MQ。
