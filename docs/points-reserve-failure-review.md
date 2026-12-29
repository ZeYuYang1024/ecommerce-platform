# 积分预占失败响应审查

建议采纳。基于 `664d83c` 静态核查，`MemberInternalController.reserve` 直接调用预占服务，或经 `CheckoutDriver.reserve` 和 `MemberLedger.legacy` 校验后进入同一服务。`PointsReservationServiceImpl.reserve` 在会员档案缺失、可用积分为空或不足时抛出 `BusinessException(MemberErrorCode.POINTS_INSUFFICIENT)`，业务码为 `10020010`。同文案的 `INSUFFICIENT_POINTS`（`10020002`）不适用于此分支。

公共 `GlobalExceptionHandler.handleBusinessException` 返回 `Result.fail(e.getErrorCode())`，默认 HTTP 200，响应体为 `{"code":10020010,"message":"积分不足"}`。`Result` 的 `NON_NULL` 会省略 data，解码后 `getData()` 为 null。

`PointsReserveConsumerTest` 只解码成功响应。`OrderCheckoutPointsReservationTest` 直接模拟已构造的失败 Result，绕过了 Feign 解码。建议保留成功用例，用内存客户端返回上述 HTTP 200 响应，经真实 `MemberClient.reservePoints` 和平台 JsonMapper 按方法泛型解码，断言结果非空、业务码和中文消息完全匹配、data 为空。这样能核对 `OrderCheckoutImpl.remoteBusinessException` 所依赖的字段。空 data 本身无法证明泛型载荷类型，仍需成功用例覆盖。

## 双端离线验证

会员维护唯一失败样本 `ecommerce-member/src/test/resources/contracts/points-reserve-failure-v1.json`。会员端服务桩抛出 `BusinessException(MemberErrorCode.POINTS_INSUFFICIENT)`，MockMvc 经真实控制器和 `GlobalExceptionHandler` 验证 HTTP 200、整数码、中文消息、缺省 data 和完整 JSON。订单端与成功用例共用内存 Feign 配置，经 `MemberClient.reservePoints` 按声明泛型解码，核对非空结果、错误码、消息和 null 数据。保留原请求与成功响应断言。

在仓库根目录使用 JDK 21 和已缓存依赖运行，`-fae` 让两个模块都能报告变异结果。

```bash
verify_points_reserve() {
  mvn -o -fae -pl ecommerce-member,ecommerce-order -am -Dtest=PointsReserveProviderTest,PointsReserveConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
}
verify_points_reserve
(
  sample=ecommerce-member/src/test/resources/contracts/points-reserve-failure-v1.json
  trap 'sed -i s/10020002/10020010/ "$sample"' EXIT
  sed -i s/10020010/10020002/ "$sample"
  verify_points_reserve
)
verify_points_reserve
```

首次和还原后均为两类各 3 项通过，零跳过。中间仅将共享样本改为同文案错误码 10020002，Maven 预期退出 1。订单端解码得到 10020002，与预期 10020010 不符。会员端实际返回 10020010，与变异样本不符。两端各失败 1 项，无错误或跳过。

验证范围限于失败信封的生成和解码。未执行真实积分判断、账本写入、订单业务异常转换或网络调用，未连接生产环境。
