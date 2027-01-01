# 退款证据查询重复订单号独立审查

基线为 origin/master 265a0932。合并提交 82571406 的文件树与基线一致，冲突的 HTTP 审查文档和控制器测试均完整保留远端版本。

## 结论

建议通过修订方案，仅在 GET /internal/checkout/v2/refunds 增加重复参数检查。以下为静态审查，尚未实施或运行变异测试。

CheckoutRefundController.refunds 将可选 orderNo 绑定到 String，仅校验空白和 32 字符上限。MVC 可能把两个短值 A、B 合成单值 A,B，通过现有校验。RefundLedger.page 对非 null 参数使用 a.order_no=? 精确匹配，可能返回错误空页或匹配另一订单。补偿扫描可能因此漏掉证据。远端 CheckoutRefundControllerTest 已覆盖重复 cursor、limit，尚未覆盖重复 orderNo。

## 调用方兼容性

- 订单端 CheckoutPeers 的 refunds 只声明一个 String 订单号。RefundRecovery 分别传 null 扫描全量、传 no 查询单笔。
- 会员端 CheckoutPayments.refunds 声明一个可选 String，CheckoutDriver.page 原样转发 order。两端均无需传多值，分页和响应契约可保持不变。

## 实施验收建议

在令牌检查通过后、访问账本前读取 request.getParameterValues("orderNo")，数组非 null 且长度大于 1 时返回空体 400。省略时保留全量查询，单值沿用原校验，不拆分逗号、不去重、不丢弃空项。无需改动公共绑定或客户端。

用 MockMvc 的 param 传入多个短值，覆盖同值、异值、首空、尾空及双空。其他参数保持合法，分别验证有效令牌返回空体 400、无权返回空体 403，均断言账本零交互。另用单值 A,B 验证原样传入账本，保留省略及单值边界回归。移除防护后重复短值用例应失败，恢复后复测。
