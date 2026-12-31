# 03 会员积分分支 HTTP 操作隔离审查

**建议补离线测试。** 本地 `7fec00d` 与 `origin/master@92fb9e1` 的会员 checkout 实现、共享 CheckoutV2 和 MemberLedgerTest 无差异。两版 MemberLedgerTest 依赖 MySQL，直接调用 driver.get，未验证三路 HTTP 绑定和拒绝响应。旧积分预订、释放测试走其他入口，远端 OrderPaidConsumerTest 模拟了驱动。历史验收 t-b8b47aba 已通过，覆盖支付退款分页，与本项无重复。

对照架构评审、remaining-options 和 checkout-03 的 impl-member、implementation-final，逐操作凭据已有约定。CheckoutDriver.auth 按字符串拼接 `checkout.v2.tokens.order-member-<操作>`，误写操作名可能放行另一操作的凭据。当前三处调用与约定一致，风险在后续回归。

## 建议验收

用 standalone MockMvc 加载真实 CheckoutDriver，通过请求代理读取当前请求头，模拟账本、订单及其他外部依赖。独立写定路径 `/internal/checkout/v2/branches/{key}` 和头名 `X-Checkout-Token`，为 prepare、abort、get 分配互异的 32 位字母数字假令牌。三路共用合法积分身份，每路仅改变请求头。

| 请求 | 本操作令牌应返回 200，核对业务码、回执身份和状态 | 调用核对 |
| --- | --- | --- |
| POST 路径追加 /prepare | 来源 V2、OPEN，身份、积分摘要和数量匹配 | 查订单来源后调用 ledger.prepare，避免命中已有回执分支 |
| POST 路径追加 /abort | 来源 ABORT，身份、积分摘要及决策版本匹配 | 查订单来源后调用 ledger.abort |
| GET 原路径 | 账本返回已有回执 | 仅调用 ledger.get(key) |

每路分别传另两种令牌、缺头、重复两次正确头、无关合规令牌，共 15 个拒绝场景。均应返回 403，所有业务依赖零交互。保持合法请求体，避免绑定失败掩盖鉴权结果。建议临时错配操作名确认测试失败，还原后复测。

本次仅静态审查。该方案不验证启动配置、网关或真实事务，放量仍需完成联调验收矩阵。回滚可删除新增测试和本文。
