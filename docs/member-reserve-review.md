# 积分预占成功响应的业务码类型复核

在 `ddcfdbb` 基线上，仅将 `points-reserve-success-v1.json` 的 `code` 从整数 `200` 改成字符串 `"200"`，保留请求样本 `points-reserve-v1.json`。离线运行以下命令，两个用例均通过。恢复后成功样本的 SHA-256 与修改前一致。

```sh
mvn -o -B -ntp -pl ecommerce-order -am -Dtest=PointsReserveConsumerTest -Dsurefire.failIfNoSpecifiedTests=false test
```

订单测试按 `MemberClient.reservePoints` 的泛型返回类型解码。Jackson 将字符串转为 `Result.code` 的 `int` 值，测试和 `OrderCheckoutImpl` 的业务码判断都只能看到转换后的 200。

会员端 `MemberInternalController.reserve` 通过 `Result.ok` 返回成功响应。`PointsReserveProviderTest` 的 `asInt()` 也接受数字字符串。整树比较能发现单侧类型变化，但实际响应与样本同时改为字符串时，两棵树仍然相等。

建议沿用 `reservedPoints` 的检查方式，在会员实际响应和订单成功样本上分别断言 `/code` 的 `isIntegralNumber()` 为真，并保留现有值断言和整树比较。
