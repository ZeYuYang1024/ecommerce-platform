# 退款奖励积分扣回审查

本地对比 7fec00df 与 origin/master（414e8138），会员模块的 PointsServiceImpl 和 RefundCompensationServiceImpl 两个实现相同。建议只补服务单测，重点验证累计目标转为本次差额后，余额、原批次和新流水使用同一差额。

## 调用与缺口

- OrderRefundedConsumer:33 和 MemberInternalController:56 调用 compensate，MemberOrderPaymentService:43 调用 settlePendingPartialRefund，MemberLedger:215 调用 applyVerified。三条路径汇入 RefundCompensationServiceImpl.applyBenefits。
- RefundCompensationServiceImpl:167–171、194–197 按 `ORDER:<订单号>:EARN` 查奖励，有记录才调用 reverseEarn。全退目标为原奖励，部分退款目标为原奖励乘累计退款额除以实付额，向下取整。键 `ORDER:<订单号>:EARN_REVERSED:<目标>` 保留累计目标。
- 两版 RefundCompensationServiceImplTest:113、128、144 仅验证 mock 调用或跳过。414e8138 另有 PendingPartialRefundTest:100 验证目标 25 和键，7fec00df 缺此类。两版 PointsServiceImplTest 均未直接调用 reverseEarn。

## 建议回归用例

PointsServiceImpl:254–289 按原流水 ID 汇总 REFUND/SPEND 历史，按 `EXPIRE:<原ID>` 查过期额。用真实服务和 mock mapper，固定原奖励 100、历史 10 + 15、档案余额 120。

| 累计目标 | 过期额 | 原消耗 | 本次扣回 | 新余额 | 新消耗 |
| --- | --- | --- | --- | --- | --- |
| 60 | 无记录 | null | 35 | 85 | 35 |
| 100 | 30 | 80 | 45 | 75 | 100 |

- 捕获档案更新，核对 ID 和版本条件、`available_points = available_points - 差额` 与 `version = version + 1`。验证 updateById 更新原批次，插入流水具有新 ID、原用户、差额、扣后余额、REFUND、订单号、SPEND、传入业务键和 reversalOfTxId。第二例键尾仍为 100。
- 目标 25 和 20 分别覆盖差额为零和负数，均不查档案、不写入。正差额下缺档案应报 10020001，档案更新返回 0 应报 10020007，均不改变原批次、不写流水。
- 离线联跑 PointsReverseEarnTest、PointsServiceImplTest、RefundCompensationServiceImplTest 和可用的 PendingPartialRefundTest。mock 返回值不能证明数据库筛选、并发行为或事务回滚。删除新增测试类即可撤回测试改动。
