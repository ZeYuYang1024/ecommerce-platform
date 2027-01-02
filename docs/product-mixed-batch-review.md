# 商品 Outbox 混合批投递审查

**结论**　方案可在本地单元测试中实现。对比 `7fec00df` 与本地 `origin/master`（`c6760b7a`），`ProductOutboxPublisher`、`ProductOutboxPublisherTest` 及下表三个 DTO 均无差异。

原测试覆盖单行发送确认、抢租失败、未确认和完成写回异常。成功样本只含 `{"spuId":7}`，MQ 桩仅匹配主题和 DTO 类型，连 `spuId` 的值也未断言。丢失 `skuId`、另两种主题映射错误或坏行导致批次提前结束均可能漏检。

## 建议验收

沿用真实发布器和 `JsonMapper`，模拟 `OutboxService` 与 `RocketMQTemplate`。单次加载下表五行，逐行返回与消息 ID 对应的唯一租约。手写固定 JSON，各业务 ID 使用互异且超过 32 位有符号整数上限的 Long 值。

| 顺序 | 主题与输入 | 预期发送及字段 |
| --- | --- | --- |
| 1 | product-created | ProductCreatedMessage，spuId、skuId |
| 2 | product-created，截断的 JSON | 不发送 |
| 3 | 未知主题，合法 JSON | 不发送 |
| 4 | review-created | ReviewCreatedMessage，reviewId、userId、orderId、hasImages（true） |
| 5 | product-search-sync | ProductSearchSyncMessage，spuId、action（DELETE） |

捕获全部 `syncSend` 调用，核对总计三次、每个有效主题一次、具体类型和各字段值。三次均返回 `SEND_OK`，仅第 1、4、5 行各自的租约收到一次 `markSent`。仅第 2、3 行各自的租约收到一次 `markFailed`，原因非空白，免于绑定异常原文。核对回执总数，排除重复和交叉写回。

发布器在循环内捕获解析和主题分派的运行时异常，失败写回后继续。模拟写回成功即可验证隔离，持久化异常在捕获范围外。后续分别模拟丢弃 skuId 和失败后提前返回，预期新增测试均失败，还原后通过。本次仅做静态审查，未运行变异测试或连接数据库、MQ。
