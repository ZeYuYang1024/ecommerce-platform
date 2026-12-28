# 商品端库存写依赖退役审查

审查基线为 `origin/master` 的 `3f5ada157d2142ff8caf8dd7c78eb3071f15a9b9`。建议仅删除 `com.ecommerce.product.client` 下的 `InventoryClient`、`InventoryClientFallback` 和 `StockSetRequest`。

## 依据与边界

- 商品端未发现三文件之外的调用、按名称取 Bean、反射加载、工厂集合注入或专属配置。其他模块的同名类型独立保留。
- `ProductApplication` 的无参 `@EnableFeignClients` 会扫描该接口，`@Component` 注册回退工厂。若调用失败并触发回退，工厂返回的实现会报告成功。删除将减少注册项。保留 Feign 依赖及 `MerchantSalesClient`、`ReviewOrderClient`。
- `ProductServiceImpl` 第 348、406 行在创建商品和更新时新增 SKU 的路径中写入 `product-created` Outbox。`InventoryInitStockListener` 调用 `initializeStockIfAbsent`，仅为缺失记录初始化零库存。保留发布和消费链路。
- 内部 POST `/api/v1/internal/inventory/{skuId}` 调用 `setStock`，可设置库存。保留库存服务全部 API，包括管理端和商家设库存、内部扣减和释放，以及消息驱动的扣减、释放和消耗。

静态审查无法排除仓库外配置与运行时动态引用。删除后需离线清理构建并测试商品模块及依赖，核对三类无残留。

## 复核命令

```sh
git rev-parse origin/master 3f5ada1
git grep -inE 'InventoryClient|StockSetRequest|initStock|internal/inventory|ecommerce-inventoryFeignClient' origin/master
git grep -inE 'inventory|stock|getBeans?|forName|loadClass|FallbackFactory|FeignClient' origin/master -- ecommerce-product ecommerce-common
git grep -nE 'product-created|initializeStockIfAbsent|stockService\.' origin/master -- ecommerce-product/src/main ecommerce-inventory/src/main
git show 3f5ada1:ecommerce-inventory/src/main/java/com/ecommerce/inventory/controller/StockController.java
```
