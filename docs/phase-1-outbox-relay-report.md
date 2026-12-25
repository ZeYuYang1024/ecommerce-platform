# 候选方案 01 · 统一 Outbox Relay · Phase 1 执行报告

Phase 1 范围为现有 OutboxService、七个旧 Publisher 和验收测试。以 `33f5c6b9e09f54bea2c421a4fc26245c43f3ce0d` 的工作区为基线。Phase 0 设计把严格的 RocketMQ 返回值检查排在适配器阶段，本次授权明确要求旧 Publisher 同步执行，因此七个入口都在 Phase 1 检查 `SendResult`。沿用现有表、topic、payload、消费者、调度配置、管理端路径和事务。实现停在 Phase 1。 [设计文档](design-01-outbox-relay.md) · [Phase 0 执行报告](phase-0-outbox-relay-report.md)

## 1. 实际修改文件

| 模块 | 生产文件 | 测试和配置文件 |
|---|---|---|
| common | 修改 `OutboxService.java`、`OutboxServiceImpl.java`；新增 `OutboxLease.java`、`OutboxPersistenceException.java`，均在 `src/main/java/com/ecommerce/common/outbox/` | 修改 `OutboxServiceImplTest.java`；新增 `OutboxServiceMySqlIntegrationTest.java`，均在对应测试包。 `pom.xml` 增加 test scope 的 MySQL Connector/J |
| order | `OrderOutboxPublisher.java` | `OrderOutboxPublisherTest.java`、`AdminOrderControllerValidationTest.java` |
| payment | `PaymentOutboxPublisher.java` | `PaymentOutboxPublisherTest.java`、`AdminPaymentControllerValidationTest.java` |
| inventory | `InventoryOutboxPublisher.java` | `InventoryOutboxPublisherTest.java` |
| warehouse | `WarehouseOutboxPublisher.java` | 新增 `WarehouseOutboxPublisherTest.java` |
| logistics | `LogisticsOutboxPublisher.java` | 新增 `LogisticsOutboxPublisherTest.java` |
| merchant | `MerchantOutboxPublisher.java` | 新增 `MerchantOutboxPublisherTest.java` |
| product | `ProductOutboxPublisher.java` | 新增 `ProductOutboxPublisherTest.java` |
| docs | 本报告 | |

## 2. 核心接口和实现差异

`OutboxLease` 是不可变 record，存储消息 ID、整秒截止时间和领取时计数。 `markSending(OutboxMessage)` 返回 `Optional<OutboxLease>`，只在 UPDATE 命中一行时返回租约，原候选对象保持原样。三个完成方法都接收该 lease 并检查实际影响行数。内部使用包级 `Clock` 构造器，默认仍取 JVM 本地时钟；应用比较值与截止/重试时间统一到现有 SQL 列的秒精度。 [OutboxLease](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxLease.java) · [OutboxService](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxService.java)

`OutboxServiceImpl` 仅在 mapper 调用边界包装 Spring `DataAccessException` 和 MyBatis `PersistenceException`，保留操作名和原因。组装参数、序列化以及其他程序异常按原异常传播。旧 Publisher 的解码/发送异常继续沿用现有可重试策略，接收失败状态或成功状态的 DB 更新在发送 try 之外执行。 [OutboxServiceImpl](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxServiceImpl.java) · [OutboxPersistenceException](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxPersistenceException.java)

## 3. 状态 UPDATE 和 CAS

以下为 MyBatis-Plus 所生成条件更新的等价 SQL。各 `?` 由 SQL 参数绑定；涉及业务筛选条件的部分复用原 wrapper。

```sql
-- 领取，deadline 在应用内计算为整秒当前时间 + 120 秒
UPDATE message_outbox
SET status = 1, next_retry_at = ?
WHERE id = ? AND status = ? AND status IN (0, 3, 1)
  AND retry_count = ? AND next_retry_at = ? AND next_retry_at <= ?
  AND retry_count < max_retry_count;

-- 已确认发送
UPDATE message_outbox
SET status = 2, last_error = NULL
WHERE id = ? AND status = 1 AND next_retry_at = ? AND retry_count = ?;

-- 可重试失败，Java 根据领取计数计算新计数及退避截止
UPDATE message_outbox
SET status = 3, retry_count = ?, last_error = ?, next_retry_at = ?
WHERE id = ? AND status = 1 AND next_retry_at = ? AND retry_count = ?;

-- 永久失败，设置为该行的配置上限
UPDATE message_outbox
SET status = 3, last_error = ?, next_retry_at = ?, retry_count = max_retry_count
WHERE id = ? AND status = 1 AND next_retry_at = ? AND retry_count = ?;

-- 单条人工恢复
UPDATE message_outbox
SET status = 0, retry_count = 0, last_error = NULL, next_retry_at = ?
WHERE id = ? AND status IN (0, 3);
```

