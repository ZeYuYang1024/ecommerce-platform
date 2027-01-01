# 商品创建后库存初始化契约审查

`7fec00df` 与本地 `origin/master`（`51fcd3f8`）的相关生产者、消息、监听器、库存服务及对应测试一致。两条基线均可用一个库存单测类离线补齐消费端覆盖。

- 商品创建和编辑时新增 SKU，`ProductServiceImpl` 都在插入后将 `ProductCreatedMessage(spuId, skuId)` 写入 `product-created` 的 outbox。商品服务和发布器测试用 `any(ProductCreatedMessage.class)` 匹配，无法发现两个 ID 传反。公共 JSON 测试覆盖消息格式，未验证消费行为。
- 两条基线均无直接测试覆盖 `InventoryInitStockListener`。可用 Jackson 解析含两个不同且超过 32 位整数范围的 ID 的固定 JSON，反射核对 topic `product-created` 和消费组原值 `${spring.application.name}-init`。构造器注入模拟服务，验证仅调用一次 `initializeStockIfAbsent(skuId)`，失败时上抛同一异常实例。
- `StockServiceImplTest` 已覆盖已有库存、缺失时建零库存、插入冲突后复查命中。缺少复查仍为空的分支。将真实监听器接到真实服务，模拟 `StockMapper` 两次查询均为空、其间插入抛出 `DuplicateKeyException`，可核对两查一插及原异常穿透。

固定 JSON 无法验证生产者实际传参顺序。上述测试无需启动 RocketMQ 或数据库，也不验证实际投递或重试。
