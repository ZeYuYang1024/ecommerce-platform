# A 会员支付权益结算审查

**结论：可行，已有部分间接覆盖，仍缺服务级回归测试。** 7fec00df 与 origin/master（8135f836）的 MemberOrderPaymentService 和 MemberLedgerTest 分别逐字相同。

- MemberLedgerTest.lifecycle 依赖 MEMBER_DOCKER_PORT，通过旧订单扫描和消息重放验证成长值未重复增加、预占被消费。账本退款场景未直接验证全退后再次收到支付时的服务调用顺序。
- 仅后者有 OrderPaidConsumerTest，模拟支付权益服务，验证分流、状态过滤、调用和异常传播，未执行 confirmPayment 内部分支。

建议直接构造真实服务并模拟六个构造依赖。优先验证先锁单再查全退，全退后连预占都不查询。非全退时仅 RESERVED 确认预占，核对预占号及 ORDER:<订单号>:SPEND；12.99 元分别奖励 12 积分和成长值，核对用户、ORDER 来源、订单号与同前缀的 EARN、GROWTH 键，最后结算待处理部分退款。无预占或已确认时跳过确认，低于一元仍结算但不奖励。确认异常须原样抛出且停止奖励和结算。

本次仅静态审查。模拟测试可验证调用顺序和参数，无法证明数据库幂等、并发锁或事务回滚。
