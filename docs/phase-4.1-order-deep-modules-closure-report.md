# 候选方案 07 · Phase 4.1 最终验收缺口收敛

本轮范围为独立审查的 R07-01 至 R07-06。代码增量将清理契约放回实现所在包，补齐 HTTP 行为、架构与实库取证，修订测试入口和发布文档。正式验收共订单 338 项、全仓 1254 项，0 失败、0 错误、0 跳过。原 19 条业务锁等待均匹配到实际请求连接和阻塞连接，另运行一项无关等待负向测试。建议关闭六项验收 Findings，提交候选 07 最终人工 Review。业务历史缺陷与部署验证按本报告保留。

## Git 基线、范围与审查输入

- 启动时分支为 `master`，HEAD 及本地 `origin/master` 指向 `fa4f41fba9da38fd9fd83edf73351834e6b7b741`。暂存区和已跟踪工作区为空，已有未跟踪的独立 Code Review 报告，工作开始前的原件全程保留。无预检提交漂移或生产文件冲突。
- 三个基线各有用途。架构审查为 `33f5c6b`，候选 07 原始行为为 `c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f`，本轮直接基线为 `fa4f41f`。阶段关系为 `3b9fdc9 → 2584a17 → 87bd67f → 6ce7f42 → fcd652b → fa4f41f`。Phase 4 报告产生时列 35 个文件，实际提交还纳入后获授权的 `.openidea/.gitignore`、旧架构 HTML 和 Phase 0 报告，共 38 个文件。
- 第一次工作区修改前先运行隔离脚本四步，原订单 reactor 526／订单 305，网关 reactor 94／网关 36，全仓 1221，订单和全仓各有原 19 个等待观测，均 0 失败、错误和跳过，打包成功。该次证据仍使用旧的全实例等待统计口径。
- 对照设计、Phase 0 至 Phase 4 历史报告、最终总结、独立 Code Review 和 CONTRIBUTING。数据库业务 DDL、枚举、冻结资源、生产配置、POM、CI、其他服务生产代码、common Outbox 与 Publisher 维持基线。所有测试 DML 仅在脚本一次性实例运行。

## 六项 Finding 和关闭证据

| Finding | 原独立审查证据 | 本轮验收及结论 |
| --- | --- | --- |
| R07-01 / P2 | `ShippingEvidenceService` 通过嵌套 ClaimCleanup 回引 fulfillment，两个实际 Java 包环共享该边。 | 调度契约移入证据包。原结构字节码测试红灯，调整后完整包图零循环边。**关闭**。 |
| R07-02 / P2 | 39 个路由注册和 36 个冻结样本不能覆盖全部写入口的请求与响应。 | 下方 39 行矩阵每行有真实 MockMvc 成功/负向证据。新写场景用独立 JDBC 观察状态、占用或 Outbox。**关闭**。 |
| R07-03 / P3 | 原扫描只选择部分本地类和方向，外部基础设施及不成环的逆向边有漏检。 | ASM 扫全量生产 class，规则用真实字节码和 classpath 元数据识别 Mapper/Feign，含方向、DTO 和环的正负验证。**关闭**。 |
| R07-04 / P3 | 原夹具只等全实例 `data_lock_waits` 计数非零。 | 由执行 SQL 的连接取 ID，独立观察者按有方向的连接对取证。19 路径及无关等待负向通过。**关闭**。 |
| R07-05 / P3 | 迟到支付丢失 false 断言，Checkout 使用未注入的 MQ mock 断言。 | 实际代理验证 false 与已提交补偿，保留消费者测试。Checkout 原事件断言继续存在并比对返回单号，禁止直发的证据来自字节码和实库原子性。**关闭**。 |
| R07-06 / P3 | 八处历史源码断链，报告当时的 35 文件及未提交状态未与实际发布区分，README 未说明跳过。 | 历史链接固定至 c4cdfbb，现行依赖图、发布状态和中英文测试入口更新。原审查及历史报告保留。**关闭**。 |

原问题逐项描述见 [独立 Code Review](order-deep-modules-final-code-review.md)，预期语义见 [批准设计](design-07-order-deep-modules.md)。

## 全量字节码架构、迁移与事务

原结构先运行架构专项。在同一版本另提取 Java import 边，从原 77 个生产 Java 文件到现行 78 个文件，共 25 个源码包。订单内部源码 import 边 79 → 78，环与字节码定位一致。17 项测试执行，其中新无环检查按预期失败，实际找到由 `fulfillment`、`fulfillment.evidence`、`service` 组成的环，其他规则通过。等价于 SCC 的判定是逐条跨包边验证其目标能否回到该边的来源。同包引用排除。无 SCC 数据使用硬编码预期。出边分析读取订单模块全部生产 class，外部包是目标节点，项目外依赖不展开为该 Maven 模块自身的出边。

~~~mermaid
flowchart LR
    F[fulfillment] -->|OrderFulfillmentClaims| E[fulfillment.evidence]
    F -->|OrderFulfillmentEvents| S[service]
    S -->|AfterSaleService| E
    E -->|原 ShippingEvidenceService 实现嵌套 ClaimCleanup| F
~~~

以上四边组成两条观测路径。新契约位于 `fulfillment.evidence.ClaimCleanup`，上图最后一边消失，清理 Job 增加对证据包的合法依赖。只迁移此契约。原售后与履约事务类保留，避免移动 Bean 及代理。没有新事务代理、服务定位、扫描白名单或循环引用配置。阶段 A 在隔离 MySQL 执行架构、装配、行为与并发专项 156 项，原 19 路径通过。

| 事务所有者及能力 | 代理／调用属性 | 证据 |
| --- | --- | --- |
| Checkout place、秒杀 accept、券补偿 | 原 REQUIRED、REQUIRES_NEW。恢复/清车原无自建事务 | 实库原子性、外层加入及独立券补偿 |
| Lifecycle、包内 PaymentWrites | 支付预读无事务，锁读/状态 CAS 在原 REQUIRED。扫描与库存确认无自建事务，逐单到期仍由代理 | 原 SQL trace 和真实装配，并行关闭／支付／补偿 |
| AfterSaleService、Manual、Outcomes | 同一原事务 Bean。`RejectedManualRefund` 的 noRollbackFor 保留。资格查询有原副作用 | 独立 JDBC 读到 1 个 SENT 拒绝凭证，Publisher wire 验证不投递 |
| OrderFulfillmentService.advance、Claims.claim | 原 REQUIRED。订单锁→证据→人工 key 短路→必要 case 锁。确认和直接释放无自建事务 | 真实 SQL 顺序、行数及占用与退款竞争 |
| ShippingEvidence 与 ClaimCleanup | 同一原核证实现，原无自建事务。Job 继续唯一注册，60000ms，按到期、订单及发货号排序，每批 100 条，逐条异常后继续 | 证据与清理专项及三项调度装配。仓储撤销记录与本地回滚分别观测 |
| Queries、InternalApi、OutboxOperations | 原无自建事务 | 本地 MVC、实库读写及租约专项 |

