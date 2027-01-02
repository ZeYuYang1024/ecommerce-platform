# 收银台退款分页 HTTP 审查

基线 `7fec00d`，设计 A 可实施。支付模块已有 starter-test，父 POM 开启参数名保留，可用 standalone MockMvc 加载真实 `CheckoutRefundController`，仅模拟 `RefundLedger`。无需改运行时或连接数据库。

## 协议与调用方

- `CheckoutV2` 定义 `GET /internal/checkout/v2/refunds`，只接受一个 `X-Checkout-Token`。匹配 `checkout.v2.tokens.order-payment-refund` 或 `checkout.v2.tokens.member-payment-refund` 即可。配置值须为 32–256 个可见 ASCII 字符，排除空格和逗号。单方空配置不影响另一方。
- 订单侧 `CheckoutPeers` 与 `RefundRecovery` 支持全局扫描和按单查询，会员侧 `CheckoutPayments` 与 `CheckoutDriver` 传可选订单号和游标。两侧均传 limit=100，依赖字符串 nextCursor 续页。
- 控制器先验头，再校验字符串参数。orderNo 可省略，传入时非空白且 Java 长度 ≤32。cursor 默认 0，限 1–19 位 ASCII 数字且不超过 Long.MAX_VALUE。limit 默认 100，范围 1–500，禁止前导零。

## 覆盖缺口与验收

`RefundLedgerMySqlTest.accessAndBounds` 直接调用方法，仅断言缺头、会员成功、501、重复头的状态码。网关路由测试也未执行支付 MVC 绑定。新增测试应写死路径、头名和参数名，使用两个不同的合成令牌。

1. 分别验证订单和会员成功。省略参数核对 `page(null, 0L, 100)`，显式传 32 位订单号、非零游标和 500 核对实参。断言 HTTP 200、code=200、message=success、data.items 数组及非空字符串 data.nextCursor。
2. 缺头、错头、重复有效头、双方空配置均应返回 403。错误令牌叠加非法数字仍应返回 403。
3. 有效令牌下逐项传空白或 33 位订单号、负游标、`9223372036854775808`（19 位，触发解析溢出）、limit 0 或 501，均应返回 400。所有拒绝场景断言账本零交互。

本次仅静态核查。后续离线测试覆盖 MVC 映射、绑定和响应序列化，数据库分页及跨服务通信另行验证。

## 补充回归

有效令牌下，显式传入 `cursor=&limit=` 时应按默认值调用 `page(null, 0L, 100)`。空字符串订单号、非数字游标和 20 位前导零游标（数值为 1）均应返回 400，且不调用账本。

## 账本读取异常独立复核（origin/master 87b78de0）

远端 `CheckoutRefundControllerTest` 已覆盖成功分页、末页、鉴权及参数拒绝，未让 `RefundLedger.page` 抛出读取异常。`RefundLedgerPageTest` 验证了查询无记录时的合法空页，无法发现控制器吞掉异常并返回同样的成功空页。调用方可能因此误判扫描结束。

`CheckoutRefundController.refunds` 只捕获游标解析异常，账本读取发生在该捕获范围之外。支付应用通过 Spring Boot 自动配置加载公共模块，后者的 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 列出了 `GlobalExceptionHandler`。普通 `IllegalStateException` 进入其通用异常分支，返回 HTTP 500 和业务码 500。业务异常、`IllegalArgumentException` 和实现 `ErrorResponse` 的异常另有处理，不能套用这一预期。现有 standalone MockMvc 不会自动加载该处理器。

建议保留上游用例，在异常用例里用真实控制器并显式调用 `setControllerAdvice(new GlobalExceptionHandler())`。携带有效订单令牌请求上述 GET 路径，省略查询参数，让 `page(null, 0L, 100)` 抛出带唯一合成标记的 `IllegalStateException`。验证该调用恰好一次且账本无其他交互，断言 HTTP 500、`code=500`、`message=Internal server error`，响应全文不含标记，`data` 缺失或为 null，无分页内容。后续可在隔离副本中临时改为捕获异常并返回成功空页，确认用例失败后还原复测。本次仅静态复核，未验证运行时自动装配。

