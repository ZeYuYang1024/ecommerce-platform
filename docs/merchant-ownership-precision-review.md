# 商家整单归属查询的长 ID 精度审查

**结论：建议仅补双端契约回归。** 静态检查未发现现有链路丢失精度。当前分支起点 `7fec00df` 与本地 `origin/master`（`bfad3cf9`）的支付服务及其单测有其他差异，`requireMerchantOrder` 的归属判断、两端接口、契约测试和样本一致。

支付侧 `PaymentServiceImpl` 通过 `OrderClient` 发起 `GET /api/v1/internal/orders/merchant/owns-entire-order`。查询参数为十进制 `merchantId` 和字符串 `orderNo`，Feign、`OrderInternalController` 与 `OrderInternalApi` 均用 Long 表示商家 ID。订单侧按订单号查单并检查整单归属。支付侧仅在响应非空、业务码为 200 且 data 为 true 时放行。若传输时身份发生变化，可能误拒合法商家，也可能按另一商家的身份放行。

`9ff0a8f6` 的两端测试和 `merchant-ownership-v1.json` 至今只用 2001 与 ORDER-1，转 int 或 double 仍能精确表示。支付服务单测模拟了客户端，无法验证线上参数文本。`66c833f1` 的大 ID 覆盖限于发货占用。

## 建议与回退

- 保留原样本及 owned、denied 两态。在 MerchantOwnershipConsumerTest 和 MerchantOwnershipProviderTest 中为 9007199254740993（2⁵³ + 1）和 9223372036854775807（Long.MAX_VALUE）各加两态，每端共六例。十进制文本与 Long 值分别显式给定。前者经 double 会舍入到 9007199254740992，后者转 double 再转 long 可能饱和回原值，不能单独检出该问题。
- Feign 严查方法、路径和全部查询参数，保留响应码、消息及布尔值校验。MockMvc 核对 HTTP 200、完整 JSON 和唯一 API 调用的精确实参，避免 denied 因模拟对象默认返回 false 而误通过。
- 后续离线运行双类，在两端测试边界临时模拟 double 舍入，确认两端 2⁵³ + 1 用例均失败，恢复后复测。本次仅静态审查，未执行变异或联调。
- 回退时仅撤销两类测试的新增覆盖，保留原契约与两态断言。无需生产发布、数据回填或回滚。