[字节码扫描](../ecommerce-order/src/test/java/com/ecommerce/order/architecture/ClassDependencies.java)读取可执行符号常量池、描述符、泛型、注解和方法体的类型引用，忽略普通字符串。 [依赖规则](../ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderDependencyRules.java)检查业务包反向依赖 Controller 或 Consumer、读能力反向访问写能力、Controller/Consumer 的 Mapper/Feign、Checkout RocketMQ、Publisher 与运维隔离。Mapper 用真实注解、SQL 方法注解、BaseMapper 继承或现有 Mapper 扫描范围区分，Feign 用真实注解识别。传输 DTO 允许引用。保留原退役类型、调度与特定能力边界断言。单测验证无环、二节点和多节点环、无环但非法方向、外部 Mapper/Feign 与合法 DTO、泛型等字节码引用。 [方向和负向测试](../ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderDependencyRulesTest.java) · [生产架构断言](../ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderModuleBoundariesTest.java) · [真实装配](../ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderFinalAssemblyMySqlTest.java)

### 完整包依赖图

原结构为 362 条有向边，调整后为 361 条。共同部分和各版专有边合起来分别构成原图与现图。共同部分按来源展示，原始日志的每条 `PACKAGE_EDGE` 另有来源类，原图与现图分别在 `a-before.log`、`a-after.log`。出边为空的类与同包引用不产生边。源码交叉比对见 `order-source-import-graph.log`。

<details>
<summary>两版共同的完整邻接表（含外部基础设施）</summary>

