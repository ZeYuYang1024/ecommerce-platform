# 退款查询失败后按原游标重试审查

在 `origin/master`（`3d818e27`）的支付服务 MVC 测试中，未发现会员带订单过滤条件查询失败后，用相同参数再次请求并成功的用例。控制器每次请求校验后直接调用一次 `ledger.page(orderNo, offset, size)`。缺口在回归测试，现有实现未显示需要增加服务端自动重试。

## 远端证据

用以下命令核对远端快照，行号均对应该版本。

```sh
git show origin/master:ecommerce-payment/src/test/java/com/ecommerce/payment/controller/CheckoutRefundControllerTest.java
git show origin/master:ecommerce-payment/src/main/java/com/ecommerce/payment/controller/CheckoutRefundController.java
git show origin/master:docs/checkout-refunds-mvc-review.md
```

- 测试第 58–144、164–264、320–445 行已覆盖共享响应样本、订单和会员默认查询、最大边界、字符串游标前进、鉴权优先及 403/400 拒绝时零读取。原计划矩阵无需重建。
- 第 147–162 行 `ledgerReadFailureReturnsServerErrorWithoutExposingDetails` 只用订单令牌请求一次默认页 `(null, 0L, 100)`，核对通用 500 和异常信息隐藏后结束。
- 第 267–287 行 `isolatesAuthorizationFiltersAndResultsAcrossConsecutiveRequests` 在同一实例依次执行订单过滤查询、无令牌拒绝、会员默认查询。中间的 403 未读取账本，最后一次也更换了参数，无法验证账本异常后的恢复。

## 建议补测

同一 standalone MockMvc 注册 `GlobalExceptionHandler`，共用一个模拟账本。两次独立发送 `GET /internal/checkout/v2/refunds`，均携带会员 `X-Checkout-Token`，使用非空 `ORDER_NO`、`cursor=17`、`limit=1`。对 `page(ORDER_NO, 17L, 1)` 连续设置首次抛出带私有标记的异常、第二次返回 `singleRefundPage(ORDER_NO, "1", "23")`。

1. 首次响应 HTTP 和业务码均为 500，消息为 `Internal server error`，无有效 data，全文不含私有标记。发送第二次请求前核验精确调用一次且无其他交互，防止单次请求内部重复读取。
2. 原样重发后复用 `assertSingleRefund` 核验 HTTP 和业务码 200、单条退款的订单号、退款号、关联请求键及字符串游标 `"23"`。不重置账本，用 `times(2)` 核验原参数累计两次，再检查无其他交互，防止丢失过滤条件或提前推进游标。

## 冲突处理建议

以本地审查起点 `bd6535dd` 与远端分别对共同祖先做三点差异检查，两侧均新增了上述测试文件和 `docs/checkout-refunds-mvc-review.md`。两处 add/add 均保留远端全文，旧审查文档原样保留，仅在远端测试上追加重试用例及必要导入。集成后对照远端应仅有本审查新增和测试增补，再离线复跑控制器与支付服务测试。本次仅静态审查，未执行合并或修改代码。
