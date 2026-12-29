# 普通收银台积分关联写失败审查

基线 `445307f`，仅静态审查。建议补一例普通、无券、使用积分的事务回归。

## 覆盖缺口

`OrderCheckoutImpl.java:211–237` 先把预占号写入内存订单，再调用 `OrderMapper.setPointsReservation`。普通路径捕获运行时异常后从内存订单取号释放。若两步交换，关联写抛错时本地事务仍会回滚，但释放逻辑拿不到预占号。

`OrderCheckoutPointsReservationTest` 已测明细写失败和预占失败，均早于关联写。`OrderCheckoutTransactionTest` 的成功例检查关联更新，用券失败例在更新成功后才触发释放，外层回滚例发生在方法返回后。三者都无法识别上述交换。

## 注入与验收

1. 在 `scripts/test-order-phase1-mysql.sh` 的隔离库中复用 `OrderMySqlFixture.Trace`。同线程设置 `hook`，仅在 `!after && label.startsWith("OrderMapper.setPointsReservation UPDATE ")` 时计数并抛出预先创建的唯一异常，`finally` 中调用 `hook.remove()`。该回调位于记录连接之后、`iv.proceed()` 之前，模拟 Mapper 调用失败，不验证数据库执行 UPDATE 后的行为。沙箱账号没有 TRIGGER 权限，无需改授权或建触发器。
2. 捕获唯一一次预占请求的真实订单号，返回有效的 200 积分预占响应。检查注入恰好一次，`links` 显示关联写与前序插入在同一事务连接，向外传播的异常为注入实例或其框架包装（核对根因实例）。
3. 核对释放总次数为一，路径参数与请求体均使用响应预占号，原因为 `ORDER_CREATE_FAILED`，幂等键为 `release:<真实订单号>:ORDER_CREATE_FAILED`。券客户端零交互。事务退出后执行 `assertCreated(0)` 并核对 `message_outbox` 全表为空，避免只检查 `order-created`。
4. 负对照可临时交换内存赋值与关联写，确认新例因缺失释放而失败，还原后复跑完整类并检查没有跳过。范围限方法体内失败，不推断提交失败或远端实际释放结果。
