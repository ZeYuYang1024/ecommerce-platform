# 商家对账数值绑定审查

**结论：通过。** 基于 `b0bdf3bc` 的实现前静态审查，建议按计划 B 补齐 MVC 测试。

`MerchantReconciliationControllerTest` 已覆盖默认和指定分页、商家头缺失或非数字、商家头与查询参数冲突。现有大值仅用于商家头，详情路径最大只测到 99，无法发现路径 ID 缩窄。三个参数均缺少非数字和正溢出用例。

- 复用 standalone MockMvc 和真实 `GlobalExceptionHandler`。固定有效商家头，每次只改一项。对 `int page`、`int size` 分别传入 `invalid` 和 `2147483648`，对路径 `Long id` 传入 `invalid` 和 `9223372036854775808`。异常处理器将类型不匹配映射为 HTTP 400 和 `code=400`，六例均应断言这两项及服务零交互。
- 服务的两个详情参数和 `ReconciliationVO.id` 均为 Long。用商家头 `4294967301` 和路径 `4294967302`，以 Mockito `only()` 验证按此顺序精确调用 `getReconciliationDetailByMerchant`，并断言 HTTP 200、`code=200` 和 `data.id=4294967302`。路径缩窄为 int 时该例应失败。

变异验证仅在临时副本中进行。将路径参数改为 `int id` 时，同步将服务调用改为 `getReconciliationDetailByMerchant(merchantId, (long) id)`，使实参可自动装箱为 `Long`。确认编译通过且新增大 ID 用例实际执行，以 HTTP 状态断言失败（期望 200，实际 400）作为证据。编译失败不能证明测试能发现缩窄。

本次仅审查测试设计，未运行测试，不涉及网关或数据库隔离验证。
