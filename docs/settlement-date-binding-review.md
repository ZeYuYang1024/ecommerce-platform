# 结算日期绑定审查（b285f01b）

同意计划 A。POST `/api/v1/admin/settlements` 的 Spring 绑定优先取 `date`，缺失时才取 `date[]`。混传时若前者是有效历史日期，后者会被忽略，`SettlementServiceImpl` 仍可执行 `ensureDay` 写入。仅检查绑定后的字符串无法识别这类歧义。

仅在 `AdminSettlementController.generate` 调服务前合计两个名称的 Servlet 参数值个数，缺失计零，不过滤空值、不去重。超过一个即抛 `BusinessException(SETTLEMENT_DATE_INVALID)`。保留缺省传 null（服务取昨日）、单个任一名称的原有绑定及服务解析。管理端省略或传单个 date，checkout-v2 脚本传单个 date，均兼容。无需改 GET、服务、公共层或数据库。

基线 MockMvc 已测缺省、单 date 和服务抛错，后者仅断言 HTTP 状态及业务码且调用服务一次。服务测试验证当天不调用 ensureDay，未覆盖混名绑定。建议先用有效历史 date 混传另一日期复现，再补单 date[] 成功、两种名称各自重复及混传（含同值）的用例。多值均须验证服务零交互，并按 GlobalExceptionHandler 和 Result 的非空字段序列化规则严格断言 HTTP 200、响应体仅为 `{"code":50010008,"message":"请选择已结束的结算日期"}`。
