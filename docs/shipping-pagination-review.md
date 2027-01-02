# 发货单分页静态审查

**结论：计划 B 通过，当前实现（49c19779）未通过稳定分页要求。**

`ShippingServiceImpl.listShipping`（240 行起）仅按 `created_at DESC` 分页。初始化脚本 `2026-06-20-logistics-init.sql` 中该列为秒级 DATETIME，同秒记录跨页时顺序不确定，可能重复或遗漏。表 `shipping_order` 的 `id` 是 BIGINT 主键，实体 `ShippingOrder` 从 `BaseEntity` 继承标有 `@TableId` 的 Long 型 id。追加次排序后，`ORDER BY created_at DESC, id DESC` 可为静态结果集确定唯一顺序。并发增删仍可能导致页偏移。

## 调用边界

`AdminLogisticsController` 的 `GET /api/v1/admin/logistics/shipping` 通过 `resolveScopedMerchantId` 确定商家范围。仅调整 `selectPage` 的排序，保留页码和页大小（默认 1 和 20）、非空订单号及非 null 状态和商家 ID 的等值过滤。保持非空页的明细、物流商批量查询及 VO 转换不变，无需改动写入流程。

## 测试缺口

控制器测试验证参数转发。服务测试 `ListShippingTests` 用 `any` 匹配分页对象和查询条件，返回预设页，无法发现排序或过滤丢失。建议捕获实际传给 `selectPage` 的 Page 和 LambdaQueryWrapper，覆盖全过滤与无过滤，核对过滤列及绑定值、精确排序和非默认分页参数。离线确认排序断言在原实现失败、修复后通过。
