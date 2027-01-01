# 订单通知失败重试独立审查

**结论：计划可行，建议进入测试实现。** 本次仅静态核查，未启动数据库或执行变异。范围限于订单侧 `NOTIFY_MEMBER`。

## 覆盖与入口

`CheckoutV2MySqlTest.olderAckLeavesNewerRevisionPending` 验证旧回执保留新版本待发，`expiredAckAfterFence` 验证过期写入未推进回执。两者均未断言会员调用抛错后新租约是否被旧执行者重置。

复用前者的 V2 签发、下单与会员 mock。每轮手动调用一次 `CheckoutRecovery.scan()`，经 `dispatch → CheckoutDriver.send → deliver`，在事务外的 `Member.notifyOutcome` 回调抛出运行时异常。`send` 调用 `retry` 后重抛，外层 `safe` 捕获，因此应核对调用次数和数据库行。按 intent_id 与 kind 定位，确认回调时已领取有效 RUNNING 租约。

## 验收与变异

- 当前租约失败应回到 READY，领取次数只增一次，回执不推进。用重试前后的数据库时间包围 next_at，按领取后的 attempts 计算指数退避，允许 0 至 2 秒抖动和 300 秒上限。
- 接管分支在回调内用 independentJdbc 更换 owner、递增 epoch，保持 RUNNING，设置未来租期及可辨认的 next_at。确认更新一行并保存快照。抛错后核对状态、租约、次数、next_at、目标版本、已确认版本及 receipt_hash 均未变化。
- 分别将 READY 的 next_at 调到已到期、RUNNING 的租期调到已过期，再扫描并返回匹配回执，验证重新领取、DONE 和回执推进。无需 sleep。
- 仅在 retry 同时去掉 owner、epoch 谓词及对应绑定参数，接管用例应因 RUNNING 被改成 READY 而失败。仅删除一个谓词时另一个仍能拦截双字段变化，该场景不能证明两者各自独立有效。还原后复测并确认运行时代码无差异。

## 隔离与复测

建议从仓库根目录运行 `bash ecommerce-order/test-checkout.sh -Dtest=CheckoutV2MySqlTest -Dsurefire.failIfNoSpecifiedTests=false`。包装脚本复用本地一次性 MySQL 沙箱，注入订单迁移并开启 ORDER_CHECKOUT_TEST=1。OrderMySqlFixture 校验回环地址上的非 3306 端口、库名及沙箱令牌。仅使用本地 Docker，核对订单模块 Surefire 报告中新增及相关用例实际执行、零跳过，避免仅凭 Maven 成功判定通过。
