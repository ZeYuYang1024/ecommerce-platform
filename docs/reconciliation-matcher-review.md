# 对账匹配规则提取审查（设计 A）

**结论：可进入实现。** 7fec00df 是 origin/master（1c7a80e3）的祖先。逐行比较 ReconciliationServiceImpl.java 的 122–194 行与新版 132–204 行，唯一调用、计数与明细处理、Match 和 compare 完全一致。

**合并位置。** 在 payment 的 service.impl 包新增无状态 final ReconciliationMatcher，使用包级静态 compare 和嵌套 record Match。服务仅替换调用并移除旧定义，保留事务、查询、五分钟阈值计算和汇总，NOT_REQUIRED 仍不计差异。合入新版时保留窗口订单校验、补查批次归属校验及商户范围处理，避免整文件覆盖。

**测试缺口。** 既有服务测试覆盖金额差异、单边记录、未收款和取消后全退，新版另测商户范围失败与分页。补同包行为测试，断言八种状态及原因，尤其是孤立退款、未成功支付却有退款、订单金额差异优先于退款异常、部分退与全退、超退。固定 graceStart，在状态不一致时分别只让 paidAt、updatedAt、退款 createdAt 等于阈值或晚 1 纳秒，预期分别为 STATUS_MISMATCH 和 PROCESSING。

**验收与回退。** 实现后在当前基线及 origin/master 预合并树离线运行新旧对账测试。若结果偏离，逆序撤销本轮提交，保留上游校验。本次仅做静态审查。