~~~
com.ecommerce.order -> java.lang, org.mybatis.spring.annotation, org.springframework.boot, org.springframework.boot.autoconfigure, org.springframework.cloud.openfeign, org.springframework.context, org.springframework.scheduling.annotation
com.ecommerce.order.aftersale -> com.baomidou.mybatisplus.extension.plugins.pagination, com.ecommerce.common.dto, com.ecommerce.order.entity, java.lang, java.lang.invoke, java.lang.runtime, java.math
com.ecommerce.order.aftersale.interop -> com.baomidou.mybatisplus.core.conditions, com.baomidou.mybatisplus.core.conditions.query, com.baomidou.mybatisplus.core.toolkit.support, com.ecommerce.order.entity, com.ecommerce.order.mapper, java.lang, java.lang.invoke, lombok, org.springframework.stereotype
com.ecommerce.order.checkout -> com.baomidou.mybatisplus.core.conditions, com.baomidou.mybatisplus.core.conditions.query, com.baomidou.mybatisplus.core.toolkit.support, com.ecommerce.common.constant, com.ecommerce.common.dto, com.ecommerce.common.outbox, com.ecommerce.common.result, com.ecommerce.common.transaction, com.ecommerce.common.util, com.ecommerce.order.client, com.ecommerce.order.client.dto, com.ecommerce.order.common, com.ecommerce.order.dto.request, com.ecommerce.order.dto.response, com.ecommerce.order.entity, com.ecommerce.order.mapper, com.ecommerce.order.outbox, com.ecommerce.order.query, com.ecommerce.order.query.view, com.ecommerce.order.transaction, feign, java.lang, java.lang.invoke, java.lang.runtime, java.math, java.nio.charset, java.security, java.time, java.time.format, java.time.temporal, java.util, java.util.function, java.util.stream, lombok, org.slf4j, org.springframework.beans.factory.annotation, org.springframework.dao, org.springframework.stereotype, org.springframework.transaction.annotation, org.springframework.transaction.support, tools.jackson.core, tools.jackson.databind, tools.jackson.databind.cfg, tools.jackson.databind.json
com.ecommerce.order.client -> com.ecommerce.common.dto, com.ecommerce.common.result, com.ecommerce.order.client.dto, java.lang, java.lang.invoke, java.util, org.springframework.cloud.openfeign, org.springframework.stereotype, org.springframework.web.bind.annotation
com.ecommerce.order.client.dto -> java.lang, java.lang.invoke, java.math, java.time, java.util, lombok
com.ecommerce.order.common -> com.ecommerce.common.result, java.lang
com.ecommerce.order.consumer -> com.ecommerce.common.dto, com.ecommerce.order.aftersale, com.ecommerce.order.checkout, com.ecommerce.order.fulfillment, com.ecommerce.order.lifecycle, java.lang, lombok, org.apache.rocketmq.spring.annotation, org.apache.rocketmq.spring.core, org.springframework.stereotype
com.ecommerce.order.controller -> com.baomidou.mybatisplus.extension.plugins.pagination, com.ecommerce.common.dto, com.ecommerce.common.outbox, com.ecommerce.common.result, com.ecommerce.common.tenant, com.ecommerce.order.aftersale, com.ecommerce.order.checkout, com.ecommerce.order.client.dto, com.ecommerce.order.common, com.ecommerce.order.dto.request, com.ecommerce.order.dto.response, com.ecommerce.order.entity, com.ecommerce.order.fulfillment, com.ecommerce.order.internalapi, com.ecommerce.order.lifecycle, com.ecommerce.order.outboxoperations, com.ecommerce.order.query, jakarta.validation, jakarta.validation.constraints, java.lang, java.lang.invoke, java.lang.runtime, java.time, java.util, java.util.function, lombok, org.springframework.web.bind.annotation
com.ecommerce.order.dto.request -> com.ecommerce.common.constant, com.ecommerce.common.dto, jakarta.validation, jakarta.validation.constraints, java.lang, java.lang.invoke, java.lang.runtime, java.util, lombok
com.ecommerce.order.dto.response -> java.lang, java.lang.invoke, java.math, java.time, java.util, lombok
com.ecommerce.order.entity -> com.baomidou.mybatisplus.annotation, com.ecommerce.common.entity, java.lang, java.lang.invoke, java.math, java.time, lombok
com.ecommerce.order.fulfillment -> com.baomidou.mybatisplus.core.conditions, com.baomidou.mybatisplus.core.conditions.query, com.baomidou.mybatisplus.core.toolkit.support, com.ecommerce.common.constant, com.ecommerce.common.entity, com.ecommerce.common.result, com.ecommerce.order.aftersale.interop, com.ecommerce.order.common, com.ecommerce.order.entity, com.ecommerce.order.mapper, com.ecommerce.order.service, java.lang.invoke, java.util, lombok, org.springframework.scheduling.annotation, org.springframework.stereotype, org.springframework.transaction.annotation
com.ecommerce.order.fulfillment.evidence -> com.ecommerce.common.result, com.ecommerce.order.client, com.ecommerce.order.client.dto, com.ecommerce.order.common, com.ecommerce.order.mapper, java.lang.invoke, java.util, java.util.function, java.util.stream, lombok, org.slf4j, org.springframework.stereotype
com.ecommerce.order.internalapi -> com.baomidou.mybatisplus.core.conditions, com.baomidou.mybatisplus.core.conditions.query, com.baomidou.mybatisplus.core.toolkit.support, com.ecommerce.common.constant, com.ecommerce.common.dto, com.ecommerce.common.entity, com.ecommerce.common.result, com.ecommerce.order.client, com.ecommerce.order.common, com.ecommerce.order.entity, com.ecommerce.order.lifecycle.policy, com.ecommerce.order.mapper, com.ecommerce.order.query.scope, java.io, java.lang, java.lang.invoke, java.math, java.time, java.util, java.util.function, java.util.stream, lombok, org.springframework.stereotype
com.ecommerce.order.lifecycle -> com.baomidou.mybatisplus.core.conditions, com.baomidou.mybatisplus.core.conditions.query, com.baomidou.mybatisplus.core.toolkit.support, com.ecommerce.common.constant, com.ecommerce.common.dto, com.ecommerce.common.entity, com.ecommerce.common.outbox, com.ecommerce.common.result, com.ecommerce.order.common, com.ecommerce.order.entity, com.ecommerce.order.lifecycle.policy, com.ecommerce.order.mapper, com.ecommerce.order.query.scope, com.ecommerce.order.transaction, java.io, java.lang, java.lang.invoke, java.time, java.util, java.util.function, java.util.stream, lombok, org.slf4j, org.springframework.scheduling.annotation, org.springframework.stereotype, org.springframework.transaction.annotation
com.ecommerce.order.lifecycle.policy -> java.lang, java.time, java.time.chrono, java.time.temporal, org.springframework.beans.factory.annotation, org.springframework.stereotype
com.ecommerce.order.mapper -> com.baomidou.mybatisplus.core.conditions, com.baomidou.mybatisplus.core.conditions.query, com.baomidou.mybatisplus.core.conditions.update, com.baomidou.mybatisplus.core.mapper, com.baomidou.mybatisplus.core.toolkit.support, com.ecommerce.common.entity, com.ecommerce.order.entity, java.lang, java.lang.invoke, java.lang.runtime, java.math, java.time, java.util, org.apache.ibatis.annotations
com.ecommerce.order.outbox -> com.ecommerce.common.dto, com.ecommerce.common.outbox, java.lang, java.lang.invoke, java.util, lombok, org.apache.rocketmq.client.producer, org.apache.rocketmq.spring.core, org.slf4j, org.springframework.beans.factory.annotation, org.springframework.scheduling.annotation, org.springframework.stereotype, org.springframework.transaction.annotation, tools.jackson.databind.json
com.ecommerce.order.outboxoperations -> com.baomidou.mybatisplus.extension.plugins.pagination, com.ecommerce.common.outbox, com.ecommerce.order.dto.response, java.lang, java.lang.invoke, java.lang.runtime, java.time, java.util, java.util.function, java.util.stream, lombok, org.springframework.stereotype
com.ecommerce.order.query -> com.baomidou.mybatisplus.core.conditions, com.baomidou.mybatisplus.core.conditions.query, com.baomidou.mybatisplus.core.metadata, com.baomidou.mybatisplus.core.toolkit.support, com.baomidou.mybatisplus.extension.plugins.pagination, com.ecommerce.common.entity, com.ecommerce.common.result, com.ecommerce.order.client, com.ecommerce.order.client.dto, com.ecommerce.order.common, com.ecommerce.order.dto.response, com.ecommerce.order.entity, com.ecommerce.order.mapper, com.ecommerce.order.query.scope, com.ecommerce.order.query.view, java.io, java.lang, java.lang.invoke, java.time, java.util, java.util.function, java.util.stream, lombok, org.slf4j, org.springframework.stereotype
com.ecommerce.order.query.scope -> com.baomidou.mybatisplus.core.conditions, com.baomidou.mybatisplus.core.conditions.query, com.baomidou.mybatisplus.core.toolkit.support, com.ecommerce.common.result, com.ecommerce.order.client, com.ecommerce.order.common, com.ecommerce.order.entity, com.ecommerce.order.mapper, java.lang, java.lang.invoke, java.util, java.util.function, java.util.stream, lombok, org.springframework.stereotype
com.ecommerce.order.query.view -> com.ecommerce.common.constant, com.ecommerce.order.client.dto, com.ecommerce.order.dto.response, com.ecommerce.order.entity, com.ecommerce.order.lifecycle.policy, java.lang, java.lang.invoke, java.math, java.time, java.util, java.util.function, java.util.stream, lombok, org.springframework.stereotype
com.ecommerce.order.service -> com.baomidou.mybatisplus.core.conditions, com.baomidou.mybatisplus.core.conditions.query, com.baomidou.mybatisplus.core.metadata, com.baomidou.mybatisplus.core.toolkit.support, com.baomidou.mybatisplus.extension.plugins.pagination, com.ecommerce.common.constant, com.ecommerce.common.dto, com.ecommerce.common.entity, com.ecommerce.common.outbox, com.ecommerce.common.result, com.ecommerce.common.util, com.ecommerce.order.aftersale, com.ecommerce.order.aftersale.interop, com.ecommerce.order.client, com.ecommerce.order.common, com.ecommerce.order.entity, com.ecommerce.order.fulfillment.evidence, com.ecommerce.order.mapper, java.io, java.lang, java.lang.invoke, java.math, java.time, java.util, java.util.function, java.util.stream, lombok, org.slf4j, org.springframework.stereotype, org.springframework.transaction.annotation
com.ecommerce.order.transaction -> com.ecommerce.common.constant, com.ecommerce.common.dto, com.ecommerce.common.transaction, com.ecommerce.common.util, java.lang, java.lang.invoke, java.util
~~~

</details>

原版专有边及来源

~~~
com.ecommerce.order.fulfillment -> com.ecommerce.order.fulfillment.evidence via [com.ecommerce.order.fulfillment.OrderFulfillmentClaims]
com.ecommerce.order.fulfillment -> java.lang via [com.ecommerce.order.fulfillment.OrderFulfillment, com.ecommerce.order.fulfillment.OrderFulfillment$ClaimCleanup, com.ecommerce.order.fulfillment.OrderFulfillment$Claims, com.ecommerce.order.fulfillment.OrderFulfillment$Events, com.ecommerce.order.fulfillment.OrderFulfillmentClaims, com.ecommerce.order.fulfillment.OrderFulfillmentEvents, com.ecommerce.order.fulfillment.ShippingClaimCleanupJob]
com.ecommerce.order.fulfillment.evidence -> com.ecommerce.order.fulfillment via [com.ecommerce.order.fulfillment.evidence.ShippingEvidenceService]
com.ecommerce.order.fulfillment.evidence -> java.lang via [com.ecommerce.order.fulfillment.evidence.ShippingEvidence, com.ecommerce.order.fulfillment.evidence.ShippingEvidenceService, com.ecommerce.order.fulfillment.evidence.ShippingEvidenceService$Evidence]
~~~

