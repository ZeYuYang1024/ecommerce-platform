# 03 普通下单的事务、重放与恢复审计

基线 `f331f2d`。核心结论是订单、明细、创建事件能随订单库事务共同回滚，但会员、券服务在提交前已经可能写成功。**当前恢复接口只能找订单，无法判断一次未落单的远程写是否发生。** 外层回滚、提交确认丢失和进程退出需要分别处理。本文只做静态核对，测试段记录仓库中可复查的断言。

沿用 [07 Phase 2](../phase-2-order-deep-modules-report.md) 的 Checkout 边界和 [4.1 收敛报告](../phase-4.1-order-deep-modules-closure-report.md) 的取证口径。下文 O、T 分别代表 `ecommerce-order/src/main/java/com/ecommerce/order/`、`ecommerce-order/src/test/java/com/ecommerce/order/`。C、I、Q 分别代表 `ecommerce-common/src/main/java/com/ecommerce/common/`、`ecommerce-inventory/src/main/java/com/ecommerce/inventory/`、`ecommerce-coupon/src/main/java/com/ecommerce/coupon/`。P 指 `O/checkout/OrderCheckoutImpl.java`。行号均对应上述基线。

## 1. 源码事实 · 普通创建的执行次序

`O/controller/OrderController.java:18–33` 的 POST `/api/v1/orders` 接收 X-User-Id 和校验后的请求，调用 Checkout 代理。P:99–100 的 `@Transactional` 默认 REQUIRED，直接从该入口进入时由代理包围整个方法，已有事务时加入调用方事务。控制器无外层事务声明。秒杀独立创建，不能把普通下单时序外推至秒杀。

|顺序与定位|操作及可见性|
|---|---|
|1 · P:101–125|拒绝空明细、非正 SKU 或数量。有请求键才计算指纹并普通查询订单。已有行走重放或冲突，跳过以下创建步骤。|
|2 · P:125–142、240–263、391–431、522–545|事务内 Feign 批查商品。按返回数量、SKU 覆盖、SPU、上架状态及非负价格校验，以商品快照算总额和分商户小计。带券则同步 verify，检查业务结果、有效性及折扣在零与总额之间。按券后金额限制积分抵扣，正积分要求开关开启、比例为正且整除。|
|3 · P:143–176|生成雪花主键和订单号，写入 PENDING 订单，含请求键、指纹、收货信息、秒级创建时间及金额、券、积分快照。仅此 insert 捕获 DuplicateKeyException。|
|4 · P:178–209、434–456|逐请求行插入明细，保存商品、规格名称、商户范围及金额快照。按原行组装 skuId、quantity 列表，整单 enqueue 一条 order-created。此时三类写均未提交。|
|5 · P:211–216、488–520，O/mapper/OrderMapper.java:22–23|需要正积分才调用会员 reservePoints，传用户、订单号、ORDER_DEDUCTION、积分数及 `reserve:{orderNo}`。只接受 200、数量匹配、预留号非空白的响应。先赋内存预留号再按订单 id 更新数据库，Mapper 返回 void，调用方不核对影响行数。|
|6 · P:218–238、277–290|带券时先尝试注册事务同步，再同步 use，参数只有券实例 ID 和订单号。空或非 200 响应抛错。最后构造 created 视图。目标方法返回后才由拥有事务的边界决定最终提交。|

**推断** 商品和验券等待延长事务时间。订单 insert 后，预订和用券等待还会延长唯一键竞争及连接占用。并发相同请求可能在等待插入前已各做一次远程读。当前没有据此测出的生产锁等待或延迟分位值。

## 2. 源码事实 · 请求键决定可恢复范围

- `O/dto/request/CreateOrderRequest.java:15–40` 允许 null 键，提供时匹配 `[a-z0-9_-]{1,64}`。P:143–153、587–590 有键时取 C 加 SHA-256(userId + ":" + requestId) 前 31 位大写十六进制，无键时取时间串加六位 nanoTime 派生值。无键跳过查重，重发可能再建单，唯一冲突原样抛出。
- `docs/sql/migrations/2026-11-28-checkout-operations.sql:1–9` 增加可空键、指纹及唯一索引 `uk_order_checkout(user_id, client_request_id)`。脚本只据表及键列是否存在决定是否执行，已有键列而缺索引的库要另行核验。P:292–296 的查询同样限定用户和键。
- P:114–124、346–389 按长度前缀编码姓名、电话、地址，再拼启用时的积分请求数（未启用取 0）、券 ID、按 SKU 排序汇总的数量，UTF-8 摘要。客户端价格、名称、行序不参与。相同 SKU 拆行可得相同指纹，但首次商品查询仍校验返回行数。普通命中先比券 ID，再比指纹，省略原券也冲突。旧行有键无指纹可 GET，新的带键 POST 会报 CHECKOUT_CONFLICT。
- P:168–176 捕获插入冲突后，有键才按相同范围 `FOR UPDATE` 读，查不到仍抛原异常，查到走指纹校验和明细查询。此分支没有单独比较券列，依赖已存指纹。它不处理锁超时、死锁或先发生的验券失败。

