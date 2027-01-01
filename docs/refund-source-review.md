# 支付与退款来源校验复核

基线 `7fec00d`。**B/C 设计可行。** C 中的非 V2 未创建场景只能用 LEGACY。建议明确覆盖 OPEN、两种 ABORT 和两种 LEGACY 拒绝状态，B 则逐一验证三种非 V2 来源。以下为静态审查，未执行 B/C。

## 合法样本与预期

对照 `ecommerce-common` 的 `CheckoutV2.Source` 构造器和 `ecommerce-payment` 的 `RefundLedger.verify`。下表假定已启用、响应码 200、数据非空、订单一致且传入的买家为空或匹配。每个并列值单独构造一例。

| Origin | Phase | Decision | verify |
|---|---|---|---|
| V2 | REGISTERED | null | 拒绝 |
| V2 | ACCEPTED | COMMIT | 放行 |
| V2 | ACCEPTED | OPEN、ABORT | 拒绝 |
| V2 | CLOSED | ABORT | 拒绝 |
| LEGACY | CREATED | null | 放行 |
| LEGACY | LEGACY_READY、FAILED | null | 拒绝 |
| SECKILL、HISTORICAL | CREATED | null | 放行 |

统一使用非空订单号、正数 userId、空 Map、null userCouponId 和 0 积分。V2 必填 intentId，有决策时 decisionVersion 必须非空且非负，可用 1L。LEGACY 必填 generation。REGISTERED 搭配 ABORT、CLOSED 搭配 COMMIT 或 HISTORICAL 搭配 FAILED 都会在构造时失败。先构造样本，再把 verify 调用放进异常断言。

## 调用语义

`PaymentServiceImpl.source` 在 ledger 缺失时直接返回 null。因此只测服务的兼容路径无法证明真实 ledger 的关闭行为。

- pay 传请求订单号和调用者 userId，取得来源后还会核对订单查询结果。
- refundAfterSale 传请求订单号和 userId，进入售后处理后调用 checkOwner。
- requestManualRefund 先查支付记录和状态，再用支付记录的 userId 校验。该处依赖异常阻断向订单服务提交手工退款。商家入口另有商家归属检查。
- refundCompensation 传 null 买家，仅跳过 verify 中的买家比较。订单和状态仍需匹配。后续 checkOwner 在来源与支付记录均存在时再核对订单和买家。

## 现有覆盖和补测建议

`RefundLedgerMySqlTest` 受 PAYMENT_TEST_PORT 环境变量限制。其客户端替身检查凭证和事务，覆盖 V2 COMMIT、历史订单补偿、OPEN 拒绝和错买家，但按入参回填订单号且总返回成功响应，无法发现错单、响应异常或凭证以外的传参错误。支付模块其余测试未直接引用 RefundLedger。

**B** 真实构造 ledger。关闭时模拟表数 0、三项凭证均为空串，断言返回 null 且来源客户端无交互。启用时模拟表数 3、guard 查询返回单元素列表 [true]，使用三份互异的 32 位字母数字测试凭证。成功时断言返回原 Source 实例，客户端仅调用一次，参数为请求订单号和 payment-order-source 凭证。覆盖匹配买家与 null 买家成功。

**C** 从合法成功样本每次只改变一个条件。分别测试 null 响应、携带合法数据的非 200 响应（可对成功 Result 调用 setCode）、200 空数据、错单（匹配买家和 null 买家各一次）、同单错买家及表中拒绝项。断言 IllegalStateException 和消息 `Unverified checkout source`，核对调用参数，避免模拟未命中返回 null 造成误通过。另让客户端抛出指定异常，断言原异常实例透传。

直接构造无法验证 Spring 的 NEVER 事务拦截、Feign 请求头映射或后续归属检查。B/C 的验收范围是离线 Maven 运行目标测试，日志需显示实际执行数大于零，失败、错误和跳过均为零，无需连接数据库。
