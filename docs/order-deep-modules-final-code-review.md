# 候选方案 07 · 最终独立 Code Review

## 结论

审查版本为 fa4f41fba9da38fd9fd83edf73351834e6b7b741。**未发现候选 07 新引入的 P0/P1 生产行为回归。** 正式复跑得到订单 305 项、全仓 1221 项，均为 0 失败、0 错误、0 跳过。订单 reactor 和全仓各记录 19 次 InnoDB 等待，分步打包成功。

发现两项 P2 验收缺口。精确 Java 包粒度存在新环，T01 的全部路由行为覆盖尚未达到设计要求。建议人工有条件通过候选 07，单独处理两个缺口。如果 T13 的“无包环”是硬性验收条件，该项保持未验收。另建议把 BUG-07-004 提升为 P1 历史问题核查，隔离 MySQL 可复现，生产影响范围未核实。

## Git 范围与审查边界

| 对照点 | 证据 |
| --- | --- |
| 原架构审查 | 33f5c6b。HTML 标注该提交，其四个窄接口是原候选草案。 |
| 候选 07 行为基线 | c4cdfbb13645f609f5c013d90f75dfa6ec1ba57f，已包含候选 01 Phase 1 的 Outbox CAS、重置及发送确认。 |
| 独立提交关系 | c4cdfbb → 3b9fdc9（1）→ 2584a17（2）→ 87bd67f（3A）→ 6ce7f42（3B）→ fcd652b（3C）→ fa4f41f（4）。Phase 0 是分析与探针基线。 |
| Phase 4 实际状态 | 起点 fcd652b89c42566b3d169f7165a2d617a24d4146。本轮开始时 master 和本地 origin/master 跟踪引用均指向 fa4f41f，索引、工作区干净。Phase 4 已提交并推送。 |
| 实际变更范围 | c4cdfbb…fa4f41f 为 144 个文件（+14,715/−2,584）。fcd652b…fa4f41f 为 38 个文件（+5,461/−1,522），由报告中的 35 个文件及后来一并提交的 .openidea/.gitignore、原架构 HTML、Phase 0 报告组成。三份历史文件按后来“全部文件提交”的授权纳入。 |
| 约束检查 | 两段 diff 的空白检查通过。生产变更集中于订单；其余为网关测试、隔离脚本、报告和 IDE 文件。POM、CI、生产配置、DDL、索引、订单状态枚举及 common Outbox 无差异。36 个 HTTP、9 个生产 MQ topic、1 个拒绝凭证和路由清单在 3b9fdc9 加入，之后文件无差异。 |

以两路只读审查分别核对标准与原设计/需求，再对照完整 Git diff、现行源码、测试资产和运行日志。范围含七能力、相邻 Gateway/Feign/消息入口及五个已知缺陷的下游证据。未审查候选 07 范围外算法，未连接业务库、真实网关、远程 Feign 或 Broker。部署环境完整 Boot 自动配置、生产历史分布与真实跨服务一致性均未验证。

## Findings

按严重度排列。没有 P0/P1 新引入问题。历史缺陷的优先级见下文。

### P2

