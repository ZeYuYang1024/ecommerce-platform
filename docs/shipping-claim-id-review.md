# 发货占用标识精度审查

基线 `ef1cbdb2`。物流端 `OrderClient:18–29`、订单端 `AfterSaleController:106–130` 与 [写协议](shipping-claim-contract.md) 的四条映射一致。路径订单号 `id` 和申请时的查询参数 `shippingId` 均为 `Long`，控制器直接传给 Claims。字符串 `shippingNo` 是另一个必传字段。静态核查未见截断。

## 缺口与边界

`ShippingClaimConsumerTest` 和 `ShippingClaimProviderTest` 已校验路由与分派，但只使用订单号 42 和发货 ID 93。两者转为 int 再转回 long 仍相等。若大订单号因此变成另一个有效订单号，占用或释放可能指向错误对象，HTTP 和业务码仍可能成功。

| 四操作的订单号 | 仅托管申请的 shippingId | 覆盖目的 |
| --- | --- | --- |
| 42 | 93 | 保留小值 |
| 9007199254740993 | 9007199254740995 | 两个奇数均无法用 double 精确表示，且互换可检出 |
| 9223372036854775807 | 9007199254740993 | Long.MAX_VALUE 上界，订单号缩窄为 int 后为 -1 |

两端分别以原始样例为期望。Feign 每例只发一次，核对 HTTP 方法、完整路径和精确查询集合，含十进制原值。MockMvc 核对 HTTP 200、业务码 200 和 Claims 唯一调用的全部原值，区分普通释放 `releaseUnconfirmed` 与取消释放 `releaseCancelled`。保留旧申请省略两个可选参数时的 `null`、`false` 默认值。

## 验证范围与回退

建议在隔离副本分别将 Feign 输入订单号、控制器传给 Claims 的 shippingId 经 int 缩窄后转回 long，保持期望独立，确认对应大值用例失败，恢复后复测。此审查仅覆盖本地契约边界，不验证持久化或线上行为。回退只需撤销新增契约测试改动和本审查文档，无需服务或数据变更。