批量恢复使用同一组 SET，带原过滤条件及 `LIMIT 1..100`。请求状态缺省时限定 PENDING/FAILED；显式 0/3 只选对应状态；显式 1 加 `next_retry_at <= 应用时钟`；2 和其他状态在生成更新前拒绝。单条恢复仍只允许 PENDING/FAILED。状态更新使用 `LambdaUpdateWrapper.set` 绑定 SQL NULL，`updated_at` 沿用既有 DDL 的自动更新。旧计数 0/1/8/19 的 Java 退避仍为 5/10/300/300 秒。 [状态更新与人工重试](../ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxServiceImpl.java)

## 4. 七个 Publisher 适配结果

order、payment、inventory、warehouse、logistics、merchant、product 全部先领取再发送，并将本次返回的 lease 传给写入路径。收到 `SEND_OK` 才调用 `markSent`。刷盘超时、从节点超时/不可用、空结果或空状态都走 `markFailed` 并写入未确认原因。 `markSent` 影响 0 行时记租约未匹配；遇到持久化异常时异常继续传播，两种情况均不会调用 `markFailed`。同样检查失败状态更新的 CAS 结果。

七个入口保留各自 topic 到 payload DTO 的映射。order/payment/inventory 现有默认分支、warehouse/logistics/product 的未知 topic 失败分支、merchant 领取前的未知 topic 跳过都保留。统一的毒消息处理属于后续阶段。 [order 示例](../ecommerce-order/src/main/java/com/ecommerce/order/outbox/OrderOutboxPublisher.java) · [merchant 示例](../ecommerce-merchant/src/main/java/com/ecommerce/merchant/outbox/MerchantOutboxPublisher.java)

## 5. 真实 MySQL 与并发验收

使用单独启动的 MySQL 26.10.0 容器，临时文件系统、随机映射回环端口、独立数据库 `outbox_phase1_test` 和独立账户。初始化只将现有迁移脚本加载到这个临时库。测试入口校验 JDBC 地址是回环地址、库名完全匹配，并通过 `SELECT DATABASE()` 二次确认后才清理测试行。现有 `ecommerce-mysql` 与业务库未参与写入。

复现命令如下，`outbox_phase1_local` 是仅用于临时容器的测试口令。

```bash
phase1_mysql=$(docker run --rm -d -p 127.0.0.1::3306 \
  --tmpfs /var/lib/mysql:rw,size=1g \
  -e MYSQL_RANDOM_ROOT_PASSWORD=yes -e MYSQL_DATABASE=outbox_phase1_test \
  -e MYSQL_USER=outbox_phase1 -e MYSQL_PASSWORD=outbox_phase1_local mysql:26.10.0.1)

# 容器完成初始化后，确认使用 TCP 能连接该数据库。
docker exec "$phase1_mysql" sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql --protocol=TCP \
  --host=127.0.0.1 --user="$MYSQL_USER" --database="$MYSQL_DATABASE" -e "SELECT DATABASE(), VERSION()"'

docker exec -i "$phase1_mysql" sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql --protocol=TCP \
  --host=127.0.0.1 --user="$MYSQL_USER" --database="$MYSQL_DATABASE"' \
  < docs/sql/migrations/2026-05-28-transactional-outbox.sql

phase1_port=$(docker port "$phase1_mysql" 3306/tcp | cut -d: -f2)
export OUTBOX_PHASE1_MYSQL_URL="jdbc:mysql://127.0.0.1:${phase1_port}/outbox_phase1_test"
export OUTBOX_PHASE1_MYSQL_USER=outbox_phase1 OUTBOX_PHASE1_MYSQL_PASSWORD=outbox_phase1_local
mvn -B -ntp -pl ecommerce-common -Dtest=OutboxServiceMySqlIntegrationTest test
mvn -B -ntp -fae clean test
mvn -B -ntp -Dmaven.test.skip=true package
docker stop "$phase1_mysql"
```

