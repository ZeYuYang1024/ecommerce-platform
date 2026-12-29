# 手工退款状态回查独立复核

本地分支起点为 `457e216`，本次独立审查依据的远端快照为 `b71d4b1`。建议在持久化迁移前补齐 GET 三态双端契约。现有 `manual-refund-request-v1.json` 覆盖 POST 请求，订单 `order-phase1/http/manual-refund-state.json` 仅记录拒绝响应。订单已有三态业务测试，支付 `PaymentServiceImplTest` 直接模拟 Java 返回值，双方尚未用同一份 JSON 验证回查。

`AfterSaleController` 与 `OrderClient` 均声明 GET `/api/v1/internal/orders/{orderNo}/manual-refunds/{requestId}`。订单 `ManualRefundHistory.state()` 优先返回 `REJECTED`，无拒绝时有请求返回 `PENDING`，两者皆无返回 `UNKNOWN`。支付 `PaymentServiceImpl.manualRefundResult` 在本地结果为空时回查，仅对业务码 200 的前两种字面值单独处理。拼写漂移也会落入 `UNKNOWN`，只断言最终状态可能漏报。

建议订单维护唯一 v1 三态成功样本。双端核对路径和变量顺序，订单仅模拟 Outbox，经真实状态判断和控制器用 JacksonConfig 严格比对完整响应。支付按客户端实际返回泛型解码，先独立断言 code、message 和各场景预期 data，再驱动本地空结果回退并核对状态、退款号和拒绝原因。可临时改错 UNKNOWN 字面值验证双端均能捕获。

本次仅静态审查。Outbox 清理后的历史状态恢复、持久化和生产验证仍未覆盖。

## 双端契约与离线复测

订单端在 `AfterSaleServiceTest` 中用 MockMvc 调用真实控制器和服务，核对 Outbox 查询键、查询顺序及 JacksonConfig 序列化后的完整 JSON 树。支付端在 `PaymentServiceImplTest` 中检查 GET 路径和两个路径变量，按 OrderClient 方法实际泛型解码同一文件。先逐项断言 code、message、data，再验证本地空页回退得到的状态、退款号和原因。

在仓库根目录用 Bash 执行。订单已有支付模块测试依赖，支付测试失败会让 Maven 跳过订单模块，因此变异时单独再跑订单测试。两次变异均只替换 data，场景键保持 UNKNOWN。

```bash
mvn -o -fae -pl ecommerce-order,ecommerce-payment -am -Dtest=AfterSaleServiceTest,PaymentServiceImplTest -Dsurefire.failIfNoSpecifiedTests=false test

sample=ecommerce-order/src/test/resources/contracts/manual-refund-state-v1.json
sed -i 's/"data": "UNKNOWN"/"data": "UNKN0WN"/' "$sample"
mvn -o -fae -pl ecommerce-order,ecommerce-payment -am -Dtest=AfterSaleServiceTest,PaymentServiceImplTest -Dsurefire.failIfNoSpecifiedTests=false test
sed -i 's/"data": "UNKN0WN"/"data": "UNKNOWN"/' "$sample"

sed -i 's/"data": "UNKNOWN"/"data": "UNKN0WN"/' "$sample"
mvn -o -pl ecommerce-order -am -Dtest=AfterSaleServiceTest -Dsurefire.failIfNoSpecifiedTests=false test
sed -i 's/"data": "UNKN0WN"/"data": "UNKNOWN"/' "$sample"

mvn -o -fae -pl ecommerce-order,ecommerce-payment -am -Dtest=AfterSaleServiceTest,PaymentServiceImplTest -Dsurefire.failIfNoSpecifiedTests=false test
```

首次及还原后均为支付 38 例、订单 18 例全部通过。变异时两条 Maven 命令各退出 1，各仅 UNKNOWN 用例失败。支付端在解码后读到 `UNKN0WN`，在回退前即失败。订单端实际返回 `UNKNOWN`，与变异信封不符。

本次仅跑上述两个测试类，未新增模块依赖，未启动真实 Feign 网络调用、数据库或生产服务。Outbox 清理后的恢复与持久化仍未验证。回退可撤销本次测试、样本及文档提交。