## 配置令牌边界复核（origin/master a55b9778）

控制器要求单个请求头，再分别调用 `CheckoutV2.authorized`，任一调用方通过即可。该方法先校验配置格式，再比较请求值。仅向合法配置发送异常头，即使移除格式校验也可能因值不同而返回 403，因此需让请求值与待测配置完全相同。

`CheckoutRefundControllerTest` 已覆盖匹配的 31 字符配置。`CheckoutRefundTokenConfigurationTest` 还对订单和会员两侧分别覆盖了 31、257 字符及内含逗号或空格的配置，验证 403、账本零交互和另一方查询成功。两类测试离线共通过 44 例。

两侧仍缺少 256 个合法字符匹配成功，以及长度合规但内含非 ASCII 字符的匹配配置被拒绝。建议用合成值在同一 MockMvc 实例中验证后者返回 403 且未访问账本，再用另一方有效令牌确认默认分页成功。此处只验证控制器，不推断真实网关对请求头的处理。

`CheckoutRefundControllerTest` 在所有 403 和 400 场景中同时断言响应体为零字节，防止拒绝请求时泄露信息。

## 分页参数的 ASCII 数字约束（033eb508）

现有非法参数用例无法检出将 `[0-9]` 放宽为 Unicode 十进制数字的改动。Java 会将 `cursor=１２` 和 `limit=1٢` 都解析为范围内的 12，后者的首位仍符合 `[1-9]`。建议在 `invalidParameterWithValidToken` 中分别加入这两例，验证使用有效会员令牌时均返回 400、响应体为零字节且账本零交互。

## 续页游标精度复核（5406ba01）

控制器用 `Long.parseLong` 解析请求游标，直接返回 `RefundLedger.page` 的分页结果。现有 HTTP 测试中非空的 `nextCursor` 只有 `"123"`、`"678"` 和 `"23"`。两方的 `Long.MAX_VALUE` 用例验证了入参和末页，返回游标为 null。该值超出 `double` 的连续整数精确表示范围，转为 `double` 后再强转回 `long` 又会因超界得到 `Long.MAX_VALUE`，因此该用例也可能漏掉入参舍入。

建议保留末页测试，将 `returnsEvidenceAndAdvancingStringCursor` 参数化，让订单和会员各验证 `17 → "23"` 与 `9007199254740993 → "9007199254740995"`。后一组是 2⁵³ 以上的两个相邻奇数，经过 `double` 会分别舍入到 9007199254740992 和 9007199254740996。用精确的 long 常量核对 `page(ORDER_NO, cursor, 1)` 仅调用一次且无其他交互，保留退款证据断言，并验证 `data.nextCursor` 是字符串且逐字匹配预期值。本次仅静态复核 MVC 边界，未验证数据库或调用方解析。

## 附录：按订单续查的账本分页缺口

基线 `a4d2a475` 的控制器测试已覆盖大游标，但使用了模拟的 `RefundLedger`。`RefundLedgerPageTest` 仅在未指定订单时续查，按订单用例止于恰好满页，现有 ID 约为 50 亿。尚缺对 `RefundLedger.page` 按 ID 合并关联行后，能否精确返回最后一笔已收录退款的游标的验证。

建议用 `PageJdbc` 为订单 A 依次提供多关联的部分退款（ID `9007199254740993`）和同单剩余金额退款。设 `limit=1`，逐页比较完整 `RefundPage`。首页应保留首笔全部关联，游标为字符串 `"9007199254740993"`。将实际游标用 `Long.parseLong` 解析后续查，末页应仅含第二笔且游标为 null。分别核对绑定参数 `(0L, "A", 2)` 和 `(9007199254740993L, "A", 2)`。该 ID 经 double 往返会减 1，可检出精度丢失。模拟行由测试提供，不能验证 SQL 过滤或排序。
