# 结算列表参数契约审查

A 已完成源码核对，B 可行。两个测试已注册 GlobalExceptionHandler，均未显式使用平台映射器。沿用 AdminReconciliationBindingTest 的方式，从 JacksonConfig 取得 JsonMapper 并注入 JacksonJsonHttpMessageConverter 即可，无需改运行时代码。

- 管理员和商家的 page、size 均为 int。管理员已有两例非数字，需各补 2147483648 上溢。商家已有六例，覆盖两项分页和 Long 请求头 X-Merchant-Id 的非数字及上溢。缺头另测。
- 现有类型错误用例已检查 HTTP 400、code 值和服务零交互。十例应统一用 `is(400)` 严格匹配数字，并精确匹配 `Invalid request parameter type`。类型转换异常由处理器返回 Result.fail，code 为 int，空 data 由 Result 的 NON_NULL 省略，用 `doesNotHaveJsonPath()` 排除显式 null。
- 成功对照需同步调整。JacksonConfig 将 long 和 Long 写成字符串，管理员 current、size、total 及商家 current、size、记录 id 应严格匹配字符串。netAmount 仍为数字，日期保持原格式。

本次为静态审查，实际响应与用例数留给计划 C 离线验证。