独立 MySQL 命令 **20 个通过，0 失败、0 错误、0 跳过**。其中并发用例重复 10 次。两个独立 OutboxService 实例在同一行读取完成后通过 `CyclicBarrier` 放行，使用各自线程的数据库会话竞争，10 次均只有一个领取成功。测试使用固定 Clock 验证不到期不回收、到期时可回收、新租约写入精确到秒，旧租约三个完成方法及错误 ID、错误计数的更新均为 0 行。超过截止且无人重领时，原持有者仍可完成。

其余用例覆盖四档退避、完成和人工恢复的 SQL NULL、永久失败使用行内重试上限、单条和批量恢复耗尽行、活跃 SENDING/SENT 不可重置、无匹配零行、实际 MySQL 约束异常，以及回拨叠加人工重置的租约身份重复。 [MySQL 集成测试](../ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxServiceMySqlIntegrationTest.java)

## 6. HTTP 验收

订单和支付各新增 9 个 MockMvc 用例，使用原控制器与全局异常处理器。两端都实测 SENT/非法状态、limit 0/101 返回 HTTP 400；非法状态和 101 用真实公共服务校验并断言 mapper 未调用。批量合法结果分别断言 HTTP 200、`data=3` 与 `data=0`；持久化异常映射 HTTP 500、`code=500` 和统一错误信息；单条重试继续返回 `data=1/0`。保留现有缺字段测试。 [订单 HTTP 测试](../ecommerce-order/src/test/java/com/ecommerce/order/controller/AdminOrderControllerValidationTest.java) · [支付 HTTP 测试](../ecommerce-payment/src/test/java/com/ecommerce/payment/controller/AdminPaymentControllerValidationTest.java)

## 7. 测试、全仓构建与基线对照

Maven 4.0.0-rc-7，Java 21.0.13.1。本次执行机器上的原始日志位于 `/tmp/ecommerce-outbox-phase1.Xor7pd/`。

| 实际执行 | 最终结果 |
|---|---|
| Phase 0 定向 selector 加订单/支付 Admin Controller ValidationTest | **429 通过**，0 失败、0 错误、0 跳过。与 Phase 0 的 335 相比，原 selector 多 63 个实例，额外选入两组 HTTP 测试的 31 个实例（13 个既有、18 个新增）。 |
| `mvn -B -ntp -pl ecommerce-common -Dtest=OutboxServiceMySqlIntegrationTest test` | **20 通过**，0 失败、0 错误、0 跳过，日志 `mysql-accepted.log`。 |
| `mvn -B -ntp -fae clean test` | **1,054 通过**，0 失败、0 错误、0 跳过，含真实 MySQL 的 20 个实例；比 Phase 0 增加 101 个。根项目和 21 子模块成功，日志 `full-test-accepted.log`。 |
| `mvn -B -ntp -Dmaven.test.skip=true package` | **通过**，根项目和 21 子模块打包成功；该命令按设计跳过测试编译与执行，日志 `package-accepted.log`。 |

新增实例按范围计数：

- 公共服务测试净增 3 个实例，覆盖拒绝非法批量状态、租约构造约束及异常边界；改造了领取、完成 CAS 和清理字段的既有断言。该类共 15 个实例。
- 七个 Publisher 净增 60 个实例。每个 Publisher 新增拒绝无租约发送、五种未确认响应、已确认后完成返回 false 或抛持久化异常；原先没有 Publisher 测试的仓储、物流、商家和商品各补一个成功分支。七类合计 68 个实例。Phase 0 报告将库存 Publisher 的旧测试数记为 3，实际基线是库存 2 个、订单 3 个、支付 3 个，共 8 个，Phase 0 命令总数 335 不受影响。
- 订单/支付 HTTP 净增 18 个实例，真实 MySQL 新增 20 个实例。全仓相对 Phase 0 的 953 合计应增加 101 个实例。

实施中的失败均保留日志。新增回归先在原实现复现了 SENT 的非法批量重试与刷盘超时误判（`red-retry.log`、`red-mq.log`）。MySQL 测试初次编译使用了错误的 factory 包名；更正后，测试夹具因先注册 mapper 才配置全局自动填充，让 `created_at` 未填充，在预跑及第一次全量命令各导致 12 个集成实例报错，依赖 common 的模块在那次 reactor 中被跳过。换成先构建并配置 factory、再注册 mapper 后，独立 MySQL 重跑通过。最终验收以修正后的日志为准。

## 8. 风险及技术债

