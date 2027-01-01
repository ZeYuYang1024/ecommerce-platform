# 后台对账查询静态复核（计划 A）

**放行 B、C、D 的本地回归工作。** 审查时 HEAD `7fec00df` 与本地 `origin/master` `97ce2012` 的 `ReconciliationServiceImpl` 后台分页、详情方法逐行一致。

两版 `ReconciliationServiceImplTest` 的后台列表只测无参重载。详情桩接受任意 LambdaQueryWrapper，批次不存在时只断言返回 null。远端 `AdminReconciliationControllerTest` 模拟服务，无法发现排序反转或明细跨批读取。

可在独立测试中调用真实服务并模拟 Mapper。初始化批次和明细实体的 MyBatis-Plus 元数据，捕获并渲染 wrapper SQL，按占位符取绑定值，避免写死参数编号。

- 分页核对传入和返回的非默认页码、大小，检查 `ORDER BY created_at DESC`、记录映射、总数及空页保留总数，确认未查明细。
- 详情核对 `reconciliation_id` 等值条件绑定请求批次 ID，检查明细映射及批次缺失时零明细查询。

本次仅静态复核，未连接数据库或操作生产。升序和错误批次参数能否分别触发测试失败、恢复后能否全绿，留待 D 离线验证。
