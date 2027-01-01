# 平台日结查询审查（7fec00d）

**结论** 平台查询符合计划 A 核查的日结口径，现有测试漏检查询回归，建议按 B 补测。

- `SettlementServiceImpl.generateSettlement`（第 57–92 行）仅取状态 1、3 的支付，按 paid_at 归日，仅当 paid_at 为空才按 created_at 归日。退款取状态 1，按 created_at 归日。三个时间窗口均含当日零点、排除次日零点。
- `SettlementServiceImplTest`（第 61–74、226–249 行）用 `any(LambdaQueryWrapper.class)` 返回预筛数据。去掉空值保护会让跨日支付在创建日和支付日各计一次，退款上界改为含等号会让零点退款计入相邻两天。两处变更都不会改变模拟返回值。

**可行性** 根 POM 仅管理 H2 版本，支付模块未声明内存库。可用现有 JUnit 和 Mockito 固定历史日调用真实方法，捕获两个 selectList 的 wrapper。参照 `PaymentServiceImplTest:102` 初始化 Payment 和 Refund 元数据，先调用 getSqlSegment()，再按占位符关联实际绑定值。归一化后核对状态、AND/OR 分组、空值保护及各列上下界，避免写死参数名。计划 C 的两项变异验证待补测后执行。