新版专有边及来源

~~~
com.ecommerce.order.fulfillment -> com.ecommerce.order.fulfillment.evidence via [com.ecommerce.order.fulfillment.OrderFulfillmentClaims, com.ecommerce.order.fulfillment.ShippingClaimCleanupJob]
com.ecommerce.order.fulfillment -> java.lang via [com.ecommerce.order.fulfillment.OrderFulfillment, com.ecommerce.order.fulfillment.OrderFulfillment$Claims, com.ecommerce.order.fulfillment.OrderFulfillment$Events, com.ecommerce.order.fulfillment.OrderFulfillmentClaims, com.ecommerce.order.fulfillment.OrderFulfillmentEvents, com.ecommerce.order.fulfillment.ShippingClaimCleanupJob]
com.ecommerce.order.fulfillment.evidence -> java.lang via [com.ecommerce.order.fulfillment.evidence.ClaimCleanup, com.ecommerce.order.fulfillment.evidence.ShippingEvidence, com.ecommerce.order.fulfillment.evidence.ShippingEvidenceService, com.ecommerce.order.fulfillment.evidence.ShippingEvidenceService$Evidence]
~~~

## HTTP、MQ、调度和测试行为

B 阶段新增 9 个业务场景和 15 个参数化错误实例。先跑 89 项定向用例得到原 HTTP 行为，再跑订单及网关 reactor，订单模块 336 项、网关模块 36 项，0 失败、错误、跳过。以原 Controller 声明与 `c4cdfbb` 行为为基准，保留 E05/E07/E19/E25、不带 data 的错误信封、错误类型、空参和受保护无操作。36 份黄金资源继续逐树比对。冻结文件和 fa4f41f 逐字节比较，文件 SHA-256 清单见 `frozen-files.log`。以下路由测试和原网关测试是本地执行，受控 Feign 只用于检验调用语义。

### HTTP 行为矩阵（39 条）

路径均省略 `/api/v1`。每行均有实际 MockMvc 请求和可追溯的成功及负向证据。表中状态对写作 **HTTP／业务码**，单列 200 表示 HTTP 200／业务码 200。评资格或归属 `false`、退款状态 `UNKNOWN` 和受保护的无操作是原 200 业务结果。B、H、A、O 均使用隔离 MySQL、实际 Controller、全局 advice、Jackson 和 Spring 业务 Bean。事务操作通过原代理。以下读取行验证真实查库和响应，不声称产生写入。绑定失败在业务方法前完成。权限是现有网关规则及 Controller/业务所有权检查，不代表真实网关或网络已运行。

- **H** [OrderHttpBehaviorMySqlTest](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderHttpBehaviorMySqlTest.java)，**H.neg** 为命名错误表 `additionalErrorCases`。
- **B** [OrderBaselineMySqlTest](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderBaselineMySqlTest.java)，**B.1** `checkoutAndInternalSnapshotsMatchGolden`，**B.2** `merchantAndReconciliationProjectionsMatchGolden`，**B.3** `afterSaleAndOutboxMatchGolden`，**B.4** `buyerDetailsAndTrackingPreserveAuthorizationAndFailureCodes`，**B.5** `orderPagesAndReconciliationPreserveTimeBoundsAndSoftDeletion`，**B.6** `merchantAndShippingUseDifferentRulesForRecordedPlatformAndHistoricalSku`。
- **A** [OrderAfterSalesTest](../ecommerce-order/src/test/java/com/ecommerce/order/aftersale/OrderAfterSalesTest.java)，合约方法为 `buyerRoleAndOwnershipKeepErrorCodesAndExplicitNullQualification` 与 `merchantReviewCannotReachPlatformMixedCaseAndPageKeepsOriginalTypes`。**O** [OrderOutboxOperationsMySqlTest](../ecommerce-order/src/test/java/com/ecommerce/order/outboxoperations/OrderOutboxOperationsMySqlTest.java)。冻结资源在 [order-phase1/http](../ecommerce-order/src/test/resources/order-phase1/http)。路由集合由 B 的真实 MVC 装配独立比较。

