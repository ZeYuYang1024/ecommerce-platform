# 平台支付列表响应独立审查

**结论**　静态核对基线 `4508ca7d`，建议按设计扩展 `AdminPaymentListHttpTest`。本次未运行服务、测试或变异验证。

## 现有覆盖

`GET /api/v1/admin/payment` 已通过真实控制器和服务、模拟 Mapper 检查查询构造。保留缺省无条件（1/10）、状态 0（2/7）、状态 1（3/11）、参数绑定、`created_at DESC, id DESC`、分页入参与响应、总数 42 和仅调用一次 `selectPage` 的断言。记录仅校验 paymentNo、status，后者还取自夹具。即使 `PaymentServiceImpl.toPage → toVO` 错映金额、用户或时间，现有断言也能通过。`PaymentServiceImplTest` 的按订单查询已检查状态文案，但未验证列表 JSON。

## 响应与状态边界

- standalone MVC 应显式装入公共 `JacksonConfig.jsonMapper()` 构建的转换器。该配置将 Long 和 long 写为字符串，故 current、size、total 及 id、userId 均须核对文本类型和值。两个 ID 取不同且大于 9007199254740991 的值。
- paymentNo、orderNo、payMethod 分别用独立常量校验。amount 应为 JSON 数字，从原始响应按 BigDecimal 读取，与独立十进制期望精确比较，避免经过 double。
- createdAt 与非空 paidAt 取不同时间，默认格式为 `yyyy-MM-dd HH:mm:ss`。待支付夹具令 paidAt 为空，公共配置和 PaymentVO 均未排除空值，应检查键存在且为 JSON null。toVO 直传时间，不能由状态推断其他记录的支付时间。
- status 为整数，statusText 逐项核对 0 待支付、1 已支付、2 退款中、3 已退款、4 已关闭。缺省筛选表示不加条件，与记录状态为 null 不同。null 和未知码映射为“未知”，已有服务测试覆盖。本轮仅验证读取结果，不涉及状态迁移。
