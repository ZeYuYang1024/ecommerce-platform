# 仓库物理库存 LOCK 事件回归审查

**建议补充单元测试，保留现有实现。** 本地 HEAD（7fec00df）和本地跟踪引用 origin/master（f83308a0）均已逐笔生成 LOCK。两版都缺少直接执行真实分配方法并核对入队内容的测试。审查仅使用本地 Git 对象，未访问生产环境。

## 两版证据

- `git diff --name-only HEAD origin/master -- ecommerce-warehouse` 只列出四个测试文件。远端跟踪版本新增的 StockAdditionEventTest、StockAdjustmentEventTest、StockSettlementEventTest 分别验证 ADD、ADJUST、DEDUCT/RELEASE。WarehouseStockEventPublisherTest 检查已有消息的发布处理，无法发现分配时漏写 LOCK。
- 对两个引用分别执行 `git grep -n allocateOutboundStock <引用> -- '*/src/test/*'`，均只命中 OutboundServiceImplTest 第 122、135 行。该类验证是否调用模拟的 StockService。两版 StockServiceImplTest 只测入库和查询。即使删去分配方法中的入队调用，这些断言仍可成立。
- 两版 `ecommerce-warehouse/src/main/java/com/ecommerce/warehouse/service/impl/StockServiceImpl.java` 第 133–157 行按查询返回顺序取可用量与剩余需求的较小值。更新恰好一行后写分配记录，按库存 ID 重读并生成 LOCK，再扣减剩余需求。第 198–211 行用重读对象构造消息。此处只涉及仓库物理账本，不能据此判定 inventory 账本口径或跨服务一致性。

## 建议的最小验证

在 warehouse 的 service/impl 测试包新增独立测试类，使用真实 StockServiceImpl，模拟库存 Mapper、分配记录和 outbox。可参考跟踪版本的 StockSettlementEventTest 构造依赖和校验顺序。本地基线无需引入远端测试或修改业务代码。

传入空 binId，需求 7，模拟三个不同库位，库存 ID 依次为 101、102、103，可用量分别为 3、6、8。预期仅处理前两笔。下面的三元组按物理量、可用量、锁定量排列。

| 库存 ID | 查询快照 | 分配量 | 独立重读快照 |
| --- | --- | --- | --- |
| 101 | (5, 3, 2) | 3 | (5, 0, 5) |
| 102 | (9, 6, 3) | 4 | (9, 2, 7) |
| 103 | (8, 8, 0) | 0 | 不重读 |

用 Mockito InOrder 逐笔验证 update → insert(itemId, stockId, take) → selectById(stockId) → enqueue，第一笔完成后才开始第二笔。另核对查询一次、四类操作各两次且无额外交互，防止顺序校验遗漏多余调用。逐条检查聚合类型 `physical_stock`、字符串库存 ID、主题 `warehouse-stock-changed`、仓库 ID、SKU ID、LOCK、正的分配量、重读三数量和非空 occurredAt。两条分量合计 7，不能每条都填请求总量。

| 输入或模拟结果 | WarehouseErrorCode | 可验证的调用边界 |
| --- | --- | --- |
| 0 或负数 | STOCK_LOCK_FAILED | 不查库存，无更新、分配、重读或入队 |
| 正需求，返回空列表 | INSUFFICIENT_STOCK | 仅查询一次 |
| 首笔更新影响零行 | STOCK_CONCURRENT_UPDATE | 查询和更新各一次，无分配、重读、入队或后续更新 |

空列表与部分满足后仍短缺必须区分。后者可能在最终抛错前已调用分配和入队，不能套用零写入断言。上述模拟只验证服务调用与消息内容，不验证 SQL、行锁、事务回滚或 MQ 投递。

后续离线运行新旧测试，临时将第二笔期望分量从 4 改为 7，确认对应断言失败，恢复后复测并记录结果。回退时删除新增测试即可。历史回填、发布灰度和双账本对账另行处理。
