# 普通下单验券成功响应的 JSON 类型审查

基线 `e0adaa0`。POST `/api/v1/internal/coupons/verify` 的双端签名均返回 `Result<CouponVerifyVO>`。唯一成功样本为 `ecommerce-coupon/src/test/resources/contracts/coupon-verify-success-v1.json`。

当前文档提交以 `457e216` 为基线，复现测试使用远端提交 `e0adaa0` 的归档副本。
## 决策路径和测试边界

- `InternalCouponController.verify` 将服务结果包装为 `Result.ok`。`CouponVerifyProviderTest.returnsSuccessfulVerificationWithStringTemplateId` 模拟服务返回 BigDecimal 12.34，经 MockMvc 和公共 JacksonConfig 序列化后，用启用 USE_BIG_DECIMAL_FOR_FLOATS 的 reader 比较响应与样本整树，能区分数字和字符串。JacksonConfig 第 44–45 行将 Long 和 long 序列化为字符串。
- `CouponVerifyConsumerTest.decodesSuccessfulVerificationUsingClientReturnType` 反射读取 `CouponClient.verify` 泛型返回类型，直接将样本绑定为 Java 对象，再检查业务码、消息、VO 类型和四个字段。Jackson 可把数字文本转成 BigDecimal，绑定后比较金额无法识别原始节点类型。另一个请求测试的 Feign 解码器直接返回 `Result.ok()`，不读取成功响应。
- `OrderCheckoutImpl.java:240–262` 无券时返回零。有券时，响应为空、code 非 200、data 为空、valid 为假或 discount 为空均拒单，金额还须在零至原价之间。第 138–141 行从原价减去折扣，再算积分抵扣。券名和模板 ID 未参与这段计算。

建议保留提供端整树比较与消费端全部泛型解码、值断言。消费端绑定前检查同一份字节中的 code 为整数、data.valid 为布尔、data.discount 为数字、data.templateId 为字符串（样本值 9007199254740997 超出 JavaScript 安全整数范围）。仅约束测试样本，不改变运行时解码策略。

## 离线复现

在仓库根执行，使用归档副本隔离构建产物和样本修改。

```bash
work=$(mktemp -d)
git archive e0adaa0 | tar -x -C "$work"
cd "$work" || exit 1
f=ecommerce-coupon/src/test/resources/contracts/coupon-verify-success-v1.json
cp "$f" original
run_tests() {
  mvn -o -pl ecommerce-coupon,ecommerce-order -am -fae -Dtest=CouponVerifyProviderTest,CouponVerifyConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
}
sha256sum "$f"
run_tests
sed -i 's/"discount": 12.34/"discount": "12.34"/' "$f"
sha256sum "$f"
run_tests || echo "变异轮退出码 $?"
cp original "$f"
cmp original "$f" && sha256sum "$f" && run_tests
```

| 轮次 | Maven 退出码 | 消费端 | 提供端 |
| --- | --- | --- | --- |
| 原样 | 0 | 2/2 通过 | 2/2 通过 |
| 仅给 discount 加引号 | 1 | 2/2 通过，漏检 | 1/2 通过，成功方法第 74 行整树断言失败 |
| 恢复原文 | 0 | 2/2 通过 | 2/2 通过 |

原样与恢复后 SHA-256 均为 `d9d7677dae3ade24d5acedc11188b1e2015e0be284b462159107668276888edc`，变异时为 `93545cd76b51090f658bae0779d6bef1ad40c5a9b9bb2e8d8c4efde5dd092f7a`。恢复副本、备份及工作树样本经 cmp 逐字节一致。本轮只验证旧测试对折扣类型变化的反应，未对其他字段做变异，也未发起真实服务调用。
