# 后台支付列表回归独立审查

**结论：放行 A、B。** 本次仅静态核查，双基线运行与变异验证留给 C。

**A · 覆盖缺口**　7fec00df 与 2bbc1f48 的支付模块测试均未找到对 `listAll` 或 `GET /api/v1/admin/payment` 的直接覆盖。新版的商家列表走 `listByMerchant`，与后台列表分别构造查询。Outbox 和结算测试也无法发现后台漏筛或分页错位。建议只补后台链路，避免重复商家归属用例。

**B · 可行性**　两版 `PaymentServiceImpl.listAll` 均在状态非空时加等值条件，按 `created_at DESC` 排序，再转换传给 `selectPage` 的原分页对象。可用 standalone MockMvc 串联真实控制器和服务，初始化 Payment 表元数据，让模拟 Mapper 在传入的 Page 上回填总数和代表记录，无需数据库。

建议覆盖缺省无条件（1/10）、状态 0（2/7）和状态 1（3/11）。先渲染 wrapper SQL，再按状态占位符核对绑定值，避免写死生成的参数名。逐例断言排序、Mapper 入参和响应中的页码、页大小、总数及记录标识。
