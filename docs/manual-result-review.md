# 商家手工退款两入口审查（d22728c）

结论：B、C 可在 PaymentServiceImplTest 中实施。两入口已有整单授权，缺口在调用顺序和拒绝后的交互验证。

## 已有证据

- PaymentServiceImpl.java:396–411 中，refundByMerchant 与 manualRefundResultByMerchant 均先调用 requireMerchantOrder，仅在 merchantOwnsEntireOrder(merchantId, orderNo) 返回 200 且数据为 true 时放行。
- PaymentServiceImplTest.java:555–567 仅检查申请遇到 false 时的错误码。MerchantPaymentControllerTest.java:75–85 模拟了支付服务，无法验证服务内部授权。
- PaymentServiceImplTest.java:185–257 已有本地成功、失败及七种回查结果，共九例。它们直接调用 manualRefundResult，已验证结果、查询参数和交互，未经过商家入口，无需重复状态矩阵。

## 建议补测

- 两入口分别覆盖空响应、非 200 带 true、200 空数据、200 带 false。断言 PAYMENT_NOT_FOUND，并验证仅用原商家和订单调用一次归属检查，订单客户端无其他调用，支付及退款 Mapper、Outbox 均无交互。仅验错误码可能漏掉误查支付后同样报错的情况。
- 200 带 true 时用 InOrder 验证申请先授权再按订单查支付，随后向原订单提交命令。指定客户端请求 ID，核对该 ID、去除首尾空格的原因、金额和 afterShipment=false，以及返回的支付信息（PaymentServiceImpl.java:156–184）。
- 查询放行后验证授权先于 Outbox 查询，精确匹配 OutboxQuery("manual-refund", "order-refunded", null, orderNo + ":" + requestId) 和分页 (1, 1)。命中时核对返回三字段且无订单回查（同文件 415–431）。两条成功路径均排除额外交互。

本次为静态审查。D 阶段应分别移除各入口的授权调用，确认对应测试失败后恢复并离线复测全类。
