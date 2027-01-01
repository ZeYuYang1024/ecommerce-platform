# 支付域商家订单范围审查

基线 `7fec00df`。三个 `loadMerchantOrderNos` 都直接采用 `OrderClient.listOrderNosByMerchant` 的数据，未检查业务码。`Result` 的 code 和 data 可独立设置。若非 200 响应携带其他商家的有效订单号，四个入口可能据此查询或展示其数据。该响应是假设场景，未证实线上发生。

## 四个入口与空范围

下表行号对应基线的支付服务实现。三个列表遇到空范围均保留请求页码和页大小，返回总数为 0 的空页。

| 入口（入口行 / 加载方法行） | 有范围时 | 空范围时 |
| --- | --- | --- |
| PaymentServiceImpl.listByMerchant（381 / 497） | 按订单号和可选状态分页 | 不调用 paymentMapper.selectPage |
| SettlementServiceImpl.listByMerchant（150 / 221） | 按订单号查支付与退款，按日汇总 | 不调用 paymentMapper、refundMapper 的 selectList |
| ReconciliationServiceImpl.listByMerchant（227 / 300） | 订单号用 HashSet 去重，按批次过滤明细，剔除无匹配批次后分页 | 不查批次列表或明细 |
| ReconciliationServiceImpl.getReconciliationDetailByMerchant（249 / 300） | 先 selectById 查批次，存在才加载范围，仅展示匹配明细 | 允许先查批次，不查明细，返回 null，控制器抛出 RECONCILIATION_NOT_FOUND |

当前 data 为 null、空列表或调用异常均得到空范围。响应为 null 时靠捕获空指针异常兜底。建议在 impl 包内统一显式判断，仅响应非 null、业务码为 200 且 data 非 null 时采用列表，其他情况及异常均返回空列表。保留对账去重、分页、详情不可见语义和构造注入。上游故障仍可能表现为无记录，成功响应中的归属准确性仍依赖订单服务。退款另走整单归属校验，本轮不变更退款、API 或数据库。

## 测试缺口

三个对应的 ServiceImplTest 中，范围调用的五处桩均返回成功且有订单号。控制器已有详情不可见测试，未验证服务如何拒绝错误响应。

四个入口均应构造非 200 且携带可命中记录的订单号，对账详情预置存在的批次。按表断言返回值与禁止的 Mapper 调用，避免空桩结果掩盖越权查询。先在基线确认失败，再验证修复后通过。另覆盖 null 响应、null 数据、空列表、调用异常和正常结果，正常对账用重复订单号及其他商家明细核对去重与隔离。
