# 托管取消后的物流占用释放重试

基线 `0a6382a`。测试调用真实 `ManagedOutboundService.processPending()`，通过 TransactionTemplate 执行回调，模拟事务管理器、Mapper 和远程客户端。按更新语句中每个 SET 列对应的参数取值，区分显式清空与未写入。

- 仓库按物流 ID 取消成功时，物流状态为 `CANCELLED`，出库状态为 `RELEASING_CLAIM`。返回 false 时出库状态回到 `CREATED`，记录“仓库已出库，无法取消”，不改物流状态。两种情况当轮均不释放。
- 订单端返回 409 或抛出异常时，保留释放阶段及对应错误。重试时间须落在调用前后时间各加 30 秒的闭区间内。
- 模拟候选行加锁后显示尚未到期，确认无远程调用和写入。将锁定行的重试时间调至过去，无需 sleep。到期后仅按订单 ID 和物流单号释放，成功后出库状态才变为 `CANCELLED`，清空错误和重试时间。

## 离线复现

在仓库根目录运行。三轮均在临时副本中执行。

```bash
d=$(mktemp -d)
git archive HEAD | tar -x -C "$d"
cp --parents ecommerce-logistics/src/test/java/com/ecommerce/logistics/service/ManagedOutboundServiceTest.java "$d"
(
  cd "$d" || exit 1
  p=ecommerce-logistics/src/main/java/com/ecommerce/logistics/service/ManagedOutboundService.java
  test_release() {
    mvn -o -B -ntp -pl ecommerce-logistics -am -Dtest=ManagedOutboundServiceTest -Dsurefire.failIfNoSpecifiedTests=false test
  }
  test_release || exit 1
  cp "$p" original || exit 1
  sed -i 's/cancelled ? ManagedOutboundState.RELEASING_CLAIM/cancelled ? ManagedOutboundState.CANCELLED/' "$p"
  test_release || echo "变异退出码 $?，核对失败断言"
  cp original "$p" && test_release
)
```

首轮与还原复测均退出 0，4 项通过，无跳过。变异退出 1，4 项中仅 `acceptedCancellationLeavesClaimPending` 失败，实际 `outbound_state=CANCELLED`，预期 `RELEASING_CLAIM`。还原后用 cmp 确认服务文件与工作树一致。

范围限于本地轮询逻辑和更新参数。未验证真实 SQL 筛选、数据库落库、并发锁、事务回滚、定时调度或跨服务调用。未连接生产环境。