| Method / path | Controller 方法 | 参数来源及权限 | 成功请求 | 代表性失败或负向 | 实库与黄金样本 |
| --- | --- | --- | --- | --- | --- |
| DELETE /internal/orders/{id}/shipping-claim | AfterSale.releaseShipping | 路径 id，query shippingNo；内部 | H `confirmAndUnconfirmedReleaseUseCompositeKeyAndKeepConfirmedRows` 200 | 缺 shippingNo 400／400；确认行无操作 200 | 独立连接查仅未确认行被删，同发货号另一订单保留 |
| DELETE /internal/orders/{id}/shipping-claim/cancelled | AfterSale.releaseCancelledShipping | 路径 id，query shippingNo；内部 | H `cancelledReleaseKeepsOriginalManagedOnlyPredicate` 200 | 缺 shippingNo 400／400；非托管行无操作 | 独立连接核对托管谓词及原订单状态 |
| GET /admin/merchant/orders | Admin.listByMerchant | header X-Merchant-Id；query page=1、size=10、status 可空；网关商家域 | B.2、B.6 200 | H.neg 缺商家头 400／400 | 混单裁剪、PII 脱敏及 SQL；`merchant-mixed` |
| GET /admin/merchant/orders/after-sales | AfterSale.merchantList | 商家头，status 可空、page=1、size=10，size 截至 1–100 | A 商家与混单售后 200 | H.neg 缺商家头 400／400 | 只返回商家可见 case |
| GET /admin/orders | Admin.listAll | query page=1、size=10、status 可空；网关平台域及授权 | H `platformListAndStatusUpdateBindDefaultsAndPreserveStateAndPageTypes` 200 | H.neg page 非数字 500／500 | 真分页、排序、筛选、Long 字符串 |
| GET /admin/orders/after-sales | AfterSale.platformList | query status 可空、page=1、size=10，size 截至 1–100；网关平台域及授权 | B.3、A 200 | H.neg status 非法 500／500 | 全平台 case 分页；`case-page` |
| GET /admin/orders/outbox | Admin.listOutbox | query status/topic/aggregateId 可空、page=1、size=10；网关平台域及授权 | B.3、O 200 | O `invalidListAndMissingSingleRetryIdKeepTheirDifferentHttpErrors` 非法 status 500／500 | order 范围、组合过滤、排序、分页；`outbox-list` |
| GET /admin/orders/outbox/summary | Admin.getOutboxSummary | query status/topic/aggregateId 可空；网关平台域及授权 | B.3、O 200 | H.neg status 非数字 500／500 | 查库分组、忽略已绑定合法 status；`outbox-summary` |
| GET /admin/orders/recon | Admin.getOrdersForRecon | query start/end 必须出现、可传空；平台对账 | B.2、B.5 200 | B.2 日期非法 200／400 | 真实时间范围及两端包含；`order-recon`、`order-recon-bad-date` |
| GET /internal/orders/merchant/order-nos | Internal.internalListOrderNosByMerchant | query merchantId；内部 | B.6 200 | H.neg 缺 merchantId 400／400 | 真实整单范围 |
| GET /internal/orders/merchant/owns-entire-order | Internal.merchantOwnsEntireOrder | query merchantId、orderNo；内部 | B.6 200／true | B.2 200／false；H.neg 缺 orderNo 400／400 | 真实归属与混单；`merchant-ownership-mixed` |
| GET /internal/orders/no/{orderNo} | Internal.internalGetByOrderNo | 路径 orderNo，query userId；内部且匹配买家 | B.1 200 | B.1、B.4 非本人／缺单 200／404 | 真实支付投影；`payment-projection`、`payment-other-buyer` |
| GET /internal/orders/no/{orderNo}/member | Internal.internalGetByOrderNoForMember | 路径 orderNo；内部 | B.1 200 | H.neg 缺单 200／404 | 真实会员投影；`member-projection` |
| GET /internal/orders/{id}/review-eligible | Internal.reviewEligible | 路径 id、query userId/spuId；内部 | B.2 200／true | B.2、B.6 错人、错 SPU、非法状态 200／false | 真实订单和明细；`review-eligible`、`review-wrong-buyer` |
| GET /internal/orders/{id}/shipping-snapshot | Internal.internalGetShippingSnapshot | 路径 id；内部 | B.2、B.6 200 | B.5 缺单／逻辑删除 200／404 | 已记录、平台 null、历史回查；`ship-mixed-history` |
| GET /internal/orders/{orderNo}/manual-refunds/{requestId} | AfterSale.manualRefundState | 两个 path 参数；内部 | B.3 拒绝凭证，H `buyerDetailAndManualRefundShowPersistedDataAndUnknownKey` PENDING | H UNKNOWN 200；故障注入 500／500 | 真实退款 key、查询及 Outbox；`manual-refund-state` |
| GET /orders | Order.listByUser | header X-User-Id；query page=1、size=10、status 可空；本人 | B.2、B.5 200 | H.neg 缺买家头 400／400 | SQL、排序、分页、物流降级；`buyer-list-summary-failure` |
| GET /orders/checkout/{requestId} | Order.detailByCheckoutRequest | 买家头和 path requestId；本人 | B.1 200 | H.neg 找不到 200／40010001 | 已存明细及结算恢复；`checkout-recover`、`seckill-recover` |
| GET /orders/no/{orderNo} | Order.detailByOrderNo | 买家头和 path orderNo；本人 | B.1 200 | B.4 非本人 200／40010001 | 真实订单明细；`buyer-order` |
| GET /orders/no/{orderNo}/after-sale | AfterSale.get | 买家头、用户类型头和 path；user 及所有权 | B.3、A 200 | A 错角色 200／40010007、错用户 200／40010001 | 查 case 及资格核证；`case-none`、`case-buyer`、`case-failed`、`case-final` |
| GET /orders/no/{orderNo}/logistics | BuyerLogistics.getTracking | 买家头和 path；本人 | B.4 200 | B.2 查单失败 200／404、传输异常 500／500 | 实库查单，受控 Feign；`tracking-no-shipment`、`tracking-transport-error` |
| GET /orders/summaries | Order.listSummariesByUser | 买家头、query limit=5；本人 | B.1 200 | H.neg 缺买家头 400／400 | 真实摘要；`buyer-summary` |
| GET /orders/{id} | Order.detail | 买家头和 path id；本人 | H `buyerDetailAndManualRefundShowPersistedDataAndUnknownKey` 200 | B.4 非本人 200／40010007、缺单 200／40010001 | 真实明细及 Long 字符串 |
| POST /admin/orders/after-sales/{id}/retry | AfterSale.retryRefund | id、用户类型头；super_admin/platform_admin | B.3 200 | H.neg 非平台角色 200／40010007 | retry attempt 与后续结果；`case-retry` |
| POST /admin/orders/outbox/retry | Admin.retryOutbox | JSON messageId；网关平台域及授权 | O 重置 200、B.3 无匹配 200 | O 缺 ID 400／400，持久化异常 500／500 | 实库状态、耗尽恢复及租约/SENT 保护；`outbox-retry-none` |
| POST /admin/orders/outbox/retry-batch | Admin.retryOutboxBatch | JSON limit、status/topic/aggregateId 至少一个；网关平台域及授权 | B.3、O 200 | B.3、O 非法状态/过滤 400／400 | 原范围、CAS、租约；`outbox-batch-invalid`、`outbox-retry-batch` |
| POST /admin/orders/{id}/compensation-refund/retry | AfterSale.retryCompensationRefund | id、用户类型头；super_admin/platform_admin | H `compensationRetryKeepsRoleAndReplaysExistingRefundFlag` 200 | H 非平台 200／40010007、缺标记 200／40010019 | 独立读补偿标记及唯一 replay=true Outbox |
| POST /admin/orders/{id}/shipping-claims/release-expired | AfterSale.releaseExpiredClaims | id、用户类型头；super_admin/platform_admin | H `releaseExpiredKeepsPlatformRoleWarehouseEvidenceAndCount` 200 | H 非平台 200／40010007、出库无证据 200／40010025 | 真实释放、受控物流及仓储调用、保留确认占用 |
| POST /internal/orders/reconciliation | Internal.reconciliationOrders | JSON 单号数组；内部 | B.2 200 | B.2 空数组 200／400 | 真批查及缺号；`batch-recon`、`batch-recon-empty` |
| POST /internal/orders/{orderNo}/manual-refunds | AfterSale.manualRefund | path orderNo、JSON ManualRefundCommand；内部 | H `buyerDetailAndManualRefundShowPersistedDataAndUnknownKey` 200 | B.3 超额 200／40010023 | 真实退款 key、Outbox，旧拒绝凭证另有独立提交证据；`manual-refund-reject` |
| POST /orders | Order.create | 买家头及校验 CreateOrderRequest；本人 | B.1 首次及重放 200 | H.neg 缺请求字段 400／400 | 真实订单、明细、事件不重复；`checkout-first`、`checkout-replay` |
| POST /orders/no/{orderNo}/after-sale | AfterSale.apply | 买家头、用户类型头、path、校验 reason；user 及所有权 | B.3、A 200 | H.neg 空 reason 400／400 | 真 case；`case-apply` |
| POST /orders/no/{orderNo}/cart-cleanup | Order.cleanPurchasedCartItems | 买家头、path、JSON lines；本人 | H `cartCleanupBindsLineSnapshotAndRejectsWrongBuyer` 200 | H 错买家 200／40010001 | 实库已购数量、受控 cart 参数、订单及 Outbox 无变化 |
| PUT /admin/merchant/orders/after-sales/{id}/review | AfterSale.merchantReview | 商家头、id、校验 Decision；商家范围 | A 200 | A 混单越权 200／40010009 | 真 case 与退款状态 |
| PUT /admin/orders/after-sales/{id}/review | AfterSale.platformReview | id、校验 Decision；网关平台域及授权 | B.3、A 200 | H.neg 缺 case 200／40010009 | 真审核与后续退款尝试；`case-approve` |
| PUT /admin/orders/{id}/status | Admin.updateStatus | path id、校验 status，用户类型默认 super_admin，商家头可空且解析；网关平台域及权限/原商家校验 | H `platformListAndStatusUpdateBindDefaultsAndPreserveStateAndPageTypes` 200 | H 交运状态 400／400 | 真状态 CAS 及原取消事件 |
| PUT /internal/orders/{id}/shipping-claim | AfterSale.claimShipping | path id，query shippingNo、可空 shippingId、managed=false；内部 | H `claimBindsManagedShippingAndKeepsPendingOrderRejection` 200 | H 待支付 200／40010005 | 独立连接查发货号、托管、可空 ID、到期时间 |
| PUT /internal/orders/{id}/shipping-claim/confirm | AfterSale.confirmShipping | path id、query shippingNo；内部 | H `confirmAndUnconfirmedReleaseUseCompositeKeyAndKeepConfirmedRows` 200 | H 缺 shippingNo 400／400 | 匹配行 expires_at=NULL，其他同发货号行不变 |
| PUT /orders/{id}/cancel | Order.cancel | 买家头、path id；本人 | H `buyerCancelBindsIdentityAndCommitsOneCancellation` 200 | H 错人 200／40010007、重复 200／40010002 | 真 CANCELLED 及唯一取消事件 |

