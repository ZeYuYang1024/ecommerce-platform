# Phase 4 Web 与小程序结算

## 开关和恢复

Web 仅在 Nuxt 公共配置 NUXT_PUBLIC_CHECKOUT_V2_ENABLED=true 时启用新签发，小程序构建时设置 VITE_CHECKOUT_V2_ENABLED=true。默认均关闭。历史待办继续走旧路径，已保存的 v2 待办在关闭开关后仍按原协议恢复。没有修改秒杀、生产配置或服务端。

Web 旧记录沿用 sessionStorage，新记录放在 localStorage 的 v2: 加原买家键。小程序沿用按买家隔离的 uni 同步存储。两端先保存原载荷、购物车快照和 issueNonce，签发后写入 issuedId 和 id，再向 /orders 提交带 clientRequestId 的原请求。协议请求都带 X-Checkout-Version: 2。签发响应丢失后重进页面，同 nonce 重签，查询动作不会自行提交订单。

REGISTERED 允许原请求重试或显式关闭。关闭丢响应、冲突、缺单、无效回执和网络未知均保留记录，可手动查询。OPEN 每 3 秒查询一次，离开页面停止，查询失败保留手动入口。仅匹配的 ABORT 带原因码才释放待办，用户再点击提交才发起新授权。COMMIT 需按键查回原订单，核对订单号、状态后复用原金额核对与购物车快照清理。清车失败恢复不重下单。

## tests

在各自客户端目录执行。Node 26.15.1。Web 使用已有依赖，首次未装依赖时 Node 测试未启动。Playwright 预期的 Chromium 1228 缺失，在项目 node_modules/.browsers 下将 chromium_headless_shell-1228 映射到本机 chromium_headless_shell-1260。一次重启遇到 Nuxt 开发锁，等待退出后重跑。设置 PLAYWRIGHT_BROWSERS_PATH=$PWD/node_modules/.browsers、DEMO_PORT_OFFSET=21173、DEV_GATEWAY_URL=http://127.0.0.1:1、NUXT_TELEMETRY_DISABLED=1。首次混跑遇到依赖真实网关的注册用例，主动中断后筛选离线测试。

|目录|命令|退出码|结果|
|---|---|---|---|
|Web|node --test tests/*.mjs|0|基线 1，通过 4。含错键、缺单、错误状态、关闭丢响应、写存储失败和会话失效|
|小程序|node --test tests/*.mjs|0|基线 414 通过，改后 416 通过，均有 8 项原有跳过。新增页面模拟覆盖关开关后恢复、40010020、关闭与受理竞争、轮询、关闭响应丢失及重新确认换键|
|Web|npx --no-install playwright test checkout.spec.ts checkout-integrity.spec.ts --grep-invert '真实网关&#124;@live' --fully-parallel --workers=5|0|默认关闭，76 项通过|
|Web|NUXT_PUBLIC_CHECKOUT_V2_ENABLED=true npx --no-install playwright test checkout-v2.spec.ts|0|1 项通过。模拟签发断网并刷新，同 nonce 和原载荷重放，关闭后换键，POST 回包前断网，OPEN 零清车，COMMIT 后一次清车进入支付|
|Web|npm run build|0|Nuxt 生产构建成功，未部署|
|Web|node 调用 vue/compiler-sfc 的 parse、compileScript、compileTemplate 编译 ../ecommerce-miniprogram/pages/checkout/index.vue|0|Vue 脚本和模板无编译错误|

## 验证边界

仅执行本地离线客户端验证。未接共享服务、真实网关、数据库或消息系统，未进行微信开发者工具构建及真机测试。V17/V24 的真实鉴权、网络时序、跨设备恢复、服务端唯一登记和关闭竞争仍需隔离联调。客户端恢复依赖原设备保留买家存储，清除站点数据或卸载后无法从本地找回键。待办含收件信息，沿用客户端存储保护，Web v2 跨会话保留到终态处理完成。没有跨标签页原子锁或跨设备待办发现接口，不能保证不同 nonce 的并发授权只建一单。此报告不作为灰度放行依据。
