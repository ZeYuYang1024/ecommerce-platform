# 商家结算 HTTP 绑定审查

本地 `7fec00d` 与远端 `6efe157` 的支付生产代码、公共异常处理、相关 POM 和 `MerchantSettlementControllerTest` 一致。旧例已有 standalone MockMvc 和真实 `GlobalExceptionHandler`，仅覆盖头 2001、默认分页 1/10 和日期回包，应保留。远端 `MerchantSettlementFilterTest` 直接调用服务，覆盖订单过滤及空单、查单失败分支，未经过 HTTP 绑定。

可复用旧例配置测试 `GET /api/v1/admin/merchant/settlement`。两例分别使用不同的 `X-Merchant-Id`、与头冲突的 `merchantId` 查询值和可区分的非默认分页。断言 HTTP 与业务码均为 200、回包数据正确，且仅调用一次 `listByMerchant(头值, page, size)`，防止误读查询值、写死身份或交换分页。

按当前异常映射推断，只有查询身份且缺头时，缺头异常实现 `ErrorResponse`，HTTP 与业务码均为 400。头非数字，或合法头下分别传非数字 page、size 时，`MethodArgumentTypeMismatchException` 落入通用兜底，两码均为 500。四例均应验证服务零调用。空分页值可能触发默认值，不能代替非数字用例。

静态审查通过，错误码待离线回归实测。500 仅记录现状。此范围无法证明网关认证或请求头可信。