|入口|实际视图及边界|
|---|---|
|首次 POST|O/query/view/OrderViews.java:23–32 用空明细和空履约摘要。|
|重复 POST|P:346–350 读取存量明细，不查履约，不限制订单状态。O/mapper/OrderItemMapper.java:10–12 是普通读。并发败方可能锁读到胜方订单，却沿用最初查无订单时的快照而读不到明细。T/checkout/OrderCheckoutTransactionTest.java:219–273 明确断言此时为空、另起请求为一行。不能承诺每次返回相同 JSON。|
|GET /api/v1/orders/checkout/{requestId}|O/controller/OrderController.java:55–59、P:298–307 无自建事务。未命中报 ORDER_NOT_FOUND。命中后 O/query/OrderQueriesImpl.java:53–64 按主键重查、核对买家、装配明细及履约摘要，最后补回首次查询的券 ID。不中断在途创建，也不查远程占用或补投消息。|
|POST /api/v1/orders/no/{orderNo}/cart-cleanup|同控制器:61–65、P:309–344 独立清车。取消或退款跳过，按 SKU 聚合已购量，只取首个匹配购物车行并限量，Feign 5xx 或 RetryableException 转不可用。清车失败应独立重试。|

## 3. 源码事实 · 两条 Outbox 路径

1. P:201–209 和 `C/outbox/OutboxServiceImpl.java:41–63` 在调用事务插入 PENDING，聚合为 order、订单号。order-created 的 transactionId 为新雪花字符串，idempotencyKey 为 `order-created:{orderNo}`，与客户端请求键分离，见 [事件契约](../event-metadata.md)。本地回滚即无此创建事件。
2. P:265–290 仅在同步激活时注册，afterCompletion 仅对 STATUS_ROLLED_BACK 调用 `O/outbox/CouponReleaseOutboxService.java:18–22` 的 REQUIRES_NEW，另写 coupon-release（`C/dto/CouponReleaseMessage.java:15`），载荷为券 ID 和订单号。回调异常仅记警告。原事务结束到新事务提交之间存在丢失窗口。
3. `O/OrderApplication.java:12`、`ecommerce-order/src/main/resources/application.yml:44–48`、`O/outbox/OrderOutboxPublisher.java:32–78` 显示订单仍用自己的定时发布器，默认固定延迟 5 秒、批量 50。券消息按专用类型、创建事件按默认库存类型反序列化，syncSend 仅 SEND_OK 才尝试 markSent。未确认或运行时发送异常走 markFailed。不能从公共 Relay 的本地验收推定订单已切换。
4. `C/outbox/OutboxServiceImpl.java:20–24、65–115` 扫到期且未耗尽次数的 PENDING、FAILED、SENDING，条件更新抢 120 秒租约，按租约回写。发送成功后进程退出或回写失败可重发，默认 20 次上限耗尽后退出自动扫描。投递允许重复，SENT 也不证明业务消费完成。
5. `I/consumer/InventoryDeductListener.java:12–25`、`I/service/impl/InventoryMessageServiceImpl.java:46–84` 按订单加锁和事件日志防重，先到取消可阻止扣库。成功同事务记录预留事件，指定库存业务失败先回滚，再另起事务记录失败并按取消情况补偿。创建成功不能直接解释为库存已就绪。

## 4. 反例时序与故障判定

下表按源码分支推演，标有测试的行只说明对应断言。P:178–237、547–564 的 catch 仅覆盖明细开始至视图构造的 RuntimeException。已有预留号时在订单事务退出前同步 releasePoints，键为 `release:{orderNo}:ORDER_CREATE_FAILED`，不检查返回码，异常仅记录，再抛原错。没有预留号直接返回。

