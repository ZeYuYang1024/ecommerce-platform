# 03 券通知补建独立审查

建议补测。按 checkout-03/design.md，会员和券通知独立推进。CheckoutLedger.notifyBoth 在结果变更时可推进已有任务，CheckoutRecovery.decisions 只补缺行。CheckoutV2MySqlTest.missingWorkBeyondFirstPageIsRebuilt 用 201 条 ABORT、mask=1 验总数，无法发现券通知漏建、误建或版本回落至默认值 1。

## 数据与断言

按 2026-12-27-checkout-order.sql，checkout_outcome 用不同的 order_no 主键和唯一非空 intent_id（最多 36 字符），revision 为非空 BIGINT，payload 为非空 JSON。建议在空表中直接写下列样本，版本取自列。

| payload | revision | 应新增任务 |
|---|---:|---|
| `{"userCouponId":12}` | 3 | NOTIFY_MEMBER、NOTIFY_COUPON |
| `{"userCouponId":"13"}` | 5 | NOTIFY_MEMBER、NOTIFY_COUPON |
| `{}` | 7 | NOTIFY_MEMBER |
| `{"userCouponId":null}` | 9 | NOTIFY_MEMBER |
| `{"userCouponId":true}` | 11 | NOTIFY_MEMBER |

缺键产生 SQL NULL，显式 null 的 JSON 类型为 NULL，布尔值可识别仅排除空值的错误实现。另加一条整数券、revision=13，预置该券任务为 DONE、target_revision=acked_revision=8、epoch=4，刻意模拟旧版本，仍应新增会员任务 13。

## 隔离与变异

仅在临时本机 MySQL 反射调用 decisions，保持路由和意图为空，避开 dispatch。每次扫描后按 checkout_work 主键 (intent_id, kind) 比对全部九行及各自 target_revision，新行应为 READY、acked_revision=0。再扫一次并核对旧行状态、版本和 epoch 均未变。repair 每类每页 100 行，小样本一页后游标复位。safe 可捕获异常，调用成功不足以证明补建成功。

分别把 decisions 中券通知的谓词改为 true、版本表达式改为 1。前者应多出三条券任务，后者应使两条新券任务版本错误。repair 分页和锁内复查共用谓词，单改一处可能被另一处挡住。每次独立变异并还原，再复测全类。以上为静态审查，未执行测试或变异，未验证并发和实际投递。
