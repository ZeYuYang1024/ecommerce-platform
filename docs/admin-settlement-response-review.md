# 平台结算响应契约审查

**可行。** AdminSettlementControllerTest 已在 standalone MockMvc 中用公共 JacksonConfig 创建 JsonMapper，交给 JacksonJsonHttpMessageConverter 写出响应。两个接口均直接包装服务结果，补测只需修改该测试类。

现有 POST 覆盖日期省略、历史日期透传及非法日期业务码。GET 覆盖默认和显式分页、字符串分页元数据，以及非数字和溢出参数被拒且服务未调用。应保留这些断言和调用校验。两端共用的 settlement() 只填了 netAmount，成功响应对 SettlementVO 也只检查了这一项。

对 POST 的 $.data 和 GET 的 $.data.records[0] 复用同一组独立期望，逐项核对 13 个字段，忽略字段顺序。

- 公共配置将 Long 写为字符串，LocalDate 默认采用 yyyy-MM-dd。检查 id 为字符串 "9007199254740993"，settlementDate 为日期字符串，statusText 为预期文本。
- totalOrderCount、totalPaymentCount、totalRefundCount、adjustmentCount 和 status 均应为 JSON 整数，分别核对值。
- totalOrderAmount、totalPaymentAmount、totalRefundAmount、baseNetAmount 和 netAmount 均应为 JSON 数字。选用五个不同金额，尤其要能检出两种净额互换。

**主要风险。** 从返回夹具生成期望会掩盖错值。先检查 JSON 类型，再从原始数字按 BigDecimal 读取并用 compareTo 比较，避免经 double 丢失精度或因尾零误报。验证时分别扰动两端的返回值，共用夹具需隔离改动。服务已模拟，测试无法证明实际结算计算或数据库映射正确。