**R07-01 · 履约证据引入两条 Java 包依赖环，T13 的包约束未落实。** Phase 3C 引入。独立提取基线与最终生产 Java import，按完整包名构图，基线无环，最终有 fulfillment → fulfillment.evidence → fulfillment，以及 fulfillment → service → fulfillment.evidence → fulfillment。第一条由 Claims 注入 ShippingEvidence、证据实现实现 OrderFulfillment.ClaimCleanup 构成。第二条经过 Events 持有 OrderFulfillmentService，同属 service 包的 AfterSaleService 又依赖证据接口。Spring Bean 图仍能解析，证据实现不注入 Claims、Events 或售后服务。字节码检查明确放行 ClaimCleanup 的反向包引用。建议单独评审单向的清理接口归属并增加包图检查；若设计意图采用能力/Bean 图口径，需人工明确修改 T13。调整时复验调度和核证原事务边界。 [T13](design-07-order-deep-modules.md#11-测试和验收矩阵) · [Claims](../ecommerce-order/src/main/java/com/ecommerce/order/fulfillment/OrderFulfillmentClaims.java#L24) · [证据实现](../ecommerce-order/src/main/java/com/ecommerce/order/fulfillment/evidence/ShippingEvidenceService.java#L22) · [Events](../ecommerce-order/src/main/java/com/ecommerce/order/fulfillment/OrderFulfillmentEvents.java#L12) · [售后](../ecommerce-order/src/main/java/com/ecommerce/order/service/AfterSaleService.java#L46) · [放行规则](../ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderModuleBoundariesTest.java#L172)

**R07-02 · 路由集合测试无法支持 T01 的全部请求行为结论。** 本方案的验收覆盖缺口，未见现行契约回归。39 条 method/path 及映射参数源码一致，运行时集合匹配，36 份黄金样本均执行。未找到本地 MockMvc 对发货占用、确认、未确认及已取消释放、过期释放、人工补偿退款重试等入口的逐路径请求/响应断言；主要由能力层实库测试保护。这些接口后续若改变参数绑定或错误信封，集合断言仍可能通过。建议为这组写入口补成功和代表性失败请求，继续保留原 SQL、角色和冻结样本断言。 [T01](design-07-order-deep-modules.md#11-测试和验收矩阵) · [路由断言](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderBaselineMySqlTest.java#L863) · [迁移的写入口](../ecommerce-order/src/main/java/com/ecommerce/order/controller/AfterSaleController.java#L82) · [能力层调用](../ecommerce-order/src/test/java/com/ecommerce/order/fulfillment/OrderFulfillmentTransactionTest.java#L350)

### P3

**R07-03 · 架构检查漏掉部分禁止方向。** 本次引入的检查不足。query/internalapi 禁用名单未包含 controller，各读写包规则未全面覆盖反向 consumer 引用。本地 Feign 只从订单 client 包采集，字节码提取也限订单名前缀，因此外包 Feign/Mapper 不受同一断言保护。当前源码未发现沿漏检方向引用。建议按包归属识别 HTTP/MQ 适配器及允许的共享协作，区分外部 DTO 和注入端口。 [扫描](../ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderModuleBoundariesTest.java#L29) · [禁止方向](../ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderModuleBoundariesTest.java#L47) · [引用解析](../ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderModuleBoundariesTest.java#L229)

**R07-04 · 锁等待证据未绑定本用例的连接对。** 本方案固化测试的局限。获胜/失败线程按 SQL 断点和 latch 协调，但观察查询使用全实例的 data_lock_waits 总数，任一等待都能触发同一标记。隔离单用例、实际 SQL trace、最终状态和事件断言共同支持本轮结果；未见实际假通过。若以后并行化，同容器的其他事务可能提前放行该用例。建议记录业务 CONNECTION_ID 并将等待证据匹配到请求者与阻塞者，继续保留有界等待和结果断言。 [限定条件](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderMySqlFixture.java#L534) · [观察 SQL](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderMySqlFixture.java#L583)

**R07-05 · 两个迁移断言存在可观测性缺口。** Phase 4 的迟到支付用例保留无 CAS 与退款事件，移除了 fcd652b 中 OrderServiceImplTest 第 639–640 行的 false 返回值断言。包内写方法若误返 true，当前用例仍可通过，而事件编排会记录 PAID 成功日志。可在同包通过包内接口补回返回值检查，保留 MQ 外部结果测试。Checkout “不直接发 MQ”用例验证的 RocketMQTemplate mock 没有传给实际实例，旧用例也有同样限制；当前有效证据是 enqueue 及实库事务/消息断言。可用依赖测试明确禁止 Checkout 直接接入模板。 [迟到支付用例](../ecommerce-order/src/test/java/com/ecommerce/order/lifecycle/OrderLifecycleBehaviorTest.java#L164) · [返回值使用](../ecommerce-order/src/main/java/com/ecommerce/order/lifecycle/OrderPaymentEvents.java#L38) · [Checkout 组装](../ecommerce-order/src/test/java/com/ecommerce/order/checkout/OrderCheckoutBehaviorTest.java#L93) · [MQ 断言](../ecommerce-order/src/test/java/com/ecommerce/order/checkout/OrderCheckoutBehaviorTest.java#L515)

**R07-06 · 文档的历史路径、发布状态和运行入口需补索引。** 原设计有 8 个指向已移动/删除源码的 Markdown 链接（第 92、211、243、245、246 行）。建议改为固定提交或当前方法的链接。Phase 4 与总结中“未提交”及 35 文件如实反映报告产生时点，发布后的实际状态已是 38 文件的 fa4f41f。原 HTML 的“当前分支/待选择”也只适用于原架构审查。两份 README 的普通 Maven 命令没有说明实库测试缺环境会跳过，隔离脚本的支持用法只见阶段文档，与 CONTRIBUTING 的双语文档规则有差距。本轮只记录建议。 [Phase 4](phase-4-order-deep-modules-report.md#文件与回滚) · [最终总结](order-deep-modules-final-report.md#阶段与证据) · [贡献规则](../CONTRIBUTING.md#L24) · [中文入口](../README.md#L290) · [英文入口](../README.en.md#L281)

标准轴主要发现为包环和规则执行缺口，需求轴主要发现为包环、局部契约覆盖与断言差异。重合项在上面合并。研发范围内未另发现影响审批的重复业务算法。

## 七个能力的源码核查

| 能力 | 公开边界、实现及审查结论 |
| --- | --- |
| OrderQueries / BuyerOrderDetails / Management | 一个 OrderQueriesImpl。买家条件、商家裁剪和物流降级封装在这里；OrderViews 与 OrderMerchantScope 分别负责展示与公用权限。Page 是既有 HTTP 类型。 |
| OrderInternalApi | OrderInternalApiImpl 提供支付、发货、会员、评价、授权和对账投影。部分可见和整单财务查询分离，历史 SKU 回查保留独立规则，无写实现反依赖。 |
| OrderCheckout / SeckillIntake | 普通和秒杀为独立算法，仅共享业务归属。Checkout 依赖窄买家详情和视图；商品、券、积分、购物车协作留在原业务边界。 |
| OrderLifecycle / Events / Expiry | OrderLifecycleImpl 持有写事务，OrderPaymentEvents 做事务外预读，再进入包内 OrderPaymentWrites。读取与写代理的拆分承担真实时序职责。 |
| OrderAfterSales / Manual / Outcomes | 三个契约共用原 AfterSaleService 代理，实体响应按批准设计保留。证据通过 ShippingEvidence，发布的互斥类型只读必要 Mapper。 |
| OrderFulfillment / Claims / Events / ClaimCleanup | Claims 承担原占用写，Events 薄层为原 advance 事务保留可命名的入口，清理由专用 Job 进入证据实现。无第二套算法，包级问题见 R07-01。 |
| OrderOutboxOperations | 固定查询/汇总/批量范围、构造原 VO 与分页。依赖 common 的状态和租约机制，Publisher 独立。 |

搜索 Java、配置/XML、SPI、Bean 名称及反射字符串，未找到 OrderService、OrderServiceImpl、ShippingClaimReaper 的运行引用；剩余 Java 同名字符串仅用于退役断言。Fixture 使用真实 Spring Bean/MyBatis/事务管理器并禁用循环引用，验收了七能力的单一实现、共享代理与原事务属性。真实 Spring 装配采用手工注册和 class-based proxy，未启动完整 Boot 服务，也未额外运行 JDK proxy 模式。三条调度由注解处理器发现，未启动定时线程。 [Bean 装配](../ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderFinalAssemblyMySqlTest.java#L35) · [代理配置](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderMySqlFixture.java#L108)

## 原始事务及行为对照

| 路径 | c4cdfbb 对照、最终源码及运行证据 |
| --- | --- |
| 普通下单、秒杀、结算重放 | 对照旧 createOrder 与 place 的方法体，核心商品、验券、落订单/明细/Outbox、积分、券 use 顺序保留；主要差异是响应抽取。相同或不同指纹争唯一键后按原 FOR UPDATE 重读。普通及秒杀各自 REQUIRED，首次空明细、重放已存视图、恢复完整详情与原样本相符。 |
| Checkout 补偿、清车 | 注入异常后确认订单/明细/事件同事务回滚。券 rollback synchronization 已登记，由 REQUIRES_NEW 的独立连接持久化；积分方法体异常按原 catch 释放，外层事务回滚窗口见 BUG-07-002。清车按买家查询、实购数量及首个 SKU 行标识调用原 Feign，原降级和 Result 未变。真实下游清车结果未联测。 |
| 支付、关闭、库存确认及补偿 | 对照原确认/补偿函数和锁 SQL。日志显示事务外预读，按消息单号事务内 FOR UPDATE，再同连接 CAS 与推荐 Outbox。推荐沿用预读对象，截止等号、迟到退款、重复标记、人工重试均保留。库存确认是原单一条件 UPDATE，无新事务；逐单关单继续提交或回滚。 |
| 售后 | 旧申请、审核、重试、人工退款及结果逻辑与新接线对照。审核仍只锁 case，重试及结果先锁订单；原 attempt、迟到分支、历史商家规则及 GET 资格副作用保持。独立连接在 noRollbackFor 拒绝后看到唯一 SENT。 |
| 履约及证据 | claim 原锁顺序为订单锁、状态/库存检查、核实其他占用、人工退款 key 短路或 case 锁、upsert。原确认、条件释放、人工/调度过期核证 SQL 未变。重构前后 advance 完全一致。受控仓储撤销调用在本地回滚后仍被观测，未联测远程持久化。 |
| Outbox 运维 | order 范围用于查询、汇总和批量；单条按 ID，summary 忽略 status；状态白名单、未到期租约、过期 SENDING、旧租约 CAS、SENT 拒绝和原错误信封均有测试。Publisher/common 与 c4cdfbb 相同。 |

[Checkout](../ecommerce-order/src/main/java/com/ecommerce/order/checkout/OrderCheckoutImpl.java#L100) · [支付路由](../ecommerce-order/src/main/java/com/ecommerce/order/lifecycle/OrderPaymentEvents.java#L22) · [生命周期写](../ecommerce-order/src/main/java/com/ecommerce/order/lifecycle/OrderLifecycleImpl.java#L118) · [人工退款](../ecommerce-order/src/main/java/com/ecommerce/order/service/AfterSaleService.java#L151) · [占用](../ecommerce-order/src/main/java/com/ecommerce/order/fulfillment/OrderFulfillmentClaims.java#L28) · [运维](../ecommerce-order/src/main/java/com/ecommerce/order/outboxoperations/OrderOutboxOperationsImpl.java#L19)

## 真实并发 19 条及测试资产

脚本以随机回环端口、tmpfs 和按次生成凭据启动一次性 MySQL，载入原 DDL 与迁移，验证沙箱标记后执行 DML。common 使用独立库；事务观察 DataSource 不加入业务事务。线程断点和 latch 控制进度，观察 performance_schema.data_lock_waits 后放行。业务并发未以 sleep 替代等待证据，脚本中的 sleep 用于容器启动探针。R07-04 记录了观察粒度。订单 reactor 与全仓日志各有 19 次 LOCK_WAIT observed=1，SQL trace 与用例的状态、影响行数、事件及回滚断言共同核验。

| 测试及对照范围 | 路径数 | 核心断言 |
| --- | ---: | --- |
| [OrderBaselineMySqlTest](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderBaselineMySqlTest.java#L71) | 8 | 支付/取消、支付/到期、占用/售后申请、占用/人工退款各双向。订单状态、失败码、事件或拒绝凭证。 |
| [OrderCheckoutTransactionTest](../ecommerce-order/src/test/java/com/ecommerce/order/checkout/OrderCheckoutTransactionTest.java#L197) | 2 | 同指纹重放、异指纹拒绝，唯一成功记录与真实锁读。 |
| [OrderLifecycleTransactionTest](../ecommerce-order/src/test/java/com/ecommerce/order/lifecycle/OrderLifecycleTransactionTest.java#L480) | 4 | 重复支付、重复库存补偿、管理取消/支付、买家取消/超时。 |
| [OrderAfterSalesTransactionTest](../ecommerce-order/src/test/java/com/ecommerce/order/aftersale/OrderAfterSalesTransactionTest.java#L180) | 3 | 重复申请、审核、退款结果，锁内状态和事件数量。 |
| [OrderFulfillmentTransactionTest](../ecommerce-order/src/test/java/com/ecommerce/order/fulfillment/OrderFulfillmentTransactionTest.java#L109) | 2 | 重复占用、确认对释放，确认后释放实际影响 0 行。 |

对照旧 OrderServiceImplTest 的 51 个执行实例，最终 Checkout 25、Queries 8、Lifecycle 12、InternalApi 原对账 1、OutboxOperations 5。旧商家 11（10 列表、1 单号）、积分 6、支付消费者 5、Saga 2 均有对应执行。委托、代理和反射结构断言由同一行为入口替代，迟到支付与空洞 MQ mock 的缺口见 R07-05。Saga 仍用受控依赖验证跨模块载荷和路由，真正的事务由单独实库测试验证。故障注入用例断言异常根因或业务码及回滚结果，未发现吞异常后仅凭测试计数判通过的关键事务用例。

黄金比对器只读 classpath，检查字段集合、类型、数组顺序、数值与 null；对生成 ID 校验格式及同场景关联，生成时间规范化保留格式，创建时间与截止关系另有明确断言。未找到自动生成或写回黄金样本的入口。另独立解析 Phase 0 附录，36/36 HTTP、9/9 MQ 的存储及 wire 载荷、1/1 拒绝凭证与当前冻结文件逐 JSON 值相等。 [比较器](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/GoldenJson.java#L44)

## 契约及 T01–T14 审查

静态提取基线和当前 Controller annotations 得到 39 条相同的 method/path 与参数绑定，运行时唯一集合通过。36 个黄金资源名都有实际调用，另有授权及运维专项。Long 字符串、金额、枚举、时间、分页、null、业务码与 HTTP 信封由现有样本或专项覆盖。生产 Feign 声明、DTO 和 Gateway 路由规则无差异；网关测试校验公开/内部路径及平台、商家、买家权限，真实 monitor/Feign 网络未运行。

六个消费者的 topic/group 注解及 DTO 泛型在 diff 中保持一致（支付、库存确认、秒杀、交运、签收、退款结果）。9 个生产 topic 经真实 Outbox INSERT 核对存储，再用真实 Publisher、Template、本地 converter 将冻结样本交给 Producer 替身验证 wire 与 SEND_OK 更新。另验 SENT 退款拒绝凭证留库及不发送，未连接 Broker。注册恰有 closeExpiredOrders、ShippingClaimCleanupJob.cleanup、OrderOutboxPublisher.publishPending 三项，原配置键及默认批次未变。 [路由](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderBaselineMySqlTest.java#L863) · [wire](../ecommerce-order/src/test/java/com/ecommerce/order/baseline/OrderBaselineMySqlTest.java#L624) · [调度](../ecommerce-order/src/test/java/com/ecommerce/order/architecture/OrderFinalAssemblyMySqlTest.java#L84)

| 验收 | 证据及边界 |
| --- | --- |
| T01 | 39 路由注册、36 份黄金；未覆盖所有写入口的请求/响应，见 R07-02。 |
| T02 | 支付同/异用户、缺单、会员、发货、评价、整单授权及对账投影有实库或本地 MVC 证据。 |
| T03 | 分页/逻辑删除、摘要、买家越权和物流降级有实库及单测。 |
| T04 | 真实同/异指纹竞争、SKU、券/积分及首次/重放/恢复通过。 |
| T05 | 重复、截止等号、空支付时点、输 CAS 和迟到补偿通过。 |
| T06 | 重复秒杀、库存与 Saga 路由、退款重放及乱序履约通过本地验证。真实 Broker 重试未执行。 |
| T07 | 历史 SKU/SPU 语义、平台显式 null、部分可见与整单权限。 |
| T08 | 摘要异常和轨迹查单失败/异常路由通过。实际 Feign 调用未执行。 |
| T09 | 历史请求号/指纹、NULL SPU、旧履约及金额形状由 fixture 验证，目标历史数据分布未知。 |
| T10 | 原 19 路径及影响行数、持久化状态、事件断言通过。没有把它们当成死锁/超时注入覆盖。 |
| T11 | 同连接写入与故障回滚、人工拒绝独立提交通过。真实提交应答丢失未复现。 |
| T12 | 代理、REQUIRES_NEW、noRollbackFor、事务外副作用通过。动态验证范围为 class-based proxy。 |
| T13 | 七能力、旧类型及 Bean 装配通过，包环和规则漏判见 R07-01、R07-03。 |
| T14 | 全部指定 Maven 测试、网关及分步打包成功，单次 clean verify 未重跑。 |

## 五个历史 BUG 的最终状态

| 编号 | 证据与触发 | 优先级、已知保护、未知及关闭条件 |
| --- | --- | --- |
| BUG-07-001 | c4cdfbb 的明细为普通读，与现在一样紧跟同指纹唯一键输方的 FOR UPDATE。真实用例确认当次可返回空明细、新事务可恢复，唯一订单、明细及一组事件保持。 | **P2**。影响当次响应；已提交订单和可恢复性仍在。生产分布未知。独立评审当前读或新事务方案，在 RR 竞争及锁风险用例中证明详情与落库符合批准语义。 [实库竞争](../ecommerce-order/src/test/java/com/ecommerce/order/checkout/OrderCheckoutTransactionTest.java#L197) |
| BUG-07-002 | 方法体正常返回后外层回滚，券补偿提交，积分不走同步 release。会员 reserve 先扣 available_points，默认一小时过期，任务每 60000ms 扫描仍 RESERVED 的到期记录，仅在查单业务 404 时 cancel/release。无订单提交的场景可能没有取消事件。 | **维持 P2，先核查巡检；发现持续积压或批量长期占用时升级 P1**。触发需使用积分且遇外层回滚或不确定窗口。实库用例使用会员替身，证明窗口，但真实最终释放及生产数据未知。关闭需用真实端到端回滚、回收与重试测试证明积分恢复、无重复返还。 [Checkout 回滚](../ecommerce-order/src/test/java/com/ecommerce/order/checkout/OrderCheckoutTransactionTest.java#L500) · [会员扣减和到期](../ecommerce-member/src/main/java/com/ecommerce/member/service/impl/PointsReservationServiceImpl.java#L60) · [回收任务](../ecommerce-member/src/main/java/com/ecommerce/member/consumer/OrphanPointsReservationJob.java#L23) |
| BUG-07-003 | 原公开写签名可接受与消息单号不同的预读对象。现在仅 Events 在生产调用包内写能力，先按同一消息号预读。真实消费者用例在两次读之间修改同一单的用户，验证推荐沿用预读、状态按锁定对象写。 | **仅旧入口风险关闭**。原两次读取的快照差异、支付及推荐的其他一致性风险仍分别治理。 [事件编排](../ecommerce-order/src/main/java/com/ecommerce/order/lifecycle/OrderPaymentEvents.java#L23) · [推荐来源复测](../ecommerce-order/src/test/java/com/ecommerce/order/lifecycle/OrderLifecycleTransactionTest.java#L160) |
| BUG-07-004 | 原单列 spu_id 查询可能映射 null 元素，支付 CAS 后遍历抛 NPE，事务回滚。真实消费者测试观测更新 1 行、最终 PENDING、Outbox 0。DDL 允许 NULL。付款模块可已写成功并投递原消息，重复处理会再次遇到同数据。 | **建议 P1 核查历史存量和已付未流转订单**。触发需有 NULL SPU 明细和待确认付款。普通新订单有商品快照校验，原超时和迟到补偿仍存在，未验证目标环境退款及时性或实际受影响量。关闭需只读对账确认存量，隔离验证消费者重放并证明无困在 PENDING 的已付订单，处理推荐信息缺失时不破坏状态/退款语义。是已存在的业务缺陷。 [DDL](init.sql#L294) · [写事务](../ecommerce-order/src/main/java/com/ecommerce/order/lifecycle/OrderLifecycleImpl.java#L137) · [真实消费者用例](../ecommerce-order/src/test/java/com/ecommerce/order/lifecycle/OrderLifecycleTransactionTest.java#L232) · [付款事件](../ecommerce-payment/src/main/java/com/ecommerce/payment/service/impl/PaymentServiceImpl.java#L98) |
| BUG-07-005 | 原 REFUNDED 且库存已保留的订单收到两次全单履约，实库见两行库存消耗 Outbox。原库存侧有订单级串行化、topic/orderNo 幂等及唯一键、取消记录保护和数量条件更新。替身测试覆盖重复调用不再 consume。 | **P2 重复事件治理**。已确认重复写事件，实际重复投递和库存扣减均未验证。关闭需真实跨服务重放、事务及库存数量证据，再评审产生端去重。 [订单实库](../ecommerce-order/src/test/java/com/ecommerce/order/fulfillment/OrderFulfillmentTransactionTest.java#L291) · [库存处理](../ecommerce-inventory/src/main/java/com/ecommerce/inventory/service/impl/InventoryMessageServiceImpl.java#L104) |

## 正式复跑

执行原隔离脚本的四步命令，逐步重定向到下面的日志。镜像 mysql:26.10.0.1，SELECT VERSION() 返回 26.10.0。隔离容器正常退出清理，整体退出码 0。

~~~bash
scripts/test-order-phase1-mysql.sh -- bash -e -c '
  mvn -B -ntp -pl ecommerce-order -am test
  mvn -B -ntp -pl ecommerce-gateway -am test
  mvn -B -ntp -fae clean test
  mvn -B -ntp -Dmaven.test.skip=true package
'
~~~

| 步骤 | 实际结果 | 日志位于 /tmp/ecommerce-order-final-review.19aqXC/ |
| --- | --- | --- |
| 订单 reactor | 526，其中订单 305，0 失败/错误/跳过，19 条锁等待 | order.log |
| 网关 reactor | 94，其中网关 36，0 失败/错误/跳过 | gateway.log |
| 全仓 clean test | 1221，0 失败/错误/跳过，19 条锁等待 | all-test.log |
| 分步 package | BUILD SUCCESS，按指定参数不运行测试 | package.log |
| 环境及整体退出 | MySQL 26.10.0，退出码 0 | mysql.log、exit-status |

未运行生产库、真实网关网络、跨服务 Feign/Broker 联调、JDBC 提交失败、远程执行成功但应答丢失、远程仓储实际撤销后本地回滚或业务负载测量。隔离 MySQL 尚非强制 CI。单次 clean verify 的 Saga 类路径问题未重跑，现有两个 Saga 实例在指定分步构建实际执行。

## 文档准确性、回滚与审批

三份最终文档对原始 33f5c6b 与实施前 c4cdfbb 的区分正确，两处原接口均有 25 个声明、旧实现均为 1051 行。最终订单生产 77 个 Java 文件及 4118 行，订单测试 43 个 Java 文件及 9082 行，计换行并包含空白和注释。初始“四个主要接口”是原架构起点，最终装配的是七个窄能力。原 HTML 第 1673 行把 9 个协作者中的远程客户端写成 6 个，原构造字段实际为 2 Mapper、5 Feign、2 Outbox 协作者，最终总结采用正确口径。先前的测试总数与本次一致；测试规模未用于推断覆盖率或性能。文档时间、断链与 README 建议见 R07-06，T01–T14 的部分验证见前表。

**建议提交文件清单**仅含 docs/order-deep-modules-final-code-review.md。Phase 4 已发布，当前没有需重提的阶段实施文件；本轮没有需要自动回退的 P0/P1 新问题。

**独立回滚**以 fcd652b 为 Phase 4 前的验收版本。若人工后续决定回退，可反向应用 fa4f41f 的 Phase 4 增量，恢复原运维和兼容层，再复跑订单 288／全仓 1200 的 Phase 3C 基线并核对 19 条锁等待。该提交还含三份后来纳入的既有文件，保留它们时需按 Phase 4 文件清单而非整个提交回退。整套 07 如需回滚，逆序处理 4 → 3C → 3B → 3A → 2 → 1，保留 c4cdfbb 的候选 01；无需迁移数据库或消息。

**最终审批建议**为有条件通过。R07-01 由架构所有者决定满足精确包层 T13，或明示审批采用能力/Bean 图边界；R07-02 待单独补齐 HTTP 行为。优先核查 BUG-07-004 的生产数据与历史付款，BUG-07-002 先核查积分释放和积压，BUG-07-005 继续区分事件重复与下游扣减。隔离套件 CI、完整 Boot/网络联调、真实失败窗口、Saga 构建及报告索引保留为独立技术债。审查到此停止。
