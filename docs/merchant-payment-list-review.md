# 商家支付列表归属失败保护复核

**结论：可行。** 静态比对 7fec00d 与 117c4fa（相差 184 个提交），PaymentServiceImpl、对应测试、订单归属查询及公共 Result 均一致。仅需在 loadMerchantOrderNos 校验响应非空、业务码为 200 且 data 非空，沿用 listByMerchant 的空列表短路。无需改接口或数据库。

- **风险**　当前仅判 data。Result.fail 可通过 setData 携带订单号，支付端会直接用这些号码查询，若含其他商家订单就可能泄露支付记录。现有 Feign 降级返回成功空列表，不能覆盖此情形。保留订单调用异常时返回空页的行为，勿扩大捕获范围到支付查询。调用方仍无法区分归属服务故障与无订单。
- **订单边界**　OrderInternalController 将 merchantOrderNumbers 的结果包装为成功。entirelyOwned 要求明细非空且每项均属于该商家，已记录归属的按商家 ID，旧明细按商家 SPU 集合，混商订单排除。支付端仍信任成功响应，无法纠正 200 中的错误归属。退款 requireMerchantOrder 已校验成功码并在校验失败时抛错，保持原语义。
- **测试缺口**　shouldListPaymentsByMerchant 仅验证成功返回，任意查询条件都能命中 Mock。先用非 200 携带订单号做负控，确认旧版触发 selectPage。补齐空响应、200 空数据、空列表及订单客户端异常，五种情况均用非首页和自定义页大小断言分页保留、总数为零、记录为空且支付 Mapper 无交互。成功用例捕获查询条件，核对订单号 IN、可选状态、创建时间倒序及分页。修复后离线运行 PaymentServiceImplTest 全类。
