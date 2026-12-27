# 架构方案复核

对照 master `35a941f` 与 architecture-review-2026-12-26.html，静态复核，未查生产。**首选 03，验证崩溃后券和积分能否恢复。**



| 方案 | 当前证据 | 剩余决策 |
| --- | --- | --- |
| 01 Outbox 投递 | 已有 DefaultOutboxRelay。phase-4.1-local-closure-review.md 确认本地验收通过。 | Phase 4 生产发布未完成，试点和 Phase 5 待授权。 |
| 02 Saga 上下文 | `1530fc2` 已移除内存上下文和协调器。PaymentServiceImpl 直接构造 OrderPaidMessage。 | 已完成，保留重放测试。 |
| 03 收银台 | OrderCheckoutImpl.place 已独立，仍在本地事务内同步预订积分、用券。 | 验证提交前崩溃。 |
| 04 手工退款 | AfterSaleService 用 Outbox 记录拒绝、查询请求，PaymentServiceImpl.manualRefundResult 查退款事件。 | 清理消息可能影响判重和结果查询。需持久化退款状态并兼容历史请求。 |
| 05 发货占用 | OrderFulfillmentClaims 已封装 占用与释放。物流 ManagedOutboundService.processPending 仍跨服务释放占用。 | 先验证租约过期与取消重试竞态，再决定是否合并状态机。 |
| 06 双账本 | inventory 的 StockServiceImpl.setStock 调逻辑库存，warehouse 的 reconcileCount 调实物库存。 | 先定义在途、占用与可售量口径，按 SKU 只读对账。 |
| 07 订单拆分 | OrderInternalController 已独立，order-deep-modules-final-report.md 记录七个能力本地验收。 | 补真实跨服务联调。 |
| 08 契约归属 | MessageJsonContractTest 覆盖 17 种消息，物流与订单 仍各有 FulfillmentSummaryVO。 | 明确物流维护响应契约，先测消费端兼容，再拆包。 |
| 09 商家归属 | AdminWarehouseController 已用 MerchantTenantSupport，OrderMerchantScope 仍经 getSpuIdsByMerchant 兼容旧数据。 | 补旧单归属回填与商品查询失败时的越权回归，再退役回查。 |

## 优先级

`OrderCheckoutImpl.java:99–238, 284–288, 501–556` 中，订单、明细和 order-created Outbox 先写入同一未提交事务，随后调用 reservePoints，再注册回滚回调并调用 couponClient.use。运行时异常由 catch 尝试释放积分，券释放消息依赖 afterCompletion 收到回滚通知。若用券成功后进程退出，两条清理路径都可能跳过。OrphanPointsReservationJob 对过期预订仅在查单返回 404 时取消，不能据此推断券会恢复。

03 的故障窗口可用单笔订单复现，验证成本低，改造涉及三方补偿。04 同样涉及资金风险，但切换前需回填历史状态并核对两端判重。06 直接同步可能把正常时差当作库存差异，需先厘清多仓分配和盘点口径。

## 03 验证计划

隔离环境用真实 Spring 事务、MySQL 和会员、券服务，固定用户与 requestId，同时使用券和积分。跑正常提交、用券后抛异常、用券成功后提交前强停订单进程三组。重启后按原 orderNo 追踪资产和消息，待预订过期并完成一次清理与投递周期，再以相同请求重试两次。

正常组一单、一次占用、一条建单事件。失败组重试前应无已提交订单或建单事件，积分解冻、券恢复可用。重试后仍只成功一次，迟到补偿不得释放新占用。任一资产悬挂即判失败，再评估预写恢复记录与幂等补偿。
