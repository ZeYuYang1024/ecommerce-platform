# 会员旧版积分封存复核

对比本地 `7fec00df` 与远端基线 `25327aa5`，会员 checkout 生产目录及公共 `CheckoutV2` 内容一致。两端会员测试均未覆盖 `POST /internal/checkout/v2/legacy/seal`。现有 `seals(abort)` 检查分支回执，配置 seal 令牌也未发起封存请求。

## 可构造场景与断言

用 standalone MockMvc 调真实 `CheckoutDriver`，从当前请求读取 `X-Checkout-Token`。各用途使用互异的 32 位虚构字母串。基准来源为 LEGACY、FAILED、代次 g1、用户 42、积分 10，资源 ID 为字符串 42。命令和来源 POINTS 摘要均按七个字段 `legacy-v1, O1, 42, g1, POINTS, 42, 10` 独立计算。每字段拼接 UTF-8 字节数、冒号、原字节，再对整体取 SHA-256 小写十六进制。

| 变体 | 预期 |
| --- | --- |
| 单个 order-member-seal 令牌 | HTTP 200，code 为 200，data 完整回显命令。先用 member-order-source 令牌查 O1，再调用一次 `ledger.legacy(c, null)`，两者各一次且无额外交互 |
| 有效请求体，缺头、重复两个正确值、误用 order-member-legacy 各一例 | 403，订单和账本等下游均无交互 |
| 仅来源阶段改为 LEGACY_READY，或仅来源代次改为 g2，分两例 | 409，准确查源一次，账本无交互 |
| 仅来源积分改为 11，保留两处按 10 计算的摘要 | 409，准确查源一次，账本无交互 |

## 防止误通过

冲突用例必须让查源返回成功且订单号匹配，避免错误桩返回 null 提前触发 409。积分反例先断言 `s.matchesLegacy(c, FAILED)` 为真，该方法只要求积分为正且摘要相符。若同步更新来源摘要或将积分置零，就无法验证独立复算。临时仅删除 `command(...).equals(c)` 后，此例应变为 200 并触发账本调用，恢复后再验证 409。以上为静态复核，模拟账本仅验证调用边界。
