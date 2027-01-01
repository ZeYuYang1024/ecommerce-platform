# 商家结算隔离审查

本地 7fec00d 与 origin/master 221e4e9 的以下三个结算文件逐一比对，内容一致。两条查询已有过滤，现有测试无法发现过滤被删。

## 代码依据

路径相对 ecommerce-payment/src/{main,test}/java/com/ecommerce/payment/。

- main 下 service/impl/SettlementServiceImpl.java 第 150–161、221–228 行将 merchantId 传给 orderClient.listOrderNosByMerchant。订单列表为空或调用抛异常时直接返回空页。支付和退款分别按订单号集合与状态取数。
- test 下 controller/MerchantSettlementControllerTest.java 第 45–53 行模拟结算服务，仅能验证入口传参。service/impl/SettlementServiceImplTest.java 第 160–180、203–220 行用单订单和任意 wrapper 匹配固定结果，只检查日期、净额或状态文案。漏掉任一订单限制仍可通过，实际汇总可能混入其他商家的收入或退款。漏掉状态限制也可能计入不符合条件的金额。

## 回归设计可行

默认单测可模拟订单客户端与 mapper，调用真实 listByMerchant 并核对商家 ID。参考 test 下 service/impl/PaymentServiceImplTest.java 第 102、545 行，为 Payment 和 Refund 分别初始化表元数据，捕获两次 selectList 的实际 wrapper。先生成 SQL 片段，再按各谓词占位符查参数表，忽略编号和顺序，逐条核对完整条件。

- 支付要求 `order_no IN (全部指定订单) AND status IN (1, 3)`。
- 退款要求 `order_no IN (全部指定订单) AND status = 1`。

至少使用两个不同订单号，检查值和数量，拒绝额外 OR 分支。仅核对参数全集无法证明字段绑定正确。空列表和远程异常分别断言空页且两个 mapper 均未调用。失败码携带数据的语义留待另评。

本次仅静态审查。后续可在临时副本分别删除支付、退款的订单限制，确认对应测试各自失败，恢复后复测。此方案覆盖查询构造，无法验证上游订单归属或数据库执行结果。
