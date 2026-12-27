# Phase 0/1 共用协议与网关边界

基线 8a66990。Java 21 引用 `com.ecommerce.common.checkout.CheckoutV2.*` 的嵌套 record 和枚举，静态方法及路径常量在 CheckoutV2。沿用 Result<T>，JSON camelCase，枚举大写字符串，Instant 用 UTC ISO-8601，金额元两位且禁止舍入。旧事件及客户端协议未改，未开启灰度。

## 内网 HTTP

统一前缀 `/internal/checkout/v2`，用服务发现直连，禁止公网转发。下表定义后续各模块实现的接口。O、M、C、P 分别为订单、会员、券、支付。

|调用|方法与相对路径|请求 → Result.data|
|---|---|---|
|O → C|POST /coupons/quote|QuoteRequest → Quote|
|O → M/C|POST /branches/{key}/prepare|Prepare → Receipt|
|O 撤销任务 → M/C|POST /branches/{key}/abort|Abort → Receipt|
|O → M/C|GET /branches/{key}|无体 → Receipt|
|M/C/P → O|GET /sources/{orderNo}|无体 → Source|
|M/C → O|GET /outcomes/{orderNo}|无体 → Outcome|
|O → M/C|POST /outcomes/{orderNo}|Outcome → Ack|
|O/M → P|GET /refunds?orderNo=…&cursor=…&limit=…|无体 → RefundPage|
|O → M/C|POST /legacy/seal|LegacyCommand → LegacyCommand，持久封口提交后回显|

每条调用链在受保护网络使用 TLS，按调用方、目标和操作独立注入随机密钥，禁止明文入库、日志或仓库。服务端按操作选取允许的调用方密钥，要求唯一 X-Checkout-Token，调用 authorized(expected,supplied)，配置缺失、重复头或不匹配返回 403。密钥用至少 32 随机字节的 base64url。不得信任用户 JWT 或外部服务名。网关拒绝携此头的请求，未添加内部路由。各服务仍须接入认证和网络访问控制。

仅 HTTP 2xx 且 code=200、data 完整并核对身份后推进。路径变量逐字节比对正文，服务端限制资产种类。冲突 409 隔离，缺失 404 仅表示未见。空体、超时、未知码、反序列化失败或不一致按未知重读主库，禁止据此释放或回退旧协议。业务拒绝仅接受预先约定的稳定码。v2 RPC 在本地事务外，写端提交后应答。

## 字段与校验

- QuoteRequest(userId,userCouponId,originalTotal,merchantSubtotals) 的商家键按 Long 升序，可缺无商家的行。Quote(request,templateId,ruleHash,discount,validUntil) 回显原请求。券按 CouponRule.ruleHash() 固化模板、商家、类型、门槛、优惠额、比例、起止和状态，锁内复算。数据库时间按统一时区转换。订单另取不晚于券截止的本地期限，纯券零元最小 ABORT。
- Prepare(identity,points,coupon) 二选一传 Points(scene,points) 或 Quote。用 identify(intentId,orderNo,userId,points,coupon) 生成 Identity(protocol=2,branchKey,intentId,orderNo,userId,asset,resourceId,payloadHash)。键为 v2:{intentId}:POINTS 或 COUPON，资源为用户号或用户券号十进制串。构造时重算。hash 对 canonical 字节做 SHA-256 小写 hex，每字段 UTF-8 字节长度十进制加冒号再接内容，null 为 -1:。字段顺序见 identify。订单完整快照另按设计 §2 固定字段序和行序保存规范字节，禁止用分支摘要替代。
- Abort(identity,decisionVersion) 仅已提交 ABORT 可发。Receipt(identity,state,code,receiptNo,templateId,discount,usedAt,decisionVersion) 的 receiptNo 为预订号、核销或封口凭据。核对 code 后用 confirms 或 seals。REJECTED 不等于封口，空撤也要永久墓碑。
- Source(orderNo,userId,origin,phase,generation,intentId,decision,decisionVersion,assetHashes,userCouponId,points) 从专池普通主库读。generation 为旧写代号。旧 RPC 增带 LegacyCommand(orderNo,userId,generation,asset,resourceId,payloadHash)，摘要用 hash 按 legacy-v1、单号、用户号、代号、资产、资源、积分数或券号顺序计算。参与者按真实参数重算并 matchesLegacy，写要求 LEGACY_READY，封口要求 FAILED，本地锁按单号和代号串行。未知来源拒写。
- Outcome(orderNo,intentId,userId,revision,target,acceptedPaid,cancelledOnce,releaseCoupon,userCouponId,points,paidAmount,refundOrigin,refundTotal,fullSuccess,refundNos) 为 COMMIT 后完整目标，paidAmount 是原应实付，未退款传空集合及零额。历史取消且有券必须放券。Ack(orderNo,intentId,userId,asset,revision,receiptNo) 在实际落账后返回，confirms 仅确认发送版，各端独立推进。无积分也通知会员。
- RefundPage(items,nextCursor) 可按单或全扫，首次省游标，默认 100 条，末页游标 null。RefundEvidence 含 paymentNo、refundNo、orderNo、userId、paidAmount、refundAmount、cumulativeRefundAmount、refundType、refundStatus、occurredAt、associations、originalMessage 原 JSON 串。仅 SUCCESS。Association(requestKey,afterSaleId,manualRefundKey,refundAttempt,origin) 支持多关联。先用 matches 逐笔验请求，再按成功号去重并用 reconciles 比对完整集合、累计和 FULL。失败留本地，不占成功键。零实付也必须有真实全退号。

## tests

|命令|退出码|证据|
|---|---|---|
|mvn -pl ecommerce-common,ecommerce-gateway -am test（基线）|0|common 128 项跳过 11，gateway 36 项通过|
|mvn -pl ecommerce-common,ecommerce-gateway -am test（初次改后）|1|网关 HttpHeaders.containsKey 编译失败，改用 containsHeader|
|mvn -o -pl ecommerce-common,ecommerce-gateway -am test|0|common 132 项跳过 11，gateway 39 项通过，零失败。覆盖 JSON 往返、摘要、错代回执、取消及零元退款、认证、真实 YAML 路由匹配和模拟过滤链|

未配置隔离 MySQL，跳过的是既有 Outbox 集成测试。未连共享服务，未运行真实跨服务、网络隔离、数据库锁及故障演练。此提交仅提供共用类型、验证函数与网关防线，控制器、客户端、幂等、密钥接入及真实验收由后续模块完成。
