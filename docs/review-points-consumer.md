# 评价积分消费契约审查

基线 `a2a4789e`。现有测试未直接调用会员端评价监听器，无法发现基础分改错或误用订单 ID 判重。

## 消息与积分

- 商品端 `ReviewController.java:57–86` 在创建事务中以评价 ID 为聚合 ID，将 `ReviewCreatedMessage(reviewId, userId, orderId, hasImages)` 写入 Outbox。图片字符串为 null、空白或去除首尾空白后等于 `[]` 时标记为 false。
- `ProductOutboxPublisher.java:41–75` 将 `review-created` 的 JSON 还原为该 DTO，按原主题同步发送，仅以 `SEND_OK` 确认成功。
- 会员端 `ReviewCreatedConsumer.java:17–43` 监听同一主题，组为 `${spring.application.name}-review-created`。仅 true 给 10 基础分，false 和 null 均给 5。每次消费调用一次 `earn(userId, 基础分, "REVIEW", reviewId.toString(), "REVIEW:" + reviewId + ":EARN", "商品评价获得积分")`，不使用 orderId。服务异常直接向外传播。
- `PointsServiceImpl.java:44–73` 将六参数调用转给八参数实现，按 bizKey 查询已有流水，命中即返回。实际积分为基础分乘等级倍率后向下取整。

## 覆盖缺口与建议

`ReviewControllerTest.java:54–66` 校验带图入队，`MessageJsonContractTest.java:43–44` 校验四个 JSON 字段。`PointsServiceImplTest.java:115–136` 的 earn 用例使用签到来源，重复键用例针对 spend。以上均未验证监听器的参数映射。

建议使用真实监听器和模拟的 PointsService，核对注解中的主题与组。选取互不相同的三个 ID，分别对 true、false、null 精确断言一次六参数调用。重放同一评价时两次调用应传相同键，固定用户和订单仅换评价 ID 时键应变化。让服务抛出异常并断言原异常实例传出。该测试只验证消费端传参和异常传播，不证明真实去重、等级结算或 MQ 重试。
