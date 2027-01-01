# 商品创建事件生产端审查（A）

设计可行。对比 `7fec00df` 与本地 `origin/master`（`d8279240`），`ecommerce-product` 和公共 DTO `ProductCreatedMessage.java` 均无差异。两版入队参数顺序正确，现有测试无法发现两个 Long ID 互换。

- 创建路径见 `ProductServiceImpl.java:333–352`。插入 SPU 后逐个插入 SKU，每次插入后入队一次，循环结束另发搜索同步。
- 编辑路径见 `ProductServiceImpl.java:385–415`。请求 ID 为空时插入并入队，保留的旧 SKU 只更新。两处均使用聚合类型 `product`、SPU ID 十进制字符串键、主题 `product-created` 和消息 `(spuId, skuId)`。
- `ProductServiceImplTest.java:205–221,309–329` 的创建用例只有一个 SKU，键匹配任意字符串。混合编辑校验键为 `1`。两者只检查消息类型，且预先过滤聚合类型，可能漏掉同主题的额外错误调用。

建议保留原回归。服务在插入前生成 ID，可用 Mockito 在 insert 时覆盖为互异且超过 32 位范围的固定 ID。仅按主题筛选全部调用，逐条校验聚合类型、键和两个消息字段。创建两个 SKU 应恰有两条，混合编辑应仅有新增 SKU 的一条，并验证旧 SKU 已更新。按无序且保留重复次数的集合比较，允许搜索同步。审查只覆盖本地服务入队契约，未连接数据库、MQ 或生产环境，未执行测试或变异验证。