冻结 MQ 样本的 9 个 topic 支持真实存储及本地 Publisher 序列化／wire 对比。六个消费者的 topic/group、DTO、生产 Feign 映射和网关配置未改动。真实调度装配验证 `OrderExpiryJob.closeExpiredOrders`、`ShippingClaimCleanupJob.cleanup`、`OrderOutboxPublisher.publishPending` 三个注册，未运行服务中的调度线程。整单授权、商家列表部分可见、历史 SKU/SPU 和平台显式 null 均由原实库用例验证。

## 精确的 InnoDB 等待与断言修复

[夹具](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderMySqlFixture.java)的 MyBatis 拦截器从实际 Executor 连接在断点发出 `SELECT CONNECTION_ID()`。获胜者取 SQL 完成且持锁时的连接，等待者取执行目标 SQL 之前的连接。独立观察 DataSource 只轮询当前两 ID 的定向 `SELECT EXISTS`。采样留出 InnoDB 事务元数据刷新间隔，放行仍以真正匹配的数据库返回为准。latch、截止时间、失败诊断、trace、影响行数、事件和状态断言保留。

两条 Checkout 唯一键竞争的首轮线程匹配失败提供了诊断。MySQL 将隐式索引锁物化后，实际观测到 `REQUESTING_THREAD_ID=BLOCKING_THREAD_ID=158`，两端原始 thread 映射都给等待连接 33。引擎事务 ID 则分别为 2996、2995，实际持锁 JDBC 连接为 32。现行观测用 `data_lock_waits.REQUESTING_THREAD_ID → threads.PROCESSLIST_ID` 获得请求连接，用 `BLOCKING_ENGINE_TRANSACTION_ID → INNODB_TRX.trx_mysql_thread_id` 获得阻塞连接。沙箱 root 定义 `SQL SECURITY DEFINER READS SQL DATA` 过程 `match_innodb_wait(requester_id, blocker_id)`，仅返回这两个连接有无定向锁等待。测试账号新增的权限仅为执行该过程。诊断中曾尝试使用视图，MySQL 实际仍要求调用账号的 PROCESS 权限，最终改用只读过程。连接对验证因此保留了原隐式唯一键锁路径，不加额外业务锁。 [一次性 MySQL 脚本](../scripts/test-order-phase1-mysql.sh)

