# 07/08 对账窗口查询独立审查

**结论：可实施。** 两条基线均可仅新增订单模块的 `ReconciliationWindowQueryTest`，无需修改生产逻辑、启动服务或连接数据库。

## 两条基线的覆盖差异

本地 `7fec00df` 与 `origin/master` 快照 `485f8f87` 的 `OrderInternalApiImpl`、`OrderMapper` 和 `OrderInternalApiBehaviorTest` 无差异。行为测试已让 Mockito 调用真实 mapper 默认方法，但只调用 `reconciliationByCreatedAt(null, null)`，跳过 BETWEEN。已有四字段断言无法发现过滤丢失、时间列误用、端点交换或排序反转。

远端另有支付侧 `WindowReconciliationConsumerTest` 和订单侧 `WindowReconciliationProviderTest`。前者覆盖消费请求与响应，后者通过 MockMvc 检查 GET /api/v1/admin/orders/recon 的双端点传递、单行、空数组和坏日期，在内部 API 处打桩。上轮 t-f6af3161 设计与 acceptance-r1.json 记录验收通过，交换控制器参数能触发失败。该验证止于控制器调用，未检查 mapper 参数绑定。批量 POST 按订单号查询，已有 MySQL 窗口用例也不能提供本次要求的离线检查。

## 建议的断言与验收

1. 用 TableInfoHelper 初始化 Order 元数据，避免依赖其他用例的缓存。传入两个不同且递增的 LocalDateTime，调用真实 OrderInternalApiImpl。沿用行为测试的 doCallRealMethod 让 findForReconciliation 执行默认实现，在单参数 selectList 返回样本行并捕获 wrapper。
2. 先调用 getSqlSegment() 让延迟参数生成，再读取 getParamNameValuePairs()。按条件片段中 created_at BETWEEN 两个占位符的出现顺序提取键，逐一比对 start、end。独立检查 ORDER BY 的首列为 created_at ASC。允许空白和大小写差异，避免固定参数编号、依赖 Map 遍历顺序或比较整段 SQL。
3. 样本的 createdAt 与 updatedAt 取不同值。核对 orderNo、amount（取 totalAmount，按数值比较）、status、updatedAt（取更新时间）。查询与排序依据创建时间，响应展示更新时间。
4. 由 C 在两条基线离线运行 Maven 定向测试。临时交换 BETWEEN 的绑定值，确认绑定顺序断言失败，恢复后复测通过并检查无生产差异。本次 A 仅做静态审查。

## 边界与回退

当前仅两个端点均非空时追加 BETWEEN。本轮不固定单边缺参策略，也不验证数据库执行结果、时间精度或实际行序。结合架构评审 07/08、remaining-options 与退款消息审查，发布灰度、历史迁移回填、跨服务取消、06 双账本口径及真实联调仍单独评估。回退只需删除新增测试和本文。
