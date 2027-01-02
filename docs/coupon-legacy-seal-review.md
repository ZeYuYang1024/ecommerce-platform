# 旧券封存 HTTP 回归审查（计划 A）

本地 `7fec00df` 与 `origin/master@fb139471` 的券生产代码、`CheckoutV2` 和 `Result` 一致。两端的 `CouponCheckoutMySqlTest:196` 都直接调用 `legacy.seal(c)`。远端另有 `BranchControllerTest`，仅覆盖 prepare、abort、outcome。两端都缺券封存 HTTP 回归，建议保留远端测试并独立补测。

## 路由与样本

启用 `checkout.v2.enabled=true` 时，`BranchController.seal` 映射到 `POST /internal/checkout/v2/legacy/seal`。请求使用 application/json，路径和 JSON 字段应写死，避免随生产常量同步漂移。可沿用 MySQL 测试中的数据，按 `LegacyCoupons.command` 的顺序独立计算 H：

```java
CheckoutV2.hash(List.of("legacy-v1", "A", "701", "g", "COUPON", "901", "901"))
```

`orderNo="A"`、`userId=701`、`generation="g"`、`asset="COUPON"`、`resourceId="901"`、`payloadHash=H`。资源 ID 是字符串，在摘要输入末尾连续出现两次。

## 验收与边界

- standalone MockMvc 使用真实控制器与 CheckoutAuth，隔离三个服务。单个 `X-Checkout-Token` 匹配 `checkout.v2.tokens.order-coupon-seal` 时应返回 HTTP 200，严格核对 code=200、message=success 和 data 全部六字段。验证 LegacyCoupons.seal 仅接收一次完全相等的命令，三个服务均无额外交互。
- 给 quote、prepare、abort、get、outcome、legacy 和 seal 分配互异的 32 位可见 ASCII 令牌（不含逗号）。合法请求体配其他操作令牌、缺头、空白、重复正确值或逗号合并值均应为 403。重复正确值可检出只读首值的回归。
- 正确令牌配非法摘要（如 64 个 g）应为 400。以上拒绝均须验证三个服务零交互。请求体绑定先于方法内鉴权，混用两种错误会掩盖鉴权结果。
- LegacyCommand 只检查摘要是否为 64 位小写十六进制。合法格式的错误内容由 LegacyCoupons.seal 结合来源重算比对，并检查 COUPON 和 FAILED 阶段。模拟服务无法证明这些检查、数据库封存效果或条件装配生效。
