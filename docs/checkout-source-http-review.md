# 退款来源 HTTP 边界独立审查

基线 `e1d59708`。静态审查通过，计划 B、C 可按现有接口实施，无需修改业务代码。计划 D 的离线执行、变异检出及还原复测仍待验证。

## 现状与缺口

- 支付侧 `RefundLedger.verify` 开启时通过 `CheckoutSourceClient.source` 取来源，检查响应码、订单号、可选买家和来源状态。V2 要求 COMMIT，其他来源按 CREATED 判断。买家 ID 精度直接影响校验。版本和券 ID 属于响应完整性检查。
- 订单侧 `CheckoutApi.java` 的 `CheckoutInternal.source` 先校验请求头，再异步查询并由 `LegacyScope.source` 映射首行。`OrderCheckoutBehaviorTest` 已覆盖行映射，`CheckoutV2MySqlTest` 已覆盖无令牌异步 403，仍缺独立的成功响应、拒绝时无查询及空行 HTTP 回归。
- `CheckoutSourceConsumerTest` 已用 SpringMvcContract、SpringDecoder 和内存 Client 检查 GET 路径、无查询串和请求体、单个令牌、V2 与 LEGACY 小数字解码及空体 403/404 异常状态。保留这些用例，另加字符串大整数样本。

## 验收要点

1. 在订单 checkout 包独立构建 MockMvc，显式挂载使用公共 JacksonConfig 的 JSON 转换器。请求 `GET /internal/checkout/v2/sources/C1001`，所有分支均检查异步启动后再 asyncDispatch，包括已完成的拒绝 Future。
2. 用唯一的 `checkout.v2.tokens.payment-order-source` 凭据发送单个 `X-Checkout-Token`。验证一次 `queryForList(RoutedCheckout.READ + " where r.order_no=?", "C1001")`。模拟行的 user_id、version、user_coupon_id 使用 Long，points 使用 Integer，保留两种不同的资产哈希。
3. 严格比较完整 JSON 树，固定 code 为数字 200、message 为 success，data 沿用 C1001、V2、ACCEPTED、generation 显式 null、intent-1、COMMIT、双哈希和数字 points 300。公共 JacksonConfig 将 long 与 Long 都写成字符串。userId、decisionVersion、userCouponId 依次应为 `"9007199254740993"`、`"9007199254740995"`、`"9007199254740997"`。支付侧独立写入相同 JSON，比较完整 Source 与精确 long 字面量，避免浮点转换或同一映射器自生成期望值掩盖偏差。
4. 缺失、其他用途（如 member-order-outcome）、两个相同合法头值均应返回空体 403，验证 reads 零交互。令牌使用互异的 32–256 位可见 ASCII 字符串，排除逗号。member 和 coupon 的 source 凭据也获准访问，不能当作错误用途。合法查询返回空列表时验证相同绑定及空体 404。

## 隔离与风险

MockEnvironment 仅提供虚构 JDBC 三项配置和测试凭据。构造器创建延迟连接池，须在发请求前确认私有 final 字段 reads 已替换为模拟 JdbcTemplate，替换失败直接终止。异步完成后即使断言失败也调用 close() 释放线程池和连接池，支付侧沿用上下文清理。全程无需数据库、网络服务或生产配置。

两端独立样本可能漂移，评审时逐字段对照。独立测试无法验证真实 SQL 列别名、驱动返回类型、条件装配或服务间部署。建议分别变异重复头校验、查询绑定和大整数值以确认检出，恢复后复测。回退仅撤销新增测试与文档。
