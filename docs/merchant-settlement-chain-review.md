# 商家结算跨层隔离审查

基线 `5394725c`。方案可行。当前 `SettlementServiceImpl.listByMerchant` 每次调用都通过 `MerchantOrderScope.load` 获取订单号，空范围提前返回。静态审查未发现复用前一商家范围的逻辑。

## 覆盖缺口

`MerchantSettlementControllerTest` 用模拟服务验证请求头优先级，`MerchantSettlementFilterTest` 直接调用服务验证查询条件。两者均未在同一实例上连续切换商家，追踪请求头到支付和退款查询的实际绑定值。

## 建议验收

- 单个 MockMvc 测试复用真实控制器和服务，依次请求 `GET /api/v1/admin/merchant/settlement`。前两次将 `X-Merchant-Id` 与查询参数 `merchantId` 分别设为 A/B、B/A。按商家 ID 模拟两组互不相交的订单，逐次核对订单客户端入参和两个 Mapper 的调用次数。
- 沿用过滤测试的 Lambda 元数据初始化方式。每次请求后立即解析两个 wrapper 的 SQL，按 `order_no IN` 占位符取绑定值，忽略顺序、精确核对数量和值。确认支付状态 1、3 和退款状态 1 分别以 AND 连接，排除 OR 放宽范围。仅断言空响应会漏掉查询串用。
- 第三次请求头为 C，查询参数为 A。确认客户端收到 C 并成功返回空列表，响应为空页，两个 Mapper 均无新增调用。显式桩和调用校验可防止未匹配的模拟返回值被当作空范围。

范围限于支付模块单文件回归。模拟订单客户端和 Mapper，无法验证网关请求头可信性、订单服务实际归属或数据库执行结果。无需改生产代码，回退时删除新增测试文件即可。
第三次请求的订单范围为空时，支付和退款查询均不得复用前两次请求绑定的订单号。
