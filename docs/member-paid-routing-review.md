# 会员支付监听路由审查

基线 `7fec00d` 与 [03 联调记录 V08](checkout-03/implementation-final.md) 的旧单支付唤醒设计一致。`MemberLedgerTest` 第 215、250 行直接调用驱动，未经过 `OrderPaidConsumer.onMessage`，无法检出状态过滤提前或接管后漏掉返回。

## 监听入口应保护的行为

- `OrderPaidConsumer.java:30–36` 在检查状态前将订单号和原消息交给可选驱动，包括非 PAID 消息。返回 true 时监听器立即退出，不再自行查单或确认权益。驱动回放内部仍可能查单和确认。
- `CheckoutDriver.java:201–210` 先写入 `checkout_wakeup`，写入失败向外抛出，监听器不降级。回放的运行时异常由驱动记录，仍返回 true。接管不代表权益已入账。false 仅是监听器预留分支，当前驱动无此返回值。
- 无驱动或返回 false 时，忽略非 PAID（含空状态）。PAID 按消息订单号调用 `getOrderForMember`。响应为空、状态码非 200 或数据为空时抛出 `IllegalStateException`，不确认。成功时把返回的订单原对象传给 `confirmPayment` 一次，确认异常向外传播。

回归应直接调用真实监听器，模拟驱动、查单和确认服务。用 PAID 消息断言接管后旧路径零调用，可检出漏掉返回导致的重复确认风险。`MemberOrderPaymentService.java:27` 涉及积分预留确认、积分发放和成长值增加。重复调用是否实际重复入账、数据库持久化、MQ 重投和灰度放量均不在本次静态审查范围内。
