# 领券额度审查

对比 7fec00df 与 eaf8d0d7，CouponServiceImpl 的 claim、lockTemplate 和 issuedCount 方法一致。两版 ecommerce-coupon/src/test 中检索 claim 均只命中 CouponControllerTest:71 的可领列表测试名，未见直接调用 claim。use 更新零行后的重查也未覆盖领券扣减失败后禁止发券的分支。

## 建议断言

调用真实 claim，仅模拟 Mapper。模板启用且在有效期内，总量设为 10，个人上限设为 2。按查询条件和绑定值区分两次 selectCount，模板累计只按模板 ID，个人累计还须匹配用户 ID。两个 ID 取不同值，避免仅按调用顺序返回计数而漏掉条件错误。

| 已发 / 余量 / 个人已领 | 预期结果 | 模板更新 / 用户券插入次数 |
| --- | --- | --- |
| 10 / 1 / 未查询 | COUPON_EXHAUSTED（70010002） | 0 / 0 |
| 9 / 0 / 未查询 | COUPON_EXHAUSTED（70010002） | 0 / 0 |
| 9 / 1 / 2 | USER_LIMIT_REACHED（70010003） | 0 / 0 |
| 9 / 1 / 1，更新返回 0 | COUPON_EXHAUSTED（70010002） | 1 / 0 |
| 9 / 1 / 1，更新返回 1 | 先扣减再插入，核对用户 ID、模板 ID 和未使用状态 0 | 1 / 1 |

失败时核对 BusinessException 的业务码。更新时可检查条件包含目标模板 ID、余量大于零及余量减一表达式。模拟 Mapper 只能验证服务行为，无法证明数据库行锁、事务回滚或并发下的额度安全。
