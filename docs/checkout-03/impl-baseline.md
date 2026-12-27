# Phase 0 普通下单基线

业务提交 `8a66990d40ad6f57c142eeff268a9e38a10076d8`，OpenJDK 21.0.13.1，Maven 4.0.0-rc-7。脚本每次启动独立的 `mysql:26.10.0.1`，只映射到回环随机端口，数据在 tmpfs。沿用订单库 guard 验证。测试账号 phase0_asset 仅获积分预订表和用户券表的读写权限，订单账号权限不变。

## 冻结范围

`ecommerce-order/src/test/resources/order-phase1` 的 Git 树为 `0bc7fd8f599f75e1dfc0faee610b12eca1ba6513`，保留 36 份 HTTP 样本、10 份 MQ 样本及路由表，未刷新。OrderBaselineMySqlTest 校验首次 POST、重复 POST、恢复 GET 均返回 HTTP 200 和业务码 200，明细数依次为 0、1、1。沿用其 Outbox 内容和发布序列化断言，区分存储和线上 JSON 类型。OrderCheckoutTransactionTest 保留事务、并发重放、指纹和历史请求断言。

## 旧行为复现

LegacyCheckoutGapMySqlTest 通过真实 Spring 订单代理、MyBatis 和本地 Outbox 执行。每例从空订单、无 PR-GAP、券 901 未使用开始。模拟客户端通过独立自动提交连接写真实表。券操作复用 UserCouponMapper 的条件，释放参数从回滚后实际提交的 coupon-release 载荷取出。下表的通过表示复现了旧缺陷。

|注入顺序|订单和事件|资产结果|
|---|---|---|
|A1 预订提交后抛异常，丢失成功响应|订单、明细、创建和放券事件均为 0，恢复报 40010001|200 分仍 RESERVED，释放 0 分，券未绑定|
|A2 双端成功，place 返回，独立连接仍看不到订单，外层标记回滚|订单、明细、创建事件均为 0，恢复报 40010001，放券事件 1 条|200 分仍 RESERVED，券仍绑定，执行消息中的释放后更新 1 行|
|A3 use 超时，先执行释放，再执行滞留的 use|无单，无创建事件，恢复报 40010001|释放更新 0 行，随后核销 1 行，券绑定缺单的单号|
|A4 首次 use 未执行即超时，同键重试成功，再执行首次释放|重用原单号，创建事件 1 条，恢复仍引用券 901|迟到释放更新 1 行，有效订单失去券绑定|

这些断言只描述旧路径。未运行真实会员积分批次和余额逻辑、券服务、Feign 网络或 RocketMQ 消费者。未注入 JDBC 提交断连、杀进程、重启扫描或验证最终收敛。未验证 v2 裁决，不据此关闭 BUG-07-002 或放行灰度。

## tests

- 修改前执行 `scripts/test-order-phase1-mysql.sh -- mvn -B -ntp -pl ecommerce-order -am -Dtest=OrderCheckoutTransactionTest,OrderBaselineMySqlTest -Dsurefire.failIfNoSpecifiedTests=false test`，退出 0，35 项通过，无跳过。
- 修改后执行 `scripts/test-order-phase1-mysql.sh -- mvn -B -ntp test`，退出 0，BUILD SUCCESS。汇总 `*/target/surefire-reports/TEST-*.xml` 共 1407 项，失败、错误、跳过均为 0。订单模块 342 项，其中新增 4 项见 `ecommerce-order/target/surefire-reports/TEST-com.ecommerce.order.baseline.LegacyCheckoutGapMySqlTest.xml`。构建产物仅在本地保留。
