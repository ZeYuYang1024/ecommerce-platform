# 券释放监听回归审查

**结论：方案可行。** 对比 `7fec00df` 与 `952e5805`，`ecommerce-coupon/src/main`、公共消息和订单侧券释放发布服务均无差异。两个版本的监听器已经按守卫可用性互斥分流，且没有捕获下游异常。建议用单元测试固定现有行为，无需修改生产代码或依赖。

## 链路与风险

- 订单侧 `CouponReleaseOutboxService.enqueue` 使用 `CouponReleaseMessage.TOPIC` 和真实 DTO，构造顺序为 `Long userCouponId, String orderNo`。券侧 `CouponReleaseListener.onMessage` 每次调用 `ObjectProvider<LegacyCoupons>.getIfAvailable()`。发布与订阅共用常量，若只对比常量与注解，两者同步改名时仍会通过。
- `checkout.v2.enabled=true` 时注册的 `LegacyCoupons` 提供 `enqueue(String no, long id)`，校验参数后写入 `checkout_coupon_inbox`。定时任务 `retry()` 随后调用 `release(no,id,null)`，按来源和订单事实处理，无代次的 V2 请求直接返回。监听成功仅代表入箱调用成功。误走直连会跳过入箱和后续核验，且 `CouponServiceImpl.release` 自身还会用 `requireUnguarded(true)` 检查配置和数据库门控，可能拒绝调用，不能据此断言必然误释放。
- 仅当提供者返回空时才直连 `CouponService.release(Long userCouponId, String orderNo)`。入箱失败时回退直连会改变处理路径。任一分支吞异常都会让消费框架看见正常返回，丢失失败信号。入箱后定时任务自行处理异常属于另一阶段。
- 两版的 `MessageJsonContractTest`、`OrderOutboxPublisherTest` 分别覆盖消息 JSON 和发布结果，券模块还有控制器及数据库测试。两版测试源码均未发现直接引用 `CouponReleaseListener` 的用例，无法据此锁定监听注解、分流和异常身份。

## 建议验收

券模块已有 `spring-boot-starter-test`。用 JUnit 和 Mockito 直接构造监听器，模拟服务、提供者和守卫。每例使用真实 `new CouponReleaseMessage(731L, "ORD-42")`，明确设置提供者返回值。

| 场景 | 必须观察到的结果 |
| --- | --- |
| 订阅契约 | 反射读取类上的 `RocketMQMessageListener`，断言注解存在，topic 为 `coupon-release`，consumerGroup 为原始占位符 `${spring.application.name}-release`。另断言 DTO 的 TOPIC 等于同一字面量 |
| 守卫存在 | 仅 `legacy.enqueue("ORD-42", 731L)` 一次 |
| 守卫缺失 | 仅 `couponService.release(731L, "ORD-42")` 一次 |
| 入箱抛错 | 原异常传出，入箱一次，无直连 |
| 直连抛错 | 原异常传出，直连一次，无守卫调用 |

两个失败用例分别用 `doThrow` 注入异常实例，以 `assertThrows` 捕获并用 `assertSame` 校验身份。四个分流用例均精确验证参数及次数，用 `verifyNoInteractions` 检查未选下游，用 `verifyNoMoreInteractions` 排除已选下游的额外调用。守卫参数会拆箱，使用有效非空 ID，避免在进入模拟方法前失败。

后续离线运行完整 `CouponReleaseListenerTest`，检查实际执行数和零跳过。分别临时让有守卫时走直连、让下游异常被吞，确认对应断言失败且失败原因与改动一致。每轮恢复源码后重跑，最终全绿并核对差异仅含新增测试和本文。回退可删除这两个新增文件。

本次 A 项仅做静态审查。上述验收限定在单次回调内，不启动 Spring、数据库或真实 MQ，不验证占位符解析、实际重投、跨消息幂等、入箱持久化或最终券状态，也不新增非法消息处理约定。
