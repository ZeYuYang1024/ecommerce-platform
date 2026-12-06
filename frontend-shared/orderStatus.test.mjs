import test from 'node:test'
import assert from 'node:assert/strict'

import { formatOrderStatus } from './orderStatus.mjs'

test('formatOrderStatus localizes numeric and string order codes', () => {
  const cases = [
    [0, 'PENDING', '待支付'],
    [1, 'PAID', '已支付'],
    [2, 'SHIPPED', '已发货'],
    [3, 'COMPLETED', '已完成'],
    [4, 'CANCELLED', '已取消'],
    [5, 'REFUNDED', '已退款'],
  ]

  for (const [code, statusText, label] of cases) {
    assert.equal(formatOrderStatus(code, statusText), label)
    assert.equal(formatOrderStatus(String(code), statusText), label)
  }
  assert.equal(formatOrderStatus(' 2 '), '已发货')
})

test('formatOrderStatus uses readable API text for unknown codes', () => {
  assert.equal(formatOrderStatus(6, ' 部分退款 '), '部分退款')
  assert.equal(formatOrderStatus('6', 'Partially refunded'), 'Partially refunded')
  assert.equal(formatOrderStatus(undefined, '状态待确认'), '状态待确认')
})

test('formatOrderStatus uses a generic label for missing or invalid data', () => {
  for (const status of [undefined, null, '', ' ', false, [], [0], 'constructor', -1, 6]) {
    assert.equal(formatOrderStatus(status), '未知状态')
  }

  for (const statusText of [null, '', ' ', 'UNKNOWN', ' unknown ', 6]) {
    assert.equal(formatOrderStatus(6, statusText), '未知状态')
  }
})
