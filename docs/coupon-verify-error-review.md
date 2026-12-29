# 普通下单验券异常响应独立复核

**结论：通过设计 A，建议按计划 B 局部修复。** 基线 `c3c3112` 与工作树起点 `222285d` 内容一致。静态核查确认，普通下单已拒绝异常券数据，但响应体可能仍显示业务码 200 和消息 `success`。仅在验券拒绝分支把非空且业务码为 200 的响应按 null 传入异常工厂。保留拒绝条件、共享工厂和全局处理器，HTTP 状态策略不变。

## 调用链证据

- 订单模块 `OrderCheckoutImpl.java:114–141,169,196,221` 中，幂等命中可提前返回。新单按服务端 SKU 金额汇总后验券，随后才计算积分、写订单和明细、用券。验券拒绝时尚未执行这些写入，无需补偿。
- `verifyCoupon:245–262` 对无券请求返回零。带券时，空响应、非 200、空 data、valid 为 false 或缺 discount 均进入同一异常分支。折扣越界另行抛枚举异常。
- `remoteBusinessException:566–585` 从非空响应直接取码，消息仅在响应或消息为 null 时回退。公共模块 `Result.ok` 设置 200 和 `success`，`GlobalExceptionHandler.handleBusinessException:21–25` 调用 `Result.fail(e.getErrorCode())` 原样复制码和消息。因此仅检查抛异常会漏掉错误响应。

## 应保持的响应契约

| 验券结果 | 预期业务码及消息或行为 |
| --- | --- |
| 200 且 data 为空、valid=false 或 discount 缺失 | 统一返回 40010007 和 `coupon verification failed`，丢弃上游成功码及消息 |
| 整个响应为 null | 保持 40010007 和 `coupon verification failed` |
| 非 200 | 保留远端码和非 null 消息（含空串），消息为 null 时使用 `coupon verification failed` |
| 有效券折扣小于零或大于原总额 | 保留 `OrderErrorCode.java:12` 的 ORDER_FORBIDDEN，40010007 和“无权操作该订单” |
| 有效券折扣在零至原总额之间，含端点 | 正常扣减并继续下单 |

直接抛 ORDER_FORBIDDEN 会改变兜底消息。修改共享工厂还会影响用券等调用点（同类第 225、421、514 行）。本轮不扩展到其他调用点、秒杀或 Checkout V2。

## 测试证据与缺口

`OrderCheckoutBehaviorTest:218–251` 已验证原额 50 时折扣 -0.01、50.01 在写入前失败，0、50 正常用券。`OrderCheckoutTransactionTest:455–460` 检查用券失败消息，`OrderBaselineMySqlTest:207–214` 检查回滚及释放记录。上述用例均未验证异常验券数据经过全局处理器后的码和消息。

建议以新请求调用真实 place，将捕获的 BusinessException 交给真实处理器，逐项断言表中失败响应的码及消息。三种异常 200 分别构造，valid=false 时提供合法折扣，缺折扣时设 valid=true。非 200 使用区别于 40010007 的码。失败均验证订单和明细未插入、未用券、未预占积分、未发出订单事件。正常折扣核对应付额及用券次数。

本次仅复核本地源码与测试文本，未运行测试或访问生产。旧版失败与修复后通过的运行证据由计划 C 补充。

## 08 验券失败响应复核（655a55f）

建议采纳双端共享样本方案。异常 200 兜底已在审查基线 `655a55f` 生效。本轮检查远端非 200 业务码能否保留。

店铺券通过可用性检查后，若订单小计表缺少模板所属店铺，`CouponServiceImpl.verify` 抛出 `COUPON_MERCHANT_NOT_IN_ORDER`。小计为负或超过订单总额也触发同一码。真实异常经 `GlobalExceptionHandler` 返回 HTTP 200，响应体为 `{"code":70010011,"message":"订单没有该店铺的商品"}`。由于 `Result` 使用 `NON_NULL`，响应体省略 `data` 字段。`OrderCheckoutImpl.verifyCoupon` 将该响应交给 `remoteBusinessException`，保留远端码和消息。

`CouponServiceImplTest` 已检查异常枚举，`CouponVerifyProviderTest` 和 `CouponVerifyConsumerTest` 仅覆盖请求与成功响应。建议在券端保存唯一静态 v1 失败样本，双端沿用平台 Jackson。

- 券端用合法请求调用 `POST /api/v1/internal/coupons/verify`，仅让验券服务桩抛上述业务异常。MockMvc 接入真实 `InternalCouponController` 和全局处理器，断言 HTTP 200 并逐字段比对样本，确认响应体省略 `data` 字段，订单端解码后 `data` 为 `null`。
- 订单端让内存 Feign 返回 HTTP 200 和同一文件的原始字节，调用 `CouponClient.verify`，独立断言上述业务码、中文消息和空数据。该测试只验证传输与解码，不覆盖下单流程。

本轮不验证真实网络通信。
