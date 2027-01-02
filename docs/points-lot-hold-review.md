# 积分预占分批扣减审查

**结论：建议补充直接回归测试，保留现有实现。** 离线比对 7fec00df 与本地 origin/master（3e473ae6），两版的 PointsServiceImpl、PointsReservationServiceImpl 及各自同名单测内容一致。现有断言无法排除分批金额错误或确认时重复扣减。

## 明细从哪里来

- PointsReservationServiceImpl.reserve 插入预占单后调用 holdEarnLots（第 83 行）。confirm 调用 spend，后者写入 SPEND 流水后再次调用 holdEarnLots（PointsServiceImpl 第 152 行）。按预占 ID 查到任一明细即返回，能防止串行重复扣批，但不会核对明细是否齐全。
- release 调用 releaseEarnLots，按预占 ID 读取明细，跳过过期项，按消耗减已返还计算待返还量。完全无明细时回退到预占额。批次关联、增量或有效期写错都可能影响释放。

## 测试缺口与建议

PointsReservationServiceImplTest 模拟了 PointsService。PointsServiceImplTest 经 spend 间接覆盖扣批，但对批次更新和明细插入只核对次数。建议直接调用真实 holdEarnLots（第 304 行），模拟 mapper 验证以下行为。

1. 按模拟返回顺序，首批 100 已用 20，第二批 80 未用，预占 120。首批用尽、第二批部分使用，分别更新一次，累计为 100、40，明细增量为 80、40。另放入已耗尽批次及满足需求后的批次，均应保持原值且无写调用。逐笔核对用户、预占 ID、批次 ID、增量、零返还、原有效期及非空且互异的明细 ID。
2. 预占号为 null 或空白时不查预占单，查无预占单时不查明细，已有明细时不查批次。三种路径均无写调用。
3. 可用量不足时核对 POINTS_INSUFFICIENT 业务码及抛错前已发生的部分更新和插入调用。调用记录不能证明数据已提交。模拟测试不验证 SQL 返回顺序、锁行为或事务回滚。
