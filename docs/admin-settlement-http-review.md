# 平台日结 HTTP 静态审查

HEAD `7fec00d` 与 origin/master `4d4aa46` 的 ecommerce-payment、ecommerce-common 差异仅在测试。两版在 src/test 检索 `AdminSettlementController` 和 `admin/settlements` 均无命中。远端 PlatformSettlementWindowTest 验证服务查询时间窗，MerchantSettlementControllerTest 覆盖商家接口，平台路由仍缺直接 HTTP 测试。

## 两版共同契约

- AdminSettlementController 将 POST `/api/v1/admin/settlements` 的可选字符串 date 原样交给 generateSettlement。SettlementServiceImpl 第 57–65 行仅在 null 时取昨日，解析失败或日期未结束抛 BusinessException。GlobalExceptionHandler 返回 HTTP 200，业务码为 PaymentErrorCode.SETTLEMENT_DATE_INVALID（50010008）。
- 同路径 GET 将 page、size 按序传给 listSettlements，默认 1、10。参照远端商家测试 shouldPreserveCurrentErrorMappingForNonNumericArguments，非数字整数参数预计在绑定阶段进入通用异常处理，HTTP 和业务码均为 500，服务不应被调用。平台接口尚未运行验证。

## 可行性

可沿用商家测试的 standalone MockMvc，装配真实控制器和 GlobalExceptionHandler，模拟 SettlementService。核对缺省 null、历史日期透传及模拟业务异常，分别验证默认分页、不同显式值及两个参数各自非法的情况。成功响应检查业务码 200、netAmount 和分页 current、size、total、records。无需数据库或网关，模拟服务无法验证昨日计算或实际结算结果。
