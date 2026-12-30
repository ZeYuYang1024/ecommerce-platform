# 请求参数类型错误审查（b209c46f）

本次审查对象为远端 `origin/master` 的提交 `b209c46f`，上游变更由主流程另行同步。
方案可行，但只改退款测试会留下跨模块冲突。注册 common `GlobalExceptionHandler` 的 MVC 接口均受影响，包括请求头、查询参数和路径变量的类型转换失败。

`MethodArgumentTypeMismatchException` 继承 `TypeMismatchException`，当前落入普通异常的 500 分支。建议仅为该子类增加专用处理，HTTP 和 `Result.code` 均为 400，消息固定且不拼接原值或异常文本。保留缺头等 `ErrorResponse` 状态、校验、非法参数、坏 JSON 和内部异常的现有行为。

## 需同步更新的 500 断言

以下位置同时断言 HTTP 和业务码，建议改为 400，保留原有副作用检查并更新含旧语义的测试名。

| 模块 | 基线测试位置 | 输入 |
| --- | --- | --- |
| payment | AdminSettlementControllerTest:112 | 非数字分页 |
| payment | MerchantSettlementControllerTest:110 | 商户头或分页 |
| payment | MerchantReconciliationControllerTest:150 | 非数字商户头 |
| payment | PaymentIdentityHttpTest:131 | 支付和查询共用的非数字用户头 |
| order | OrderHttpBehaviorMySqlTest:276、281、296 | 平台订单 page、售后 status、发件箱汇总 status |

`MerchantPaymentControllerTest:158` 的退款 POST 和结果 GET 目前接受 400–599，应严格检查双 400 和固定消息，保留异常类型、头名、Long 目标类型和服务零交互检查。MerchantPaymentListHttpTest 与 MerchantRefundResultHttpTest 的宽松断言兼容。CheckoutRefundControllerTest 的账本异常和订单基线第 253 行的读库故障仍应返回 500。

## 依赖与验证

本地 Spring Web 7.1.0 已包含该类，无需新增依赖。gateway 排除了 starter-web，处理方法签名应避免 Servlet 或 MVC 专属类型。建议离线运行 common 新增的类型错误、普通异常和 ErrorResponse 回归，覆盖上述 payment 测试，并运行 gateway 的 GlobalExceptionHandlerWebFluxCompatibilityTest 检查方法加载。本次仅静态审查，订单 MySQL 用例未运行。
