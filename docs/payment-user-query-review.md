# 买家支付查询隔离独立审查

**计划 A 核实通过，建议按 B、C 补回归。** 本地对比 `7fec00d` 与 `origin/master`（`02d369b`），支付模块生产代码和 `PaymentServiceImplTest` 一致。

两版 `PaymentController` 的 GET `/{orderNo}` 和 `/orders/{orderNo}` 均将 `X-User-Id` 与路径订单号传给 `queryByOrderNoForUser`。`PaymentServiceImpl` 第 149 行起已用 AND 组合两个等值条件。控制器测试模拟服务，服务测试第 447–452 行对任意 wrapper 返回 null，仅验证 `PAYMENT_NOT_FOUND`。删除任一条件仍能通过该用例。

可复用现有测试的 `TableInfoHelper.initTableInfo` 初始化方式，调用真实服务并捕获 `selectOne` 的 wrapper。先生成 SQL 片段，再按各列占位符查绑定值，验证 `user_id` 与 `order_no` 以 AND 等值约束，避免固定编号和顺序。用两组不同输入覆盖命中 VO 和未命中错误码，在临时副本分别删去单个条件验证测试会失败。此方案无需外部服务，验证范围止于查询构造和服务返回值。
