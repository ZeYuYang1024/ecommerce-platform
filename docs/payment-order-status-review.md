# 08 支付侧订单状态写入口审查

基线 `852bb7f`，计划 A。仓内证据支持删除支付模块的 `OrderClient.updateStatus`、匿名降级实现、专用 `dto/request/StatusRequest.java` 及失效导入（含 `PutMapping`）。无需数据迁移。保留 `RequestBody`、其余七个方法及降级实现。

## 写入路径

- 支付成功时，`PaymentController.java:23` 调用 `PaymentServiceImpl.pay:83–137`，按订单号和用户读取订单，写支付记录并向 outbox 加入 `OrderPaidMessage`。由 `RocketMQOutboxTransport.java:32` 发送，订单端 `OrderPaidConsumer.java:13–22` 订阅 `order-paid`，交给 `OrderPaymentEvents.onPaymentStatus:23`。对已支付消息，`OrderLifecycleImpl.confirmPayment:121–141` 锁单复核，仅允许未超时的待支付订单转已支付。已取消或超时收款走补偿分支。此链路不依赖管理员 PUT。
- 支付 Feign 声明（`OrderClient.java:22–23`）指向 `PUT /api/v1/admin/orders/{id}/status`。订单端 `AdminOrderController.java:94–106` 使用独立的 `UpdateOrderStatusRequest`，解析租户后调用 `OrderLifecycleImpl.updateFromAdmin:84`。保留该路由、服务端 DTO 和行为契约（`AdminOrderControllerValidationTest`、`OrderHttpBehaviorMySqlTest:192`）。移除客户端方法仅减少支付代码误用机会，不改变服务端访问控制。

## 七个保留方法的调用依据

| 支付模块调用位置（Java 行号） | 方法 |
| --- | --- |
| PaymentServiceImpl 91、180、408、419 | `getOrderByOrderNo`、`requestManualRefund`、`merchantOwnsEntireOrder`、`manualRefundState` |
| ReconciliationServiceImpl 67、97 | `getOrdersForRecon`、`getOrdersByNumberForRecon` |
| PaymentServiceImpl 499、ReconciliationServiceImpl 302、SettlementServiceImpl 223 | `listOrderNosByMerchant` |

人工退款仍需 POST，按单号对账的 POST 仍需请求体，时间段对账仍使用管理员 GET。订单模块跨模块测试中，`OrderDependencyRulesTest:99,117,150` 引用客户端类型，`OrderSagaFlowContractTest:96–104` 模拟订单读取，均不依赖待删方法。

## 仓根复核

```sh
git grep -nE '\bStatusRequest\b|payment\.client\.OrderClient|admin/orders/.*status' 852bb7f --
git grep -nE '\bupdateStatus\b|orderClient\.|get(Declared)?Method\(|Class.forName|ReflectionUtils' 852bb7f -- ecommerce-payment
git grep -nE "['\"]updateStatus['\"]|OrderClient(#|::)updateStatus|orderClient[.:]+updateStatus" 852bb7f --
git grep -nE 'OrderClient|\bupdateStatus\b|\bStatusRequest\b' 852bb7f -- '*.xml' '*.yml' '*.yaml' '*.properties' '*.json' '*.sh'
```

精确类型名仅见 DTO 自身、客户端和降级工厂。支付模块方法名仅见接口声明和 `OrderClientFallback.java:20`。后两条无匹配（退出码 1）。静态检索无法排除运行时拼接、仓外配置或已编译的外部调用方。未访问生产，删除后的编译、字节码检查与回归由计划 C 验证。
