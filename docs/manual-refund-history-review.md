# 手工退款历史隔离独立审查

**结论：方案可行。** 工作树基线 5574548 与计划基线 fff3561 的相关服务、测试及 OutboxQuery 一致。AfterSaleService.java 第 159–203 行已共用存在性查询，两入口仍分别拼键并判断拒绝优先级。包内普通对象可集中读逻辑，迁表前仍依赖 Outbox 历史留存。

**主要风险。** 提交入口若直接调用完整状态查询，当前键命中时会多查申请。若提前按当前键返回，又会漏掉拒绝。保留先锁订单、查拒绝、比当前键、再按需查申请的顺序。保留 RejectedManualRefund 及其 noRollbackFor 配置，防止新增拒绝记录随异常回滚。普通单测无法证明事务提交。

**验收建议。** AfterSaleServiceTest 第 63–82 行覆盖首次拒绝与重放，但申请始终为空，未严格验证查询次数和顺序。用真实服务配合模拟依赖追加以下断言。

- 双记录并存时两入口只查拒绝，状态为 REJECTED，提交即使当前键相同也报 MANUAL_REFUND_INVALID。仅有申请和均无记录时依次查拒绝、申请，分别返回 PENDING 和 UNKNOWN。
- 无拒绝且当前键相同只查一次。当前键不同但已有申请查两次。两种重放均正常返回，不写账本、订单键、拒绝记录或队列。
- 逐次核对 OutboxQuery("manual-refund", topic, null, orderNo + ":" + requestId) 与分页 (1, 1)，主题依次为 manual-refund-rejected、AfterSaleRefundRequest.TOPIC，排除多余调用。
- 离线跑完整 AfterSaleServiceTest，在隔离副本破坏短路或拒绝优先级，确认对应新增断言失败，恢复后复跑通过。
