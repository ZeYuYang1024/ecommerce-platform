# 支付成功事件回放审查（A）

**结论：建议补测。** 本地 7fec00df 与本地跟踪的 origin/master（5862ee97）的 PaymentOutboxPublisher、OrderPaidMessage 均无差异。PaymentServiceImpl 其他逻辑有差异，两端 savePayment 的成功事件入队参数一致。

两端 PaymentOutboxPublisherTest 的成功用例都模拟了 readValue，无法发现时间解析失败或标识丢失。origin/master 多出的 PaymentRefundOutboxContractTest（c7497d06）和 RefundResultPublisherTest 仅测退款。订单侧转换测试未经过支付发布器，未发现重复覆盖。

## 独立输入样例

PaymentServiceImpl.savePayment 按订单号向 order-paid 入队，交易号来自 SnowflakeUtils.nextIdStr()。完整样例保留字符串类型、非零秒和显式 null。

```json
{"orderNo":"ORD-1","status":1,"paidAt":"2026-05-28 10:03:17","transactionId":"1987654321098765432","idempotencyKey":"payment-paid:ORD-1","errorMessage":null}
```

```json
{"orderNo":"ORD-1","status":1,"paidAt":"2026-05-28 10:03:17"}
```

76fb90a3 的父版本可证旧 DTO 只有上述三字段，当时 paidAt 未标注格式。三字段样例采用当前 @JsonFormat 的 yyyy-MM-dd HH:mm:ss，仅验证缺字段兼容假设，不能据此认定历史存量时间格式。当前 DTO 有无参构造，三个新增字段默认均为 null。

建议用真实 Jackson 3 经 publishPendingMessages 回放两例，逐字段核对发送对象。发布器对非退款主题默认按支付消息解码，需独立核对仅向 order-paid 发送一次，SEND_OK 后仅用原租约 markSent 一次且无 markFailed。本次仅静态审查。
