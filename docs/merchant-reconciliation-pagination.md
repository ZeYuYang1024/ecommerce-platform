# 商家对账可见范围分页审查

**结论**　对照 `origin/master`（`a1ca249c`）静态核实，合法正整数页码可导致重复返回首页。建议只修正服务层切片算术。归属过滤先于切片，该反例未显示跨商家泄露。

## 反例与设计

`MerchantReconciliationController.java:22–25` 用 `int` 接收并透传分页参数。`ReconciliationServiceImpl.java:227–245` 按创建时间倒序读取批次，按商家订单号筛选明细并排除无匹配批次。假设剩余 A、B、C，传入 `page=2147483647, size=2`，正确偏移为 4294967292。`int` 乘积回绕为 -4，`Math.max` 将其置零，实际返回 A、B。应返回空记录，保留 `total=3, current=2147483647, size=2`。

保留过滤顺序，以 `long offset = Math.max(((long) page - 1) * size, 0L)` 计算起点。若 `offset >= total`，直接返回保留元数据的空页。否则用 `Math.min(offset + size, (long) total)` 计算排他终点，仅在调用 `subList` 时转为 `int`。两个正整数参数的最大终点为 `Integer.MAX_VALUE²`，在 `long` 范围内。

## 覆盖与风险

- `MerchantReconciliationControllerTest` 模拟服务，覆盖参数透传、非数字及超出 int 范围的输入。`ReconciliationServiceImplTest:219–255` 覆盖订单范围获取失败的空页和可见首页，未覆盖有可见数据的极大页码。
- 建议直接调用真实服务验证上述反例及全部分页字段。另按倒序提供 A、仅其他商家可见的 X、B、C，断言第二页每页两条时仅返回 C，且总数为 3。若先按原始批次分页，会错误返回 B、C。
- 不改变接口、非正参数处理或查询。全量读取和逐批查询明细的成本仍在，创建时间相同的批次也缺少稳定的次排序。回退仅需撤销本次切片改动及配套测试，无数据迁移。
