# 积分释放请求编码复核

审查基线为 `27e8370`。静态复核确认存在测试缺口，建议仅修改 `PointsReleaseConsumerTest`。现有证据无法判定生产请求的媒体类型有误。

## 覆盖缺口

`PointsReleaseConsumerTest.java:30` 手写 JSON 请求体，绕过 Spring 消息转换器。第 42–47 行检查请求次数、POST、完整 URL 和样本 JSON 树，未检查 Content-Type。会员端 `MemberInternalController.java:44–49` 通过 `@RequestBody` 绑定请求，媒体类型错误可能导致绑定失败。`PointsReleaseProviderTest.java:41–43` 自行指定了 JSON，无法验证订单端实际发出的请求头。

## 建议与验收

参考同模块 `CouponVerifyConsumerTest.java:47–48,71–85`，使用项目 `JsonMapper` 配置 Jackson 消息转换器，接入 `SpringEncoder`。保留本地假传输和原断言，检查捕获的请求只有一个 Content-Type 值，解析后为 `application/json`，允许 charset 参数。无需改动生产代码或契约样本。

实现后离线运行积分释放双端测试。保持请求体不变，临时将请求头改为 `text/plain`，确认新增断言失败，再还原复测。本次仅做静态复核。
