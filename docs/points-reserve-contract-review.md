# 积分预占请求独立审查（A0）

基线 `457e216`。两端声明一致，建议按购物车模式补双端请求契约测试，仅涉及测试和文档。

## 路径与缺口

`OrderCheckoutImpl.reservePointsIfNeeded` 将 `MemberPointsReserveRequest` 交给 `MemberClient.reservePoints`，经 `POST /api/v1/internal/member/points/reservations` 由 `MemberInternalController.reserve` 绑定为 `PointsReserveRequest`。

`OrderCheckoutTransactionTest` 已核对模拟客户端的全部五个 Java 参数，未验证编码结果。会员端 `shouldReservePoints` 手写数字用户 ID，以 `any()` 返回固定响应，字段漏绑仍可能通过。实际服务按幂等键查预占记录，注入 `CheckoutDriver` 时还校验场景和键与订单号的关系。

## 建议与边界

- 会员测试资源维护唯一 v1 JSON，订单测试直接读取。按公共 `JacksonConfig`，`userId` 用超出 int 的十进制字符串，`points` 用正整数，`orderNo`、`sceneType`、`idempotencyKey` 分别用字符串 `ORD-81`、`ORDER_DEDUCTION`、`reserve:ORD-81`。
- 订单独立构造 DTO，用真实 Feign 接口、SpringMvcContract 和平台 Jackson 在本地截获请求，核对方法、路径及完整 JSON 树。会员 MockMvc 提交样本原文，保留响应断言，核对服务调用一次及五项独立预期值。两端分别变异关键字段，确认失败后还原复测。
- 独立 MockMvc 未注入驱动时只覆盖直调服务分支。上述测试不验证部署编码器、鉴权、代际请求头或账本效果。本次仅静态审查，未执行变异或访问生产。
