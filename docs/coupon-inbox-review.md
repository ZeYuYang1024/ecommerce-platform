# 券释放收件箱批量重试审查

**结论：可行。** 本地 7fec00df 与 origin/master 10052bb9 的 LegacyCoupons、CouponCheckoutMySqlTest、券迁移 SQL 和沙箱脚本一致。远端券模块新增四个 HTTP 或控制器测试。两端的 staleReady… 和 legacyCannotTouchV2… 都只处理单行，未验证同批失败后继续处理、退避和重复入队。

## SQL 与夹具

retry 按 next_try 升序取最多 50 条到期 PENDING，再按复合主键 (order_no, resource_id) 复查状态和到期条件。命中即累加 attempts，并把 next_try 设为 NOW(6) 加 30 秒。release 抛出 RuntimeException 时保留 PENDING 并继续，成功只改为 DONE。enqueue 重复键时原值回写。相同到期时间没有次序保证。

## 建议验收

- 复用 sandbox_guard 校验、用户 701 和券 901，四个不同订单号可共用券号。仅成功单通过 legacy.use 实际占券，核对绑定后清除 OrderFacts 调用记录。成功单返回 CREATED 和已取消快照，失败单让 source 明确抛异常。
- 用数据库时间分别设置提前两分钟、一分钟到期的失败单和成功单，另放未来一小时的 PENDING 和已到期 DONE。调用一次真实 retry，核对 source 仅按失败、成功顺序各调用一次。按复合键断言两单 attempts 各增一，失败仍为 PENDING，成功为 DONE 且券状态归零、订单号为空。
- 用调用前后数据库 NOW(6) 各加 30 秒界定失败单 next_try，保留微秒精度。比较两条跳过行的完整前后值，再对失败和成功单重复 enqueue 并验证各行不变。无需等待。

本次仅静态审查。后续只在本地临时 Docker MySQL 跑完整测试类并确认零跳过。单次批处理不验证并发抢占。
