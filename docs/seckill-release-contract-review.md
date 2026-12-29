# 秒杀库存释放契约审查

基于 `c5c3b77` 静态核对，B、C 无阻断。订单取消时，`OrderLifecycleImpl` 在秒杀商品 ID 非空时另写一条释放事件。`MessageJsonContractTest` 已校验 DTO 字段，`OrderLifecycleTransactionTest` 检查入库的 itemId，`SeckillServiceImplTest` 直接调用服务验证 Redis 重试时数据库库存只恢复一次。这些测试均未走通秒杀发布分支或监听入口。

两端应各自固定主题 `seckill-stock-release` 和输入 `{"itemId":4294967311,"orderNo":"SK-91"}`，使用真实 JsonMapper，独立断言字段值。大整数可暴露 32 位截断。共用生产常量或由 DTO 生成输入会掩盖契约同步漂移。

- **发布端**：若删除 `OrderOutboxPublisher` 的秒杀分支，消息会按默认的 `OrderInventoryMessage` 解析。复用 `OrderOutboxPublisherTest` 的券消息捕获逻辑并保留券断言，核对单条已领取记录仅发送一次、主题准确、类型为 `SeckillStockReleaseMessage` 且两字段无损。仅 SEND_OK 调用 markSent，复用 unconfirmedResults 的五种情况验证 markFailed 及原因。两条路径均只回写原租约实例。
- **监听端**：直接调用 onMessage 无法发现订阅错误，需另查 `SeckillStockReleaseListener` 的注解主题。有效消息只调用一次 `releaseOrderStock(4294967311L, "SK-91")`，服务异常原样传播。null 消息、分别缺任一字段、空串或纯空白单号均应抛出 IllegalArgumentException，服务零调用。缺字段样本应先完成反序列化，避免误把解析错误当作监听校验成功。

D 阶段可分别仅将有效输入的 itemId 改为 itemKey，确认对应测试失败，恢复后重跑。模拟 MQ、OutboxService 和秒杀服务只能验证本地适配器，无法证明真实消息转换、投递重试或库存落库成功。
