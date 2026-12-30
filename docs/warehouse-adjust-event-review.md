# 仓库盘点库存事件契约审查

**结论：支持按计划补离线测试。** 两个基线均已有盘点入队和库存事件发布逻辑。现有测试无法发现盘亏差额符号错误、库存行标识错用或发布器误选 DTO 等回归。

## 双基线证据

本地 master（7fec00df）和 origin/master（8083719e）的 ecommerce-warehouse 目录 Git 树均为 `951b4fa5f6a637538435ed7f6b4e21b3299fd5b6`。两版 ecommerce-common 中的 WarehouseStockChangedMessage 和 MessageJsonContractTest 也无差异。

- 两版 Java 测试中检索 `reconcileCount` 均无命中。StockServiceImplTest 的弱匹配出现在 `shouldAddStockExistingRecord`，调用的是加库存方法，且用 `anyString()` 和 `any()` 接受任意聚合 ID 和载荷。
- MessageJsonContractTest 验证十字段 JSON 往返，未经过库存服务或发布器。WarehouseOutboxPublisherTest 仅使用 `outbound-shipped`，无法验证库存主题的反序列化分支。

## 建议验收样例

1. 对启用的托管仓调用真实 StockServiceImpl.reconcileCount。仓库 1、SKU 200、库位 10、库存行 100，账面和预期均为 50，锁定 8，实盘 43。核对 updateById 写回行 100，实存 43、可用 35、锁定 8。仅入队一次，聚合类型为 `physical_stock`，聚合 ID 为字符串 `"100"`，主题为 `warehouse-stock-changed`。捕获消息核对仓库、SKU 和上述三项数量，类型为 ADJUST，差额为 -7，occurredAt 在调用前后时间范围内。
2. 保持账面和锁定不变，分别用预期 50、实盘 7 及预期 49、实盘 43 隔离两条拒绝条件。均应抛出 CHECK_STOCK_CHANGED 业务异常，无库存写入或入队。
3. 给真实 WarehouseOutboxPublisher.publishPending 提供独立手写的库存 JSON。用真实 JsonMapper 解析，在模拟的 syncSend 处断言精确主题、WarehouseStockChangedMessage 类型及上述八字段和 transactionId、idempotencyKey。时间可固定为 `2026-01-02 03:04:05`。当前 publishStockChanged 只设置八字段，后两个标识只验证发布器能保留输入值。
4. 每条消息使用不同租约。SEND_OK 仅对原租约调用一次 markSent，非 OK 仅调用一次 markFailed。坏 JSON 应只失败自己的租约，同批下一条合法消息应是唯一发送并成功完成的消息。核对完整租约及调用次数，排除交叉回写。

本次仅静态审查。后续 Maven 回归和 XML 报告由测试任务验证。模拟 mapper 无法验证行锁、事务原子性或实际落库，模拟发送也无法证明真实 MQ 投递及跨账本同步。未操作生产环境。