|故障切点及先后顺序|结果与残余风险|
|---|---|
|明细或创建事件写失败 → 回滚|尚未发起远程资产写。订单、明细、创建事件应全部消失。|
|会员已预订 → 响应丢失、超时或数量不符 → 本地抛错|内存尚无预留号，释放被跳过，券回调也尚未注册。查无订单不能证明积分已释放。|
|已拿预留号 → 回填 SQL 抛运行时异常|可尝试释放积分，尚未注册券补偿。若释放返回失败信封，当前路径无持久重试记录。|
|券 use 已发出 → 超时或业务拒绝 → 回滚|已知积分先尝试释放，确定回滚再写券释放。若释放先于迟到的 use 执行，释放可能更新零行，随后券才被占用。业务拒绝也会触发相同回调。|
|place 正常返回 → 外层 setRollbackOnly → 外层回滚|BUG-07-002。三类本地创建写消失，券回调仍可提交，积分 catch 已退出。T/checkout/OrderCheckoutTransactionTest.java:501–517 有该断言。|
|方法返回 → 事务管理器提交抛错|方法体 catch 不再执行。若最终通知 ROLLED_BACK，券可尝试补偿。若 UNKNOWN 或无通知则无此补偿。若数据库已提交但确认丢失，订单和创建事件可能均在，按异常直接释放会伤及有效订单。实际通知状态取决于故障点和事务管理器，待注入。|
|远程成功 → 提交前宕机，或回滚后新事务提交前宕机|进程内 catch 和同步回调均不能提供持久保证。即使数据库最终回滚，订单侧也可能没有任何可扫描的创建或补偿行。|
|数据库提交成功 → HTTP 响应丢失|有键可从新连接按买家和键恢复，重放核对指纹。无键无法靠该接口关联。提交在途的一次未命中不可当作终局。|

**跨尝试反例（推断，待联调）** A 带键 K 用券后订单回滚，释放消息 R 延迟。R 首次送达使券可用。B 用同一买家和 K 再下单，因 A 没有订单行而可以重新计算价格、指纹，订单号仍相同。B 验券、用券并提交后，R 重投。`Q/consumer/CouponReleaseListener.java:19–22` 直接转调 `Q/service/impl/CouponServiceImpl.java:405–407`，`Q/mapper/UserCouponMapper.java:15–17` 只按券 ID、已用状态、订单号更新，仍会匹配 B。此例即使首次释放正确也成立。测试须区分消息重投和业务尝试，验证重复送达时券的最终绑定。相同订单号还会复用积分 reserve 键，需核实旧预留终态能否被误当成功。

## 5. 测试证据与后续门禁

下列路径相对 T。实库类 `checkout/OrderCheckoutTransactionTest.java:53–54`、`baseline/OrderBaselineMySqlTest.java:38` 受 ORDER_PHASE1_MYSQL_PORT 控制，连接配置见 `baseline/OrderMySqlFixture.java:334–348`。缺变量时跳过不能计作通过。远程客户端替身不能证明对端真实提交。

|已有测试源码|可复核的范围|
|---|---|
|checkout/OrderCheckoutTransactionTest.java:99–209、274–318|代理事务与恢复边界、同键重放、异参和换券冲突、跨买家、空键碰撞、历史无指纹。|
|同类:210–273、352–444|同参和异参并发，双连接、锁读、两次商品及验券调用、一次用券，另有积分和券调用次序及事务断言。|
|同类:445–517|释放积分抛错仍保留原业务错误、两连接写 Outbox、第二次插入失败后无券补偿行、外层回滚。|
|baseline/OrderBaselineMySqlTest.java:156–222、392–405|三类写共同提交或回滚、独立补偿连接、首次及重放和恢复 HTTP 黄金样本。|
|checkout/OrderCheckoutBehaviorTest.java:136–149、266–348、414–532，checkout/OrderCheckoutPointsReservationTest.java:74–201|以断言为准，名称称省略券可返回的测试实际期待冲突。另覆盖可信商品、消息元数据、比例、预留失败及明细失败不预订。|
|outbox/OrderOutboxPublisherTest.java:60–170，transaction/OrderSagaFlowContractTest.java:76–145 及后续|发送确认、抢占失败、回写异常和库存成功或失败补偿契约。不能替代 Broker 重投及跨库资产对账。|

**待验证，建议作为实施门禁**

1. 分别在 JDBC commit 调用前、数据库已提交但客户端未收到确认时注入异常。用独立连接记录订单、明细、预留号、两类 Outbox、同步完成状态及响应，另测外层回滚。已提交订单不得误释放，未提交尝试的资产最终可追踪并释放，未知结果必须可复查。
2. 远端落库后断响应、订单进程退出、补偿新事务失败分别注入。重启后核对会员余额与预留流水、券绑定及订单事实，不能只断言调用次数。要求无永久孤儿，无有效订单失去抵扣依据。
3. 同键并发加入首方回滚、第二方改参、旧释放重投、释放早于使用、库存事件重发。记录隔离级别、锁等待、各次请求与事件标识。要求至多一个有效订单、一次有效扣减，旧补偿不能释放新占用。对首次、竞争败方、后续重放、恢复分别比对视图，若修正空明细行为需显式审批契约差异。
4. 用真实消息链路模拟 SEND_OK 后回写前退出、租约过期和重试耗尽，验证消费幂等及人工恢复后资产终态。保留无键、无指纹、跨买家和独立清车回归。本轮未启动服务、数据库或执行这些实验。
