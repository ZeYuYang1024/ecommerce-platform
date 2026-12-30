# 托管入库上架独立复核

计划可行，适合用真实服务和 Mockito 做离线回归。当前分支 `7fec00df` 与 `origin/master@98863aff` 的 `InboundServiceImpl.confirmShelved`（135 行起）、请求 DTO、错误码和原测试一致。两版测试中仅 `InboundServiceImplTest:142` 调用该方法，覆盖单行成功。远端新增的 `StockAdditionEventTest` 验证库存更新、新建及并发冲突，未验证上架入口的明细分配。

## 成功与重放

让查询返回 A、B，请求按 B、A 排列，使用不同 SKU、库位和实收量，且各行实收量与计划量不同（正常收货会把两者设成相等）。按明细 ID 核对每行写回的库位和一次 `addStock(订单仓, SKU, 库位, 实收量)`，排除额外调用。两行处理后仅更新一次订单为 `COMPLETED`。再次锁单返回已完成订单，断言拒绝且累计写入次数不变。

## 服务层拒绝口径

| 场景 | BusinessException 错误码 |
| --- | --- |
| 重复 itemId、分配条数不符、查无明细 | INBOUND_PLACEMENT_REQUIRED（50030019） |
| 条数相同但首条明细 ID 缺失、库位查无记录、库位跨仓 | BIN_NOT_FOUND（50030004） |
| 完成后重放 | INVALID_STATUS_TRANSITION（50030010） |
| 锁单未找到（补充边界） | INBOUND_NOT_FOUND（50030005） |

“数量不符”指分配条数，DTO 只含 itemId 和 binId。用 A、B、A 对两条明细隔离重复校验，用空明细和空分配隔离空集校验（HTTP 层有 `@NotEmpty`）。等量错 ID 用 B、陌生 ID，服务按查询顺序先处理 A，缺映射时跳过库位查询。库位不存在用非空 ID 查回 null。

首项失败应验证明细和订单均未更新、库存服务无调用。循环逐行校验并写入，后项失败时前项可能已调用写入。Mockito 无法证明事务回滚、行锁效果或实际账务结果。
