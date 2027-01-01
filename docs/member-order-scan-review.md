# 会员订单扫描回归审查

基线为本地 origin/master 的 c4d243bb。主任务已通过 `inherit t-11452777` 对齐 `c4d243bb`。本次仅静态审查。建议补充公开方法 scanOrders() 的 MySQL 集成测试，优先验证失败后仍能扫描后续订单，以及各路独立推进。账务结果继续由现有生命周期测试验证。

## 现有证据与缺口

在 ecommerce-member 的 checkout 包中，MemberLedgerTest.lifecycle 第 247、267、294 行调用 scanOrders，验证 early 消息清除和成长值、nullExpiry 消耗与 late 释放、201 个不同 batch 订单三轮后清空。最终清空无法证明同单去重、严格排除不合格行、失败计数或每轮游标位置。6bbdc3d3 的 MemberRefundScanTest 覆盖 scanRefunds 的过滤、翻页和重试，可复用连接与恢复方式。它没有验证订单扫描对 refund 的隔离。

CheckoutDriver.java 第 284–340 行按 event、legacy、branch、finance 顺序分别读取游标，NULL 按空串查询，按 order_no 严格大于游标升序取至多 100 单。advance 用 lane 和旧位置的 MySQL 空值安全比较做条件更新，scanned 累加尝试数。单实例断言不覆盖并发条件更新冲突。

## 可执行的夹具与断言

参照 docs/sql/migrations 下的 2026-06-02-member-phase2a-init.sql 和 2026-12-27-checkout-member.sql。使用不同路标识、随机前缀和定宽数字后缀，订单号不超过 32 字符。每路预置不同的非空游标和非零计数，在游标之前和相等处各放一条合格记录，以下样本均在游标之后。反例夹在正例之间或末尾，逐路比对有序调用列表，保留重复次数。

| 路与表 | 应尝试 | 应排除及约束 |
| --- | --- | --- |
| event / checkout_wakeup | 同单两条不同 event_type，payload 用 {}，再加另一单，共尝试两单 | DISTINCT 按订单去重，不按消息 id 计数 |
| legacy / points_reservation | RESERVED 且 checkout_key 为 NULL，expired_at 可为 NULL | 分别放 RESERVED 有键、CONSUMED 无键、RELEASED 无键。显式给唯一 id、reservation_no、idempotency_key，填 user_id、scene_type、reserved_points。同单同场景唯一，测试 DISTINCT 须用两个不同场景 |
| branch / checkout_branch | HELD 和 SPENT 各一单 | ABORTED。branch_key 和 order_no 分别唯一，填 user_id 和 identity_json={} |
| finance / member_order_finance | (applied_revision, fully_refunded) 为 (1,0)、(2,0) | (0,0)、(1,1) 分别隔离两个谓词，可加 (-1,0) 区分非零与正数 |

用 MockEnvironment 配置 checkout.v2.tokens.member-order-source，模拟 CheckoutOrders.source(order, token)。在 Answer 入口记录订单，正常返回 Result.ok 包装的同号 Origin.V2、Phase.REGISTERED、intentId 非空、decision 为 null 的 Source，使 replay 在第 214–217 行提前返回，保留记录供下一轮扫描。CheckoutV2.Source 构造器要求 V2 的 ACCEPTED 阶段已有决策，传入空决策会在构造时失败。指定故障单始终抛 IllegalStateException。调用后在测试线程核对参数、调用和数据库状态，避免把桩配置错误当作预期失败。只调用 scanOrders，比较 refund 的 position_key、scanned、updated_at 全部不变。

## 预算、推进与重试

每路查出页面后独立开始两秒计时。每单 replay 即使抛 RuntimeException 也计一次，随后检查预算。不要用 sleep 或固定轮数断言吞吐。

1. 先用各路只有一个游标后正例的组合，令 event 首单失败。同次调用仍须看到其余三路，四路各加一并回到 NULL。单独验证空页清空旧位置且计数不变。
2. 多单用例按路隔离。以 A、B、C 为例，A 持续失败，B、C 正常。每次调用必须得到剩余期望序列的非空前缀，计数增量等于实际调用数。若只处理部分页面，位置必须为最后尝试单，下一轮从其后继续。完整消费不足 100 单的页才回到 NULL。最多三次覆盖三单。下一轮必须再次尝试 A，回绕用例从 NULL 起步，避免旧游标前样本干扰。用同一规则检查表中各路，不把第二圈混入第一圈。
3. 可用恰好 100 个不同订单补充分页边界。若首次尝试满 100 单，位置须保留第 100 单，下一次空页归 NULL。若预算提前耗尽，按剩余数量重新判定短页。此路径不能声称验证了整页分支。

## 隔离与验收建议

最终采用一次性本地 MySQL 库 ecommerce_member，按 MemberRefundScanTest 设置数字 MEMBER_DOCKER_PORT，串行执行。MemberOrderScanTest 每个用例用 DataSourceTransactionManager 开启事务，在事务内隔离先前的账本夹具，结束时回滚，恢复原有数据和扫描进度。随机前缀无法限制扫描 SQL 的全表候选范围。

原审查建议将 MemberLedgerTest 放在最后或另建库运行，并手动删除样本、恢复五路游标、计数和时间戳。最终实现通过事务回滚完成隔离，无需依赖上述执行顺序或手动清理。

后续检查新测试、MemberRefundScanTest 和 MemberLedgerTest 的 Surefire 报告，要求实际执行且零跳过。可在一次性副本分别移除 event DISTINCT、legacy 空键条件、branch 的 SPENT、finance 全退过滤，确认对应列表断言失败，再还原复测。未执行数据库测试或变异，本审查不涉及生产环境。
