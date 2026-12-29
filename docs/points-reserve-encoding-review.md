# 积分预占请求编码静态审查

基线 `c5e1db9`。方案 B 可行，未发现阻塞项。

`MemberClient.reservePoints` 与 `MemberInternalController.reserve` 均以 POST 和 `@RequestBody` 对接 `/api/v1/internal/member/points/reservations`，方法未显式指定 consumes。`PointsReserveConsumerTest` 手写 `template.body(mapper.writeValueAsString(body))`，绕过 Spring 消息转换器，成功用例只校验请求次数、方法、地址和 JSON 内容。`PointsReserveProviderTest` 自行给样本设置 application/json。因此即使客户端漏发或错发 Content-Type，双端样本仍可能通过。此处仅确认覆盖缺口，无法据此认定线上故障。

建议仅改 `PointsReserveConsumerTest`。参照 `PointsReleaseConsumerTest`，将项目 JsonMapper 对应的 JacksonJsonHttpMessageConverter 放在转换器列表首位，成功和积分不足共用 SpringEncoder。在成功用例的假传输捕获点检查最终请求，忽略头名大小写汇总所有 Content-Type 值，要求恰好一个。解析后严格匹配 application/json，允许 charset 等参数。保留原断言、解码逻辑和样本。

本次仅做静态审查。步骤 C 应验证编码后改为 text/plain 会触发新增断言，恢复后双端全类离线通过且无跳过。
