# 退款分页首屏成功契约审查

基线 `7ab0a0b8`。建议合并首屏样本，但先把两个 ID 改成字符串。订单的 `CheckoutRefundConsumerTest` 与会员的 `CheckoutPaymentsContractTest` 中，`FIRST_PAGE` 文本完全相同。支付的 `CheckoutRefundControllerTest.returnsEvidenceAndAdvancingStringCursor` 已检查三项金额和游标，但使用另一组数据，未完整检查时间、原文和关联字段。三套测试可各自通过而响应格式发生漂移。

## 序列化与断言

公共模块的 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 注册了 `JacksonConfig`。它将 long 和 Long 都写成字符串，因此样本应使用 `"userId":"17"` 和 `"afterSaleId":"41"`，消费端 Java 期望仍为 17L 和 41L。refundAttempt 是 Integer，保留数字 2。occurredAt 是 Instant，保留 `2026-01-02T03:04:05Z`，本地日期时间格式器不适用于它。

现有 standaloneSetup 未显式安装应用转换器。建议用 AnnotationConfigApplicationContext 加载 JacksonConfig，取得 JsonMapper 并通过 JacksonJsonHttpMessageConverter 注入新增首屏 MockMvc 测试。用真实控制器和模拟账本，验证默认调用 page(null, 0L, 100)。独立构造 P1、R1、O1 的成功部分退款及完整关联，金额依次为 100.00、12.34、42.34，原文为 refund confirmed，游标为字符串 23。禁止从样本反序列化生成账本返回值，以免错误同步进入两侧。

检查 HTTP 200 和双方数字 code 200，解析实际响应与样本并严格比较整个 data 树，包括数组顺序、字段集合、值和类型。三项金额均为 JSON 数字。忽略信封动态元数据。

## 样本加载与验收

只维护 `ecommerce-payment/src/test/resources/contracts/checkout-refund-page-v1.json`。支付从测试类路径读取。订单和会员没有自动共享支付测试资源，建议从当前工作目录向上查找该仓库相对路径，用 Files.readString 按 UTF-8 读取，兼容模块和仓库根目录启动。缺失时报告查找起点和目标路径，禁止内嵌回退。

保留两端独立的完整对象期望、请求路径和参数断言，以及零游标、超大游标、订单过滤和末页场景。大游标用例应修改 JSON 树中的 nextCursor，避免文本替换依赖空格。

后续实现验收时离线运行上述三类测试，单独把样本 refundAmount 从 12.34 改为 12.35，确认三类均因金额不符失败，再恢复并复测。本次仅做静态审查，未执行变异测试。回滚仅涉及测试与样本，生产代码保持不变。
本次审查针对远端 `origin/master` 的提交 `7ab0a0b8`，交付前需同步该上游提交。

# 会员退款分页 Feign 契约审查

**结论：通过。** 在 `f325b41b`，支付端 `CheckoutRefundControllerTest` 已覆盖 MVC，订单端 `CheckoutRefundConsumerTest` 验证的是订单客户端。会员端 `MemberLedgerTest` 和 `MemberOutcomeHttpTest` 模拟了 `CheckoutPayments`，无法发现该接口的请求注解或响应泛型回归。

`CheckoutDriver.page` 调用 `refunds(order, cursor, 100, token)`，令牌位于末位，与订单接口顺序不同。建议仅新增会员 `CheckoutPaymentsContractTest`，用 SpringMvcContract 和内存 Client 驱动真实会员代理，核对以下契约。

- 请求为 `GET /internal/checkout/v2/refunds`，仅一个 `X-Checkout-Token` 值且与传入值一致。逐项比对完整查询参数及重复次数。全局扫描省略 orderNo，按单补偿携带单号，null 游标省略，显式 0 和续页游标保留，均带 limit=100。
- Jackson 按代理传入的实际返回类型解码，核对成功的 `Result<RefundPage>`、支付号、退款号、订单号、用户、三项金额、退款枚举、状态、时间、关联、原消息及 nextCursor。末页应为项目空列表且 nextCursor 为 null。

方案可离线执行。代理测试中令牌和页大小由测试传入，无法验证驱动选取配置或生产解码器装配。

## 同步 7ab0a0b8 后的实现验收

支付 MockMvc 使用 JacksonConfig 提供的 JsonMapper，完整 data 比对通过，确认 userId 和 afterSaleId 均为字符串，refundAttempt 和三项金额为数字。订单和会员直接解码样本原文，大游标用例修改 JSON 树时使用 BigDecimal 并保留尾零。

离线运行三类测试共 56 项通过。仅将样本 refundAmount 改为 12.35，使用 -Dmaven.test.failure.ignore=true 让依赖模块继续执行，逐份核对 Surefire 报告，三端各有一项因 12.34 与 12.35 不符而失败。恢复样本并去掉该选项后 56 项全部通过。

## 空末页共享契约复核

在 `27ca1a99` 上，订单和会员的 `LAST_PAGE` 均为 `{"code":200,"message":"success","data":{"items":[]}}`。两端都在订单 O1 的游标 23 和无订单过滤的大游标 9007199254740995 后使用它，并断言空列表及游标为 null。支付的 `acceptsMaximumBoundsAndReturnsLastPage` 使用 `doesNotExist()`，该断言允许字段缺失或显式 null。现有测试无法锁定三端共用的末页 JSON 形态。

建议共享。先用首屏的 JacksonConfig 和 MockMvc 配置取得真实响应，账本独立返回 `new RefundPage(List.of(), null)`。若实际输出包含 `"nextCursor":null`，共享样本须保留该字段。支付在首屏资源旁维护唯一末页文件，校验 HTTP 200、数字 code 200 和完整 data 树，严格区分缺失与 null。两客户端复用首屏寻址逻辑读取同一文件，无内联回退，保留两条路径的请求参数、空列表和终止断言，以及支付的双令牌最大边界测试。

验收时仅把样本 data.nextCursor 设为字符串 "24"，检查支付因 data 不一致、订单和会员因游标非空分别失败。还原后重新运行三端测试并核对 Surefire 报告。
