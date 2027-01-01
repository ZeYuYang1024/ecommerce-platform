# 订单侧退款跨页核账独立审查

**结论为可行，建议按 B、C 增加订单单元测试。** 本地核对 cad0c0a2、da2fe1a2 和审查时 HEAD 的 Git 树均为 `d5dcc3d5361d663268bf5fea96aba047aec0f5b1`。无需改生产代码。验收时应区分收页失败和最终核账失败，两者的副作用不同。

## 现有覆盖与缺口

- 订单模块 `CheckoutV2MySqlTest` 第 438–448 行已有倒序事件和重复核账，支付桩每次都从空游标返回终页。它验证持久化结果，无法证明跨页重复只调用一次售后，或后页出错能阻止首页提交。
- 订单 `CheckoutRefundConsumerTest` 覆盖首请求和续页编解码，支付 `CheckoutRefundControllerTest` 与 `RefundLedgerPageTest` 覆盖授权、参数和游标生成。公共 `CheckoutV2Test` 已测集合匹配、缺失及重复证据。新增测试聚焦 `RefundRecovery.reconcile` 如何串联这些步骤，无需重测 HTTP、反向扫描或数据库幂等。

## 必要修正与验收

1. 直接构造 `RefundRecovery`，使用真实 Jackson 3 `JsonMapper`，给私有 token 注入 32 个 ASCII 字母，避免 `CheckoutV2.authorized(token, token)` 提前失败。用真实合法的 Outcome 序列化后作为指定订单的 JDBC 查询结果。完全重复项复用同一证据，冲突项只改非空 originalMessage，异单项用新退款号，分别隔离两个拒绝条件。
2. 支付桩逐次核对 token、订单、游标和 100，越界立即抛 AssertionError，结束后核对总次数。每次取页时检查售后和 JDBC 尚无调用。成功路径再按顺序核对每个唯一证据的 verifiedRefund 和最后一次指定订单查询，检查无额外交互。累计额取互异值，安排单笔金额顺序与累计额顺序不同。仅打乱输入仍可能碰巧按 HashMap 遍历顺序通过，须用隔离副本移除排序确认测试会失败。
3. 首页面含有效证据。次页同号冲突、异单、业务码非 200 各应请求两次。非相邻环按空游标、A、B 请求三次，第三页返回 A，应在第四次请求前失败。四例均断言 IllegalStateException 和售后、JDBC 零交互。冲突变异只移除同号不等判断，确认冲突用例能检出。
4. 最终不符用例只替换 Outcome 中一个退款号，保持总额、用户、实付和全退标志一致。断言完成有序售后调用及读取后才抛出 `Payment evidence set mismatch`。当前实现没有在提交前做最终集合比对，模拟调用无法证明事务回滚。收页阶段的保护也不涵盖支付端提前返回终页或持续生成新游标。

本审查仅静态核对本地源码、测试和 Git 基线。离线 Maven、隔离变异与原版复测由新增测试的实现任务验证。
