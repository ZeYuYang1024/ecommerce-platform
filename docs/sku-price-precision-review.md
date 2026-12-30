# 普通收银台 SKU 单价精度审查

基线 b734e86，静态审查结论为方案可行。

- 来源与存储。ProductController.batchQuerySkus 将 sku.getPrice() 直接传入 SkuBatchVO。docs/init.sql 中 sku.price、order_item.price、order_item.total_price 和订单原价、实付均为 DECIMAL(10,2)。正常库值已是整分，校验可防御异常商品响应，无需改表。单价 1.005 × 2 得 2.010，合计整分仍无法精确存储单价。
- 兼容边界。OrderCheckoutImpl.loadSkuSnapshots 在乘数量前逐项检查。建议在负价分支并入 `price.stripTrailingZeros().scale() > 2`，沿用 ORDER_ITEM_UNAVAILABLE，仅判定、不舍入或改写。空价仍报 ORDER_ITEMS_EMPTY。已命中幂等返回的历史订单不重验，仅覆盖经过该方法的普通新单，不涉及秒杀或历史数据修复。
- 测试缺口。OrderCheckoutBehaviorTest 已验证可信快照，但 0.001 和 1.005 仅用于券折扣。应模拟上架 SKU 的 0.001 × 1、1.005 × 2，带券及积分请求，断言错误码且未验券、调用积分服务、插入订单或明细、写入 outbox。另以 1.2300 和零价无券无积分下单，核对明细单价、小计及订单金额。
