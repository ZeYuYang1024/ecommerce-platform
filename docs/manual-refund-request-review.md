# 08 手工退款请求契约审查（A）

**可行。** 支付 OrderClient.requestManualRefund 与订单 AfterSaleController.manualRefund 的路由一致，均为 `POST /api/v1/internal/orders/{orderNo}/manual-refunds`。订单号走路径，正文绑定共享的 ManualRefundCommand。控制器将两者交给 manual.requestManualRefund，正常返回 Result.ok()。可仅增加测试和样本。

## 已有覆盖与缺口

- PaymentServiceImplTest 校验了发货前部分退款的 Java 命令，未验证 Feign 映射或序列化字段名。
- OrderHttpBehaviorMySqlTest 和 OrderBaselineMySqlTest 已用手写 JSON 覆盖发货前请求和拒绝。OrderAfterSalesTransactionTest 直接构造命令覆盖发货后分支。两端仍缺少共用的版本化请求样本。
- 共享 DTO 同步改名时，同版本测试可能仍通过。混合版本若忽略未知字段，缺失的 afterShipment 可能默认为 false，改变订单状态校验分支。amount 缺失若绑定为 null，AfterSaleService 会按全部剩余可退金额处理。requestId 还参与退款历史去重。

## 建议验收

订单测试资源维护唯一 v1 JSON，两端读取同一文件。用 PaymentServiceImpl.refund 覆盖 false 和显式 null，用 refundAfterShipment 覆盖 true 和非整数部分金额（如 12.34）。分别传固定 clientRequestId 和带首尾空格的原因，断言 requestId 原值和 trim 后的 reason。省略客户端请求号会生成随机 UUID。

支付端模拟依赖，捕获真实入口发给 OrderClient 的订单号和命令，核对 Feign 方法、路径变量及请求体注解，按现有 Jackson 配置比较完整 JSON 树。订单端用 MockMvc 将原始样本提交给真实控制器，核对 HTTP 200、业务码 200 及一次业务调用的订单号和四个字段。两端预期独立于样本，显式检查 null 键存在和布尔值类型。

仅改 true 样本的 afterShipment 键名时，两端都应失败。此检查能发现字段漂移，无法证明真实网络传输、混合版本部署或退款到账成功。
