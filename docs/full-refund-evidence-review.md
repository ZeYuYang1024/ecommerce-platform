# 全额退款事实查询独立审查（A）

对比 origin/master（64eee90）与本地（7fec00d），ecommerce-payment/src/main 无差异。仅静态审查，未连接服务或生产环境。

## 查询与消费

- RefundLedger.java:92 的 fullRefundNo 要求已有事务。关闭时直接返回 null。开启时从 checkout_refund_evidence 查询 refund_no，依次绑定订单号、支付号，限定 refund_type='FULL'。零行返回 null，单行返回该号，多行抛出 IllegalStateException("Multiple full refund facts")。
- PaymentServiceImpl.java:219、304 在非手工售后与补偿路径复用已退清记录（支付状态 3、余额为零、成功历史非空）。249–260 行按支付 ID 取成功退款，按 ID 降序排列。有事实号时精确匹配，缺失则抛出 "Missing full refund"。账本缺席或查询返回 null 时取首项。
- 高风险在于开启后零行也会回退。跨节点 ID 顺序不能保证完成顺序，若部分退款 ID 更大，售后结果或补偿可能关联错误退款号。遗漏订单、支付或 FULL 条件也可能引入无关事实，造成错选或异常。

## 覆盖缺口与建议

两版均无 Java 测试直接调用 fullRefundNo。RefundLedgerMySqlTest.partialThenFullAndMultipleLinks 调高部分退款 ID 后验证补偿和售后关联，提供间接覆盖，但依赖 PAYMENT_TEST_PORT。本地新增的尝试判重与来源校验测试未锁定这条 SQL 或返回行数契约。

建议 B/C 用真实构造器和模拟 JdbcTemplate，在启动检查后清除交互记录。断言关闭时无业务查询，开启时仅归一化 SQL 空白，核对 String.class、两个不同的绑定值及顺序。覆盖零行、单行和多行，校验异常类型及消息，防止 LIMIT 1 掩盖冲突。另行评估开启后缺证据的回退策略，补测历史首项与事实号不一致及事实号无匹配。本轮保留运行逻辑，离线单测不验证事务代理或真实数据库行为，不能据此放量。
