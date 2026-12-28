# 08 物流履约摘要契约审查

**结论：设计通过，建议补齐双端契约测试。** 基线 `41747df` 中，物流 `InternalLogisticsController` 与订单 `LogisticsClient` 均以 POST 调用 `/api/v1/internal/logistics/fulfillment-summary`，请求体为 `List<Long>`，返回 `Result<List<FulfillmentSummaryVO>>`。两份 DTO 除包名外一致。`ShippingServiceImplTest` 验证业务状态，订单 `ShippingEvidenceTest` 等模拟 Java 返回对象，均无法发现 JSON 格式漂移。

## 所有权与兼容规则

物流负责响应定义及唯一版本化样本，建议放在 `ecommerce-logistics/src/test/resources/contracts/fulfillment-summary/v1/success.json`。订单从模块目录经 `../ecommerce-logistics/` 读取同一文件，保留独立 DTO。新增可选字段时，物流同步更新样本，验证旧订单端忽略未知字段且已有值不变。删除、重命名、改变类型、时间格式或空值语义均按破坏性变更处理，需协调双方迁移并保留旧版验证。

公共模块通过 `AutoConfiguration.imports` 注册 `com.ecommerce.common.config.JacksonConfig`。双方测试用 `AnnotationConfigApplicationContext(JacksonConfig.class)` 获取 Jackson 3 的 `JsonMapper`，按仓库默认配置验证以下约定。

- `Result.ok` 输出数字 `code=200`、文本 `message=success` 和数组 `data`。`NON_NULL` 标注在信封上。
- `orderId` 为十进制字符串，样本选用超过 JS 安全整数的值。`fulfillmentStatus`、`fulfillmentStatusText`、`latestTraceDesc` 为文本，`latestTraceTime` 使用 `yyyy-MM-dd HH:mm:ss`。`shippingCount`、`deliveredCount` 为整数。无轨迹时两个轨迹字段均显式为 null。

## 建议验收

物流模拟服务，向真实控制器提供独立构造的数据，序列化后与样本逐树比较。订单反射读取 `LogisticsClient.getFulfillmentSummary` 的返回泛型，反序列化并逐字段断言，再向内存副本的信封及数组元素添加未知字段复测。

建议新增以下测试后在仓库根目录运行，核对两个模块均实际执行。临时改动样本中的非空状态值，确认双方失败，恢复后复跑。无需数据库或生产连接。

```sh
mvn -pl ecommerce-logistics,ecommerce-order -am -Dtest=FulfillmentSummaryProviderContractTest,FulfillmentSummaryConsumerContractTest -Dsurefire.failIfNoSpecifiedTests=false test
```
