# 订单同步释放券退役审查

**结论（c0f974e）** 可仅删除订单端 `CouponClient.release(CouponUseRequest)` 及其 POST 映射。保留 verify、use 和 use 共用的请求 DTO。若发现仓外二进制调用方，恢复该签名和映射。

## 依据与反例

- 全仓检索 CouponClient、CouponUseRequest、方法调用及引用、release 字符串和 coupons/release 路径。订单生产调用仅见 OrderCheckoutImpl 的 verify/use。测试中的 mock、按类型取 Bean、Feign 构建及 CouponVerifyConsumerTest 对 verify 的反射均未依赖 release。knowledge 同名接口属另一包。静态审查无法排除仓外调用或运行时拼接。
- OrderCheckoutImpl:218–223、277–291 在有券、无 LegacyScope 且事务同步开启时，于 use 前注册回调。仅回滚时经 CouponReleaseOutboxService 新事务写入 CouponReleaseMessage。入队失败只记日志，无同步兜底。OrderLifecycleImpl:225–230 也会为有券订单写释放消息。OrderOutboxPublisher 发布后，CouponReleaseListener 根据灰度走 LegacyCoupons.enqueue 或 CouponService.release。
- 券端 InternalCouponController:38–42 仍提供同步入口，灰度分支调用带 generation 的 LegacyCoupons.release。不能据此删除服务端接口或改动灰度。LegacyCheckoutGapMySqlTest 还记录了释放早于延迟用券、迟到释放误清同键重试绑定的时序风险，本次删方法不解决这些问题。

## 建议离线回归（不接数据库）

1. clean 编译后用 javap -v 核对订单接口仅有 verify/use，原 POST 路径保留，release 方法和路径均消失。运行 CouponVerifyConsumerTest、CouponUseConsumerTest 校验请求契约。
2. 运行 OrderCheckoutBehaviorTest 的 shouldApplyAndConsumeCouponAtCheckout 和 shouldReleaseCouponWhenCheckoutTransactionRollsBackAfterCouponUse，核对折扣、用券和回滚入队。
3. 建议补 mock 用例，让 use 抛错后模拟回滚，断言原券 ID 和同一订单号仅入队一次。分别模拟提交、无券和 LegacyScope 生效，断言该回调不入队。