| 原业务用例 | 等待 SQL 对应 Mapper／获胜持锁 Mapper | 订单 reactor 请求 → 阻塞 | 全仓请求 → 阻塞 |
| --- | --- | --- | --- |
| `OrderAfterSalesTransactionTest.concurrentApprovalIsSerializedByCaseLockAndWritesOneRefundRequest()` | `AfterSaleMapper.selectList` 等待 `AfterSaleMapper.updateById` | 409 → 408 | 3197 → 3196 |
| `OrderAfterSalesTransactionTest.duplicateApplicationsCompeteOnOrderLockAndReturnSameCase()` | `OrderMapper.selectList` 等待 `AfterSaleMapper.insert` | 534 → 533 | 3322 → 3321 |
| `OrderAfterSalesTransactionTest.concurrentRefundSuccessLocksOrderThenCaseAndReleasesStockOnce()` | `OrderMapper.selectList` 等待 `OrderMapper.update` | 598 → 597 | 3386 → 3385 |
| `OrderCheckoutTransactionTest.conflictingConcurrentFirstRequestsWaitThenRejectViaLockingRead()` | `OrderMapper.insert` 等待 `OrderMapper.insert` | 837 → 836 | 3625 → 3624 |
| `OrderCheckoutTransactionTest.equalConcurrentFirstRequestsWaitThenReplayWinnerViaLockingRead()` | `OrderMapper.insert` 等待 `OrderMapper.insert` | 849 → 848 | 3637 → 3636 |
| `OrderFulfillmentTransactionTest.unconfirmedReleaseWaitsForConfirmationAndThenMatchesNoRow()` | `ShippingClaimMapper.release` 等待 `ShippingClaimMapper.confirm` | 1187 → 1186 | 3975 → 3974 |
| `OrderFulfillmentTransactionTest.duplicateClaimWaitsOnOrderAndOnlyRenewsExistingRow()` | `OrderMapper.selectList` 等待 `ShippingClaimMapper.claim` | 1372 → 1371 | 4160 → 4159 |
| `OrderLifecycleTransactionTest.concurrentDuplicatePaidMessagesPublishOneRecommendation()` | `OrderMapper.selectList` 等待 `OrderMapper.update` | 1559 → 1557 | 4347 → 4345 |
| `OrderLifecycleTransactionTest.administratorCancellationWinningAgainstPaymentCreatesOneCompensation()` | `OrderMapper.selectList` 等待 `OrderMapper.update` | 1593 → 1591 | 4381 → 4379 |
| `OrderLifecycleTransactionTest.concurrentDuplicateCompensationPublishesOneCancellationAndOneRefund()` | `OrderMapper.selectList` 等待 `OrderMapper.update` | 1693 → 1691 | 4481 → 4479 |
| `OrderLifecycleTransactionTest.buyerCancellationWinningAgainstExpiryMakesLosingCasAZeroRowNoOp()` | `OrderMapper.update` 等待 `OrderMapper.update` | 1929 → 1928 | 4717 → 4716 |
| `OrderBaselineMySqlTest.afterSaleApplicationWinsAgainstClaim()` | `OrderMapper.selectList` 等待 `AfterSaleMapper.insert` | 2019 → 2018 | 4807 → 4806 |
| `OrderBaselineMySqlTest.claimWinsAgainstManualRefund()` | `OrderMapper.selectList` 等待 `ShippingClaimMapper.claim` | 2031 → 2030 | 4819 → 4818 |
| `OrderBaselineMySqlTest.manualRefundWinsAgainstClaim()` | `OrderMapper.selectList` 等待 `OutboxMapper.insert` | 2044 → 2043 | 4832 → 4831 |
| `OrderBaselineMySqlTest.expiryWinsAndCompensatesLatePayment()` | `OrderMapper.selectList` 等待 `OrderMapper.update` | 2095 → 2093 | 4883 → 4881 |
| `OrderBaselineMySqlTest.paymentWinsAgainstBuyerCancellation()` | `OrderMapper.update` 等待 `OrderMapper.update` | 2111 → 2110 | 4899 → 4898 |
| `OrderBaselineMySqlTest.buyerCancellationWinsAndCompensatesLatePayment()` | `OrderMapper.selectList` 等待 `OrderMapper.update` | 2148 → 2146 | 4936 → 4934 |
| `OrderBaselineMySqlTest.paymentWinsAgainstExpiry()` | `OrderMapper.update` 等待 `OrderMapper.update` | 2239 → 2238 | 5027 → 5026 |
| `OrderBaselineMySqlTest.claimWinsAgainstAfterSaleApplication()` | `OrderMapper.selectList` 等待 `ShippingClaimMapper.claim` | 2315 → 2314 | 5103 → 5102 |

独立负向路径 final-order.log 为 2624 → 2623，空闲连接 2625；final-all.log 为 5412 → 5411，空闲连接 5413。保持实际等待期间，错误请求者、错误阻塞者和反向连接对均返回 false，工作线程仍阻塞。释放正确阻塞事务后，真实 UPDATE 一行、提交可见。该用例单列，不计入原 19 条业务路径。 [负向测试](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderLockWaitObserverMySqlTest.java)

迟到支付通过包内 `OrderPaymentWrites` 的实际代理验返回 false、取消状态不变、标记更新一行、唯一退款补偿 replay=false 且无状态 CAS。原调用真实 MQ 消费者的重复测试仍运行。Checkout 移除未参与构造的模板 mock，原 enqueue 断言保留且补返回单号与事件单号一致。真实订单、明细和 Outbox 的提交／回滚、冻结载荷及 Publisher 契约保持。 [支付专项](../ecommerce-order/src/test/java/com/ecommerce/order/lifecycle/OrderLifecycleTransactionTest.java) · [Checkout 断言](../ecommerce-order/src/test/java/com/ecommerce/order/checkout/OrderCheckoutBehaviorTest.java) · [Checkout 实库](../ecommerce-order/src/test/java/com/ecommerce/order/checkout/OrderCheckoutTransactionTest.java)

## 历史 BUG 与未执行事项

| 项目 | 当前状态与边界 |
| --- | --- |
| BUG-07-001 / P2 | RR 唯一键输方当前读见赢家订单，普通读仍可见旧明细快照。同指纹复现与后续恢复均保留，继续评估读策略和额外锁风险。 |
| BUG-07-002 / P2 | 外层回滚时优惠券补偿执行，积分未走方法体异常释放。会员默认一小时到期，60 秒扫描，业务码 404 触发释放。真实最终释放未验证，先巡检，持续积压时升级 P1。 |
| BUG-07-003 / 旧入口风险关闭 | 旧公开兼容签名不存在。正常可达支付消费者仍保留事务外预读、消息订单号锁读及原推荐数据来源，范围仅限旧入口不可达。 |
| BUG-07-004 / P1 历史核查 | 可达支付消费者对 NULL SPU 的旧 NPE 和 CAS 回滚复现保留。生产历史数据和已付未流转量未知，需独立核查和治理。 |
| BUG-07-005 / P2 | REFUNDED 已保留库存订单的重复库存消耗 Outbox 已复现。下游业务序列化与幂等有源码及替身证据，真实重复投递与实际扣减未证实。 |

实际 Servlet 上下文和 class-based 事务代理已运行，未运行完整 Boot 部署、真正的网关／Feign 网络或真实 Broker 投递、生产数据或历史数据盘点、JDBC 提交失败与远程成功后应答丢失注入、单次 `clean verify` 的 Saga 类路径复查。隔离套件仍非 CI 强制。证据测试保留远程仓储撤销独立于本地事务回滚的现状。

## T01–T14 最终验收

| 项目 | 本地验收证据及未验证边界 |
| --- | --- |
| T01 | 39 条路由注册和 request/response 矩阵、36 份冻结黄金、本地 Gateway 权限。通过。真实网络另案。 |
| T02 | 内部服务投影真实读、SQL 与响应通过。 |
| T03 | 买家、商家、平台分页、排序及摘要行为通过。 |
| T04 | Checkout 唯一键/明细绑定、券、积分、恢复和清车通过。 |
| T05 | Lifecycle 状态 CAS、等号、幂等与迟到补偿通过，新增返回值断言。 |
| T06 | 本地重复、乱序、冻结 MQ 存储与 wire 通过。真实 Broker 重试未执行。 |
| T07 | 归属、整单、部分可见及历史字段实库通过。 |
| T08 | 降级、查单失败和物流异常契约通过。实际 Feign 网络未执行。 |
| T09 | 隔离历史数据形状／兼容用例通过。目标数据分布未验证。 |
| T10 | 19 条业务锁等待精确匹配与独立负向通过，保留状态、行数和事件。未注入死锁及锁超时。 |
| T11 | 原同事务 Outbox、回滚和 SENT 拒绝独立提交通过。JDBC 提交应答失败未注入。 |
| T12 | Spring 真实代理及原事务属性通过。完整 Boot 未执行。 |
| T13 | 完整包图无环、禁止方向、保留能力唯一及三注册通过。 |
| T14 | 隔离订单与网关 reactor、全仓 clean test 及分步 package 通过。 |

