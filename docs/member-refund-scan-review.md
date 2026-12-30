# 会员退款扫描独立审查

**结论：同意补充专项回归，需修正覆盖描述。** 本地 `7fec00df` 与本地记录的 `origin/master 7d14c34f` 的会员 CheckoutDriver、MemberLedgerTest 和相关迁移一致。两版 MemberLedgerTest 第 175、204 行均调用 `reconcile()`，先扫退款再扫订单，已有单条 miss 补偿路径。远端另有 CheckoutPaymentsContractTest。现缺直接观察退款入队和分页状态的测试，宜单独调用 `scanRefunds()`，避免订单扫描消费证据。此项不代表 03 灰度或 08 全部契约验收通过。

## 断言与风险

- Mock CheckoutPayments，验证 `refunds(null, 原游标, 100, 测试令牌)`，令牌来自 `checkout.v2.tokens.member-payment-refund`。checkout_refund 以 refund_no 为主键，evidence 必填 JSON，按退款号全局排除 applied=1。member_order_finance 按订单排除 fully_refunded=1 且 applied_revision=0。混页保留未应用、非全退零版本、全退正版本及无财务行。
- checkout_wakeup 只有自增主键和订单普通索引。按订单、OrderRefundedMessage 和 payload.refundNo 判断重复，覆盖同单不同退款、已有同键及异事件，核对原消息 JSON 内容，勿比较序列化格式。NOT EXISTS 无并发唯一保证。
- checkout_scan 已预置 refund 行。由非零 scanned 起测，按整页条数累加，位置取 nextCursor，空页返回 null 时回绕。自动提交下让第二次有效写入失败，断言首条保留、位置和计数不动，解除故障重试后无重且仅计一次。取页期间另写新位置和计数，验证旧位置的 `<=>` 条件更新不覆盖两者。CAS 不撤销已入队消息，也无法识别游标绕回原值。

## 建议复跑（未执行）

在仓库根目录用 Bash，假定新增类沿用 MEMBER_DOCKER_PORT 门控及本机 root 空密码。仅在专属临时实例导入会员表，截取跨库迁移中的财务表建表和加列语句。无需启动 MQ 或调度器。

```bash
(
set -euo pipefail
cid=$(docker run --rm -d -p 127.0.0.1::3306 -e MYSQL_ALLOW_EMPTY_PASSWORD=yes mysql:8.4 --skip-log-bin)
trap 'docker rm -f "$cid" >/dev/null' EXIT
for i in {1..90}; do
  docker exec "$cid" mysql -h127.0.0.1 -uroot -e 'SELECT 1' 2>/dev/null && break
  sleep 1
done
(
  cd docs/sql/migrations
  cat 2026-06-01-member-init.sql 2026-06-02-member-phase2a-init.sql
  sed -n '35,38p' 2026-11-28-commerce-consistency.sql
  sed -n '45,52p' 2026-11-28-fulfillment-refund-integrity.sql
  cat 2026-12-27-checkout-member.sql
) | docker exec -i "$cid" mysql -uroot
port=$(docker port "$cid" 3306/tcp)
MEMBER_DOCKER_PORT="${port##*:}" mvn -pl ecommerce-member -am -Dtest=MemberRefundScanTest -Dsurefire.failIfNoSpecifiedTests=false test
)
```

核对会员模块 Surefire 报告中该类执行数大于零且无跳过，防止门控或类名不匹配导致假通过。
