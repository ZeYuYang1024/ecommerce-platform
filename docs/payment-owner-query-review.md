# 买家支付查询归属审查

设计 A 结论为可行。7fec00d 与 748f041 的支付主代码和 RefundLedgerMySqlTest 一致。PaymentController 在 /api/v1/payment 下的 GET `/{orderNo}` 和 `/orders/{orderNo}` 都将 X-User-Id 与路径单号传给 PaymentServiceImpl.queryByOrderNoForUser。真实查询要求 `user_id = ? AND order_no = ?`。他人订单和缺失订单均无匹配，requirePayment 在 selectOne 返回 null 时抛出 BusinessException，错误为 PAYMENT_NOT_FOUND（50010001，支付记录不存在）。

本地 PaymentServiceImplTest 模拟任意 wrapper 返回 null。远端 PaymentUserQueryTest 还捕获并校验两项等值条件及绑定，控制器测试模拟服务。两者均未用真实 mapper 验证数据隔离。

按 [既有建表流程](checkout-03/impl-payment.md) 在新建 mysql:8.4 容器的 payment_test 实测，依次导入 docs/init.sql 第 313–344 行、2026-05-28-transactional-outbox.sql 和 2026-12-27-checkout-payment.sql，六表齐全。701 持 A、702 持 B 时，701 查 B 和缺失单均为零行。容器仅映射随机回环端口，已删除。夹具每例删除触发器并清空五表，PAYMENT_TEST_PORT 只可取自本轮临时容器，禁止指向已有库。

建议仅在新增用例内把 B 的买家从 701 改为 702，保留公共初始化。双方查本人应精确核对买家、订单号和支付号，互查及查缺失单应断言同一业务错误。漏买家条件会返回他人记录，漏单号条件会返回本人记录。本次仅验证建表和 SQL，Java 异常路径据源码核实。
