# 退款分页单值绑定审查

基线 `d666002e`。建议采用方案 B。对仓内两个 Feign 调用端兼容。行为变化集中在重复别名和混用两种写法的请求，依赖原名优先的调用方将收到空 400。

## 本地字节码证据

根 POM 引用 Spring Boot 4.2.0，本地 `spring-boot-dependencies-4.2.0.pom` 管理 Spring Framework 7.1.0。用 `javap -v -p` 核对本地 Maven 缓存的 spring-web 7.1.0，用 `javap -c -p` 核对 spring-core 同版本。

- `RequestParamMethodArgumentResolver.resolveName` 在偏移 112 读取原名，121 的 ifnonnull 跳过别名。仅当结果为 null 时才拼接 `[]`（常量 #312），在 131 再查一次。145–159 对单值取首元素，多值保留数组。
- `ArrayToStringConverter` 将数组转为列表，委托 `CollectionToStringConverter` 用逗号连接。控制器接收 String，无法从绑定结果区分多个订单号和一个带逗号的订单号。

鉴权通过且其他参数有效时，按基线代码推导如下，尚未运行 MockMvc。

| 输入 | 基线行为 | 方案 B |
| --- | --- | --- |
| `orderNo[]=A&orderNo[]=B` | 原名计数漏检，可查询 `A,B` | 空 400 |
| `orderNo=A&orderNo[]=B` | 查询 A | 空 400 |
| `cursor=1&cursor[]=2` 或 `limit=1&limit[]=2` | 使用原名 1 | 空 400 |
| `cursor[]=1&cursor[]=2` | 逗号串已被数字格式校验拒绝 | 空 400 |
| `orderNo[]=A,B` | 查询单个订单号 `A,B` | 保持 |

## 兼容性与验收

订单端 `CheckoutPeers` 的 `RefundRecovery` 调用（82、119 行）分别传 null 或单个订单号。会员端 `CheckoutPayments` 的 `CheckoutDriver` 调用（151 行）传可选订单号和游标。两端均声明原名单值参数，页大小均传 100。仓外调用方式未核实。

`CheckoutRefundControllerTest` 已覆盖原名重复、鉴权优先、单值逗号、缺省和空分页参数、数值边界。缺口是方括号别名及混用。建议先用重复订单号别名和有效原名混用证明旧实现失败，单测重复分页别名无法证明修复生效。

保留 String 绑定。在控制器内通过令牌检查后、格式校验前，分别对 orderNo、cursor、limit 的原名和对应别名求值数量之和。缺失计零，空串和相同值均按出现次数计，任一和超过一即拒绝。不要拆分逗号或按字段间总数判断。

MockMvc 对三个字段各测重复别名、原名与别名混用（含同值和空值），断言授权时空 400、未授权时空 403，账本均无交互。对照组验证单个别名、含逗号订单号、缺失或单个空分页值的默认值 0 和 100，核实 ledger.page 实参。保留单个空白订单号返回 400。
