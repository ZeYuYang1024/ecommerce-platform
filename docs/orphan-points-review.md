# 积分预占过期扫描审查

**结论：可补纯单测。** 本地 `7fec00df` 与本地跟踪的 `origin/master`（`b25c8005`）中，会员模块的 `OrphanPointsReservationJob.java` 文件对象均为 `7f3c0fa7`。分别检索两版 `src/test`，均未找到任务类名、`releaseOrphanReservations` 或 `inspectLegacy` 的直接引用。已有 `PointsReservationServiceImplTest` 不能证明扫描分支与分页正确。

- 用三个 Mockito 替身构造真实任务，直接调用扫描方法。无 driver 时不加 `checkout_key` 条件，仅订单查询返回业务码 404 才调用 `payments.cancel(orderNo)`。用不同的订单号和预占号防止传错参数。成功、其他错误、空响应、查询抛异常均不得取消。误取消可能释放仍有效的预占。
- 反射注入模拟的 `CheckoutDriver` 后必须加 `checkout_key IS NULL`，逐行只调用 `inspectLegacy`。两模式都让首行抛出运行时异常，验证后续行仍处理。有 driver 时全程禁止旧订单查询及直接取消，避免绕过归属校验。
- JDK 21 下初始化 `PointsReservation` 表元数据，捕获并渲染真实 wrapper，按条件核对绑定值。两模式均检查 `RESERVED`、过期时间不晚于同一轮起始时间、ID 升序及 `LIMIT 100`。用两页不连续 ID 和末尾空页验证游标从 0 严格推进至各页末 ID，额外查询立即失败，防止死循环。

本次仅静态审查。wrapper 断言不能证明实际数据库筛选效果，也不能验证 driver 内部归属判断或余额变化。