- 秒级截止不是独立的租约代际标识。真实 MySQL 测试复现，在应用时钟大幅回拨且两次人工重置的组合下，旧租约截止秒和重试计数都可能复用。部署须统一同库节点固定偏移时区与 JDBC 映射并限制时钟漂移，避免墙钟跳变。正常领取到完成预算 D 与节点最大时钟误差 S 应满足 `D + 2*S + 1s < 120s`。目标部署的实际时钟及负载未测。
- RocketMQ 未确认时 Broker 可能已接收，成功发送后 DB 完成更新也可能失败或丢 CAS，重领后可以重发。Phase 1 保留至少一次投递和现有消费方幂等假设。未向真实 Broker 发送测试消息，也未运行购物/退款回放等写业务数据的端到端用例。
- 订单与支付验证覆盖直接 HTTP 端点，monitor Feign 转发的端到端异常映射未执行。空 Registry、确定性毒消息和旧/新调度互斥仍属于后续授权范围。
- Phase 0 已记录单次 `clean verify` 的 reactor 测试类路径问题。本轮执行 CI 的分步命令，未重跑或修改单次 verify 构建。

## 9. Git 差异和阶段判定

下列 `git diff --stat` 统计使用临时索引纳入新建源码和测试文件，报告自身另计。完整差异可通过 Git 提交查看。

```text
 ecommerce-common/pom.xml                                                                 |   5 +
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxLease.java              |  24 ++++
 .../src/main/java/com/ecommerce/common/outbox/OutboxPersistenceException.java            |  16 +++
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxService.java            |  11 +-
 ecommerce-common/src/main/java/com/ecommerce/common/outbox/OutboxServiceImpl.java        | 142 ++++++++++++++---------
 ecommerce-common/src/test/java/com/ecommerce/common/outbox/OutboxServiceImplTest.java    | 166 ++++++++++++++-------------
 .../src/test/java/com/ecommerce/common/outbox/OutboxServiceMySqlIntegrationTest.java     | 267 +++++++++++++++++++++++++++++++++++++++++++
 .../src/main/java/com/ecommerce/inventory/outbox/InventoryOutboxPublisher.java           |  28 ++++-
 .../src/test/java/com/ecommerce/inventory/outbox/InventoryOutboxPublisherTest.java       | 101 +++++++++++++++-
 .../src/main/java/com/ecommerce/logistics/outbox/LogisticsOutboxPublisher.java           |  30 ++++-
 .../src/test/java/com/ecommerce/logistics/outbox/LogisticsOutboxPublisherTest.java       | 131 +++++++++++++++++++++
 .../src/main/java/com/ecommerce/merchant/outbox/MerchantOutboxPublisher.java             |  33 +++++-
 .../src/test/java/com/ecommerce/merchant/outbox/MerchantOutboxPublisherTest.java         | 131 +++++++++++++++++++++
 ecommerce-order/src/main/java/com/ecommerce/order/outbox/OrderOutboxPublisher.java       |  28 ++++-
 .../src/test/java/com/ecommerce/order/controller/AdminOrderControllerValidationTest.java | 106 +++++++++++++++++
 ecommerce-order/src/test/java/com/ecommerce/order/outbox/OrderOutboxPublisherTest.java   | 108 ++++++++++++++++-
 ecommerce-payment/src/main/java/com/ecommerce/payment/outbox/PaymentOutboxPublisher.java |  28 ++++-
 .../test/java/com/ecommerce/payment/controller/AdminPaymentControllerValidationTest.java | 106 +++++++++++++++++
 .../src/test/java/com/ecommerce/payment/outbox/PaymentOutboxPublisherTest.java           | 108 +++++++++++++++--
 ecommerce-product/src/main/java/com/ecommerce/product/outbox/ProductOutboxPublisher.java |  30 ++++-
 .../src/test/java/com/ecommerce/product/outbox/ProductOutboxPublisherTest.java           | 131 +++++++++++++++++++++
 .../src/main/java/com/ecommerce/warehouse/outbox/WarehouseOutboxPublisher.java           |  30 ++++-
 .../src/test/java/com/ecommerce/warehouse/outbox/WarehouseOutboxPublisherTest.java       | 131 +++++++++++++++++++++
 23 files changed, 1711 insertions(+), 180 deletions(-)
```

**满足 Phase 1 验收标准。** 隔离 MySQL 容器已移除。无生产数据库迁移或业务数据写入。工作停在 Phase 1。
