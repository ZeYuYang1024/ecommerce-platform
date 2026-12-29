# 积分预占成功响应的扩展兼容性

对照本地与 `origin/master`（`319729f`，已含 `dc5ef9f`），两者对 `points-reserve-v1.json` 的用途不同。本地用它保存成功响应，远端用它保存请求，成功响应另存为 `points-reserve-success-v1.json`。沿用远端两份样本及现有测试。

远端会员端 `PointsReserveProviderTest` 用 MockMvc 比对完整成功响应。订单端 `PointsReserveConsumerTest` 用 Feign 验证请求，另用公共 `JacksonConfig` 的 `JsonMapper` 按 `MemberClient.reservePoints` 的泛型返回类型读取成功样本。原样本没有未知字段，无法检验订单端能否接受响应扩展。

仅在订单端测试中读取远端成功样本，在内存中追加顶层 `traceId` 和 `data.remainingPoints`。按相同泛型反序列化后，断言 `code`、`message` 及 `data` 中的 `reservationNo`、`reservedPoints`、`status` 与原样本一致。保留原有整数类型断言，不改样本或运行时配置。

该检查只覆盖新增字段时的响应体解码，不覆盖字段删除、改名、类型变化或线上 Feign 解码链路。