## 正式命令、环境与测试对账

~~~bash
scripts/test-order-phase1-mysql.sh -- bash -e -c '
  mvn -B -ntp -pl ecommerce-order -am test
  mvn -B -ntp -pl ecommerce-gateway -am test
  mvn -B -ntp -fae clean test
  mvn -B -ntp -Dmaven.test.skip=true package
'
~~~

脚本每次启动独立 Docker MySQL 镜像 `mysql:26.10.0.1`，SQL 版本为 26.10.0，随机回环端口和 tmpfs，以项目 DDL、九份原迁移及 Outbox 原 DDL 初始化。运行环境为 OpenJDK 21.0.13.1、Maven 4.0.0-rc-7、Docker 29.1.3。测试先匹配一次性沙箱 token。common 与订单分库，独立观察连接不同 DataSource 键。整套测试与打包运行四步，子命令和整体退出 0，MySQL 容器退出自动清理。普通 Maven 缺沙箱环境可能跳过实库组。

| 执行 | 原验收 | 本轮正式 | 失败／错误／跳过 |
| --- | --- | --- | --- |
| 订单 reactor／订单模块 | 526／305 | 559／338 | 0／0／0 |
| 网关 reactor／网关模块 | 94／36 | 94／36 | 0／0／0 |
| 全仓 clean test | 1221 | 1254 | 0／0／0 |
| 分步 package | 成功 | 成功，`maven.test.skip=true` 为打包参数 | 测试结果来自前三步 |

增量为 33 个订单及 33 个全仓测试实例。架构规则新增 6 个独立验证，将原 Controller 专项替换为全量主方向与 SCC 两项，净增 7。HTTP 增加 9 个场景和 15 个命名错误案例，共 24。连接对负向测试 1、迟到支付包内返回值 1。Checkout 原测试改为有效的 enqueue 业务证据，测试数量不变。其余用例及冻结样本保留。

日志路径为 `/tmp/ecommerce-order-41.XBbSQy`。原基线 `base-{mysql,order,gateway,all,package}.log`，A 阶段 `a-{before,after}.log`，B 阶段 `b-{first,mysql,order,gateway}.log`，C 阶段有 `c-order.log`（首轮线程匹配诊断失败）、`c-diagnostic.log`、`c-checkout-matcher.log` 、`c-checkout-procedure.log`、`c-final.log`（紧轮询下的一次元数据未对齐）和 `c-recheck.log`。最终 `final-{mysql,order,gateway,all,package}.log` 与 `final-exit-status` 保存正式执行、SQL 和结果，记录退出状态的 `final-exit-status` 中每步及整体均为 0。执行清单见 `commands.txt`，工具版本见同目录 `environment.log`。日志为本机验收证据，未提交临时密码、token 或容器标识。

## 文件、Git diff 与独立回滚

迁移的生产文件仅有新增 `fulfillment/evidence/ClaimCleanup.java`，并相应修改 `fulfillment/OrderFulfillment.java`、`fulfillment/ShippingClaimCleanupJob.java`、`fulfillment/evidence/ShippingEvidenceService.java`。没有文件级移动，原嵌套类型退役并由同签名的单一接口替代。售后及履约两类事务实现的生产文件没有变化。

测试修改覆盖架构扫描/装配、售后和履约夹具的清理契约、MySQL 锁观察、Checkout enqueue 及 Lifecycle 返回值。新增四个架构测试源（扫描、图、规则、规则测试）和两个真实 MVC／锁观察用例类。脚本只添加临时数据库只读观测过程及执行权限。文档调整为设计、最终总结、双语 README 和本报告。旧独立报告为工作开始前的未跟踪文件，仍保持原件及原 Git 状态。

~~~
 README.en.md                                                                                        |   8 +-
 README.md                                                                                           |   8 +-
 docs/design-07-order-deep-modules.md                                                                | 125 +++++++++--------
 docs/order-deep-modules-final-report.md                                                             |  26 ++--
 docs/phase-4.1-order-deep-modules-closure-report.md                                                 | 282 +++++++++++++++++++++++++++++++++++++
 ecommerce-order/src/main/java/com/ecommerce/order/fulfillment/OrderFulfillment.java                 |   4 -
 ecommerce-order/src/main/java/com/ecommerce/order/fulfillment/ShippingClaimCleanupJob.java          |   4 +-
 ecommerce-order/src/main/java/com/ecommerce/order/fulfillment/evidence/ClaimCleanup.java            |   6 +
 ecommerce-order/src/main/java/com/ecommerce/order/fulfillment/evidence/ShippingEvidenceService.java |   3 +-
 ecommerce-order/src/test/java/com/ecommerce/order/aftersale/OrderAfterSalesTransactionTest.java     |   5 +-
 ecommerce-order/src/test/java/com/ecommerce/order/architecture/ClassDependencies.java               | 231 +++++++++++++++++++++++++++++++
 ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderDependencyRules.java            |  89 ++++++++++++
 ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderDependencyRulesTest.java        | 162 ++++++++++++++++++++++
 ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderFinalAssemblyMySqlTest.java     |   3 +-
 ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderModuleBoundariesTest.java       |  65 +++++----
 ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderPackageGraph.java               |  70 ++++++++++
 ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderHttpBehaviorMySqlTest.java          | 392 ++++++++++++++++++++++++++++++++++++++++++++++++++++
 ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderLockWaitObserverMySqlTest.java      |  75 ++++++++++
 ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderMySqlFixture.java                   | 142 ++++++++++++-------
 ecommerce-order/src/test/java/com/ecommerce/order/checkout/OrderCheckoutBehaviorTest.java           |  12 +-
 ecommerce-order/src/test/java/com/ecommerce/order/fulfillment/evidence/ShippingEvidenceFixture.java |   3 +-
 ecommerce-order/src/test/java/com/ecommerce/order/lifecycle/OrderLifecycleTransactionTest.java      |  19 +++
 scripts/test-order-phase1-mysql.sh                                                                  |  17 +++
 23 files changed, 1580 insertions(+), 171 deletions(-)
~~~

独立回滚仅恢复 Phase 4.1 代码、测试、隔离脚本与文档增量至 fa4f41f，保留 Phase 4 及原独立审查文档。回滚无需数据或消息迁移，测试沙箱由脚本回收。回滚将恢复这六项已知验收缺口，重新验收应按 Phase 4 报告对应范围记录。

正式关闭条件中的代码、测试和文档证据已满足，本轮待人工 Review。未发现新增阻止候选 07 关闭的问题。此工作区增量没有新的 Git 提交号。
