# 手工退款状态回查独立复核

本地分支起点为 `457e216`，本次独立审查依据的远端快照为 `b71d4b1`。建议在持久化迁移前补齐 GET 三态双端契约。现有 `manual-refund-request-v1.json` 覆盖 POST 请求，订单 `order-phase1/http/manual-refund-state.json` 仅记录拒绝响应。订单已有三态业务测试，支付 `PaymentServiceImplTest` 直接模拟 Java 返回值，双方尚未用同一份 JSON 验证回查。

`AfterSaleController` 与 `OrderClient` 均声明 GET `/api/v1/internal/orders/{orderNo}/manual-refunds/{requestId}`。订单 `ManualRefundHistory.state()` 优先返回 `REJECTED`，无拒绝时有请求返回 `PENDING`，两者皆无返回 `UNKNOWN`。支付 `PaymentServiceImpl.manualRefundResult` 在本地结果为空时回查，仅对业务码 200 的前两种字面值单独处理。拼写漂移也会落入 `UNKNOWN`，只断言最终状态可能漏报。

建议订单维护唯一 v1 三态成功样本。双端核对路径和变量顺序，订单仅模拟 Outbox，经真实状态判断和控制器用 JacksonConfig 严格比对完整响应。支付按客户端实际返回泛型解码，先独立断言 code、message 和各场景预期 data，再驱动本地空结果回退并核对状态、退款号和拒绝原因。可临时改错 UNKNOWN 字面值验证双端均能捕获。

本次仅静态审查。Outbox 清理后的历史状态恢复、持久化和生产验证仍未覆盖。
