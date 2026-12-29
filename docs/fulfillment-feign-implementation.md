# 履约摘要 Feign 契约实施记录

订单侧新增 `postsOrderIdsAndDecodesFulfillmentSummary`，保留反射、原样本直读和扩展字段测试。通过 SpringMvcContract 创建 LogisticsClient 代理，使用平台 JacksonConfig 提供的 JsonMapper 编解码。内存 Client 捕获唯一一次 POST，检查完整 URL `http://ecommerce-logistics/api/v1/internal/logistics/fulfillment-summary`。请求树与独立字面量 `["9007199254740993","9007199254740995"]` 比较，核对超过 JavaScript 安全整数上限的两个订单号的字符串类型、值和顺序。

内存 Client 以 200 返回物流 v1 样本原始字节。解码器按 Feign 传入的 type 从响应流读取嵌套结果，复用 assertResponse 核对两项顺序、状态、轨迹、时间、空值和计数。覆盖范围限于测试编解码器与代理调用，未验证生产 HTTP、消息转换器或服务端请求体绑定。未操作生产环境或数据库。

## 离线验证

在仓库根目录使用 JDK 21 执行。变异前和恢复后各运行一次双端命令，两次均退出 0，订单 2 项、物流 2 项全部通过。

```bash
mvn -o -pl ecommerce-logistics,ecommerce-order -am -Dtest=FulfillmentSummaryProviderTest,FulfillmentSummaryConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
```

仅将 `ecommerce-logistics/src/test/resources/contracts/fulfillment-summary-v1.json` 首项的 `shippingCount` 改为 `shippingCountRenamed`，保持值 3 和第二项不变。分别执行以下命令，避免一端失败中断另一端验证。

```bash
mvn -o -pl ecommerce-logistics -am -Dtest=FulfillmentSummaryProviderTest -Dsurefire.failIfNoSpecifiedTests=false test
mvn -o -pl ecommerce-order -am -Dtest=FulfillmentSummaryConsumerTest#postsOrderIdsAndDecodesFulfillmentSummary -Dsurefire.failIfNoSpecifiedTests=false test
```

| 变异期间 | 退出码 | 运行 | 失败 | 证据 |
| --- | ---: | ---: | ---: | --- |
| 物流 | 1 | 2 | 1 | responseMatchesPublishedContract 整树比较发现首项键名不一致 |
| 订单 | 1 | 1 | 1 | postsOrderIdsAndDecodesFulfillmentSummary 在 assertResponse 中期望 3，实际 0 |

四次运行均无错误或跳过。变异前确认样本与 HEAD 一致，变异测试结束后从 HEAD 恢复，用 sha256sum 核验。

- 原始及恢复后 SHA-256 均为 `594408e3050acf9301cfda5fbb3bddee28a5bc2cf1bb89ed0eed7482071686c8`。
- 临时变异 SHA-256 为 `aca658b6a451236dbe72ee489ef5d0157e03d9967a6dafb57d7f842d697f1b7e`。

回滚时撤销本次测试和记录提交即可，物流样本无持久改动。
