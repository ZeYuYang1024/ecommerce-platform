# 修订 D 复核

建议采纳。订单侧 `CheckoutErrors` 不接管 `BusinessException`。公共模块通过 `AutoConfiguration.imports` 注册的 `GlobalExceptionHandler.handleBusinessException` 调用 `Result.fail(e.getErrorCode())`，原样复制业务码和消息。预占返回 `Result.ok(null)` 时，现有 `remoteBusinessException` 会保留 `200 / success`，导致响应体误报成功。

仅在 `reservePointsIfNeeded` 已判失败的分支将业务码 200 的响应按 null 处理，沿用 `40010007 / points reservation failed`。非 200 保留远端码和消息，消息为 null 时沿用默认文案。共享方法还用于验券、用券和商品不可用处理，均保持原状。验券的 200 畸形体有类似风险，另行跟踪。

建议从真实 `place` 捕获异常，交给上述处理器，断言响应体的 code 和 message。用 200 空 data 证明旧版失败、修复后通过，再核对 null、积分或预占号异常、非 200 和正常成功路径。
