# 管理端会员档案读服务审查

**结论：可按 B、C 推进。** 本地 HEAD `7fec00d` 与 origin/master `b616cd6` 的管理端控制器、对应测试及会员列表页一致。member 模块差异涉及买家读服务及测试，管理端可独立构造注入 `AdminMemberProfileQueryService`，无需依赖买家实现或改动积分、等级写入。

## 调用与契约

- `ecommerce-admin/src/views/member/profiles.vue` 调用 GET `/api/v1/admin/member/profiles`，传 page、size 和可选 levelCode，消费 records、total。保留默认 1/20、分页元数据、原记录顺序、成长与积分字段及全部等级权益。非空等级码仅命中时过滤，未知码不过滤，keyword 继续忽略。
- 仓内未发现直接调用详情的前端代码。GET `/api/v1/admin/member/profiles/{userId}` 按 userId 查档案，缺失由控制器返回 `Result.fail(404, "会员档案不存在")`。详情只查当前等级，不填下一门槛。

## 缓存可行性与验证

列表方法内用 levelId 映射到非空结果对象，允许当前等级或下一门槛为空，避免 `computeIfAbsent` 对 null 重查。每行独立生成 VO。保留 selectById 和 `sort_order > 当前值 ORDER BY sort_order ASC LIMIT 1`。除筛选与分页外，每个不同 ID 查当前等级一次，命中才查下一级一次。并发改级时同页同 ID 沿用首次结果，下一次调用重新读取，无需跨请求失效机制。

`MemberAdminControllerTest` 用 @InjectMocks 直接测列表和详情权益，需同步调整注入并把映射断言移入服务测试。`member-filters.spec.ts` 拦截请求，无法验证后端绑定。补测重复等级、缺失等级和最高级的查询次数、连续调用刷新、筛选条件及分页，并用 MockMvc 验证默认与显式参数、详情业务 404 和成功响应。服务测试另断言详情不查下一级。
