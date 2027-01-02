# 首次对账窗口 GET 消费契约审查

**建议通过设计 B。** 本分支已快进至 `origin/master@a0b9c774`。源码显示两端契约一致，缺口在支付端 Feign 请求生成和响应解码的回归覆盖。

## 两端证据

- 支付端 `ReconciliationServiceImpl.runReconciliation` 调用 `OrderClient.getOrdersForRecon(start.toString(), now.toString())`，检查业务码、非空 data 和逐行订单号。`ReconciliationWindowSourceTest` 模拟了 OrderClient，绕过 HTTP 映射。`BatchReconciliationConsumerTest` 仅覆盖按号补查 POST。
- 订单端 `AdminOrderController.getOrdersForRecon` 用 `LocalDateTime.parse` 解析非空参数，按创建时间查单。`OrderBaselineMySqlTest` 已覆盖双端点闭区间和坏日期（HTTP 200、业务码 400）。两端使用公共 `com.ecommerce.common.dto.ReconOrderVO`，订单模块同名响应类缺少 updatedAt，不能据此裁剪样本。
- `OrderInternalApiImpl.reconRow` 返回字符串 orderNo、取自 totalAmount 的数值 amount、整数 status 和 updatedAt。按公共 `JacksonConfig` 默认格式，响应时间示例为 `2026-03-04 15:06:07`，请求时间则含 `T`。

## 离线验收建议

1. 用真实 OrderClient、SpringMvcContract、SpringDecoder 和平台 Jackson，内存 Client 捕获无正文的 `GET /api/v1/admin/orders/recon`。用两个不同的 LocalDateTime.toString() 值，按键值对解码查询串并保留重复项，仅允许 start、end 各一次且对应正确，不限定顺序。
2. 用独立 JSON 样本返回业务码 200，分别验证单行解码为公共 DTO 且四字段值正确、空数组解码为非 null 空列表。金额按数值比较，不锁定提示文案或额外字段。
3. 交换 Feign 参数名应触发请求断言失败，恢复后复跑窗口、批量和服务回归。该测试直接调用客户端，服务调用点自身传参顺序仍需单独核对。

本次仅静态审查，未运行 Maven 或访问生产。回退本次提交只需删除本文。
