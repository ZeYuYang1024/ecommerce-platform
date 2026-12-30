# 会员资料查询下沉审查

**设计通过，可实施。** HEAD `7fec00d` 与本地 `origin/master` `1026952` 的 `ecommerce-member/src/main` 一致。两版均由 Web 与小程序的 `pages/user/index.vue` 调用，未发现 Java 直接构造控制器。Web 的 `tests/user-member.spec.ts` 拦截响应，未见后端接口专测。

保留 `GET /api/v1/member/profile`、必填 Long 请求头 `X-User-Id` 和 `Result.ok`。控制器将身份传给 `MemberProfileQueryService`，移走两个 Mapper 和 LevelService，其他路由不动。服务以该身份执行 `user_id = ?` 的 selectOne 并回填用户 ID，禁止查询参数覆盖。沿用上游身份信任边界，仅查询，不补写资料。

缺资料时五项数值归零。已有资料按 levelId 查级别，查不到只回退等级，保留原数值及空值。两种回退均调用 getDefaultLevel，缺 REGULAR 时透传 LEVEL_NOT_FOUND。完整映射等级字段，按最终等级查 `sort_order > ? ORDER BY sort_order ASC LIMIT 1`，返回下级成长阈值，最高级返回 null。

建议用 MockMvc 串真实查询服务和模拟 Mapper，覆盖上述分支、正常映射、缺头及两个用户交替请求并携带冲突 userId。捕获查询条件与绑定值，避免仅凭响应 ID 判断隔离。运行会员模块测试，再在临时副本移除用户条件，确认隔离测试失败并还原复测。
