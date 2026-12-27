import { test } from 'node:test';
import assert from 'node:assert/strict';
import { memoryDetail, paymentSummary, readMemoryPage, readPaymentHistory } from '../src/features/account/activity.js';

const memory = { id: 3, dish: '김치찌개', change: '고추장 1큰술 추가', cookedOn: '2026-12-20', cookedServings: 2, preferred: true };
const order = { paymentId: 'p-1', monthly: false, amount: 4900, plusDays: 30, status: 'PAID',
  orderedAt: '2026-12-01T10:00:00', paidAt: '2026-12-01T10:01:00', cancelledAt: null,
  plusStartsAt: '2026-12-01T10:01:00', plusEndsAt: '2026-12-31T10:01:00' };

test('memory page keeps the cursor and explains how each memory is used', () => {
  assert.deepEqual(readMemoryPage({ items: [memory], nextBefore: 3 }), { items: [memory], nextBefore: 3 });
  assert.equal(readMemoryPage({ items: [] }).nextBefore, null);
  assert.equal(memoryDetail(memory), '2026-12-20에 만듦 · 2인분 · 다음에도 적용');
  assert.equal(memoryDetail({ ...memory, cookedOn: null, cookedServings: null }), '다음에도 적용');
  assert.equal(memoryDetail({ ...memory, cookedServings: null, preferred: false }), '2026-12-20에 만듦');
});

test('an unreadable memory response is a failure, not an empty list', () => {
  for (const data of [null, '', {}, { items: null }, { items: [null] }, { items: [{ ...memory, id: '3' }] },
    { items: [{ ...memory, change: ' ' }] }, { items: [{ ...memory, preferred: undefined }] }, { items: [], nextBefore: 'x' }]) {
    assert.equal(readMemoryPage(data), null);
  }
  assert.ok(readMemoryPage({ items: [{ ...memory, dish: null }] }));
});

test('payment rows show the period only while the order is paid', () => {
  assert.deepEqual(paymentSummary(order), { title: 'PLUS 30일 이용권', amount: '4,900원', status: '결제 완료',
    detail: '주문 2026-12-01 · 이용 2026-12-01 ~ 2026-12-31' });
  assert.equal(paymentSummary({ ...order, status: 'CANCELLED', cancelledAt: '2026-12-02T00:00:00' }).detail,
    '주문 2026-12-01 · 취소 2026-12-02');
  const pending = paymentSummary({ ...order, monthly: true, status: 'PENDING', paidAt: null, plusStartsAt: null, plusEndsAt: null });
  assert.equal(pending.status, '결제 확인 안 됨');
  assert.equal(pending.title, 'PLUS 월 구독');
});

test('an unknown payment status or amount is not shown as a guess', () => {
  for (const change of [{ status: 'REFUNDING' }, { status: 'toString' }, { amount: '4900' }, { amount: -1 },
    { orderedAt: null }, { paymentId: '' }, { paidAt: 1 }]) {
    assert.equal(readPaymentHistory({ orders: [{ ...order, ...change }], truncated: false }), null);
  }
  assert.equal(readPaymentHistory({ orders: [] }), null);
  assert.deepEqual(readPaymentHistory({ orders: [order], truncated: true }), { orders: [order], truncated: true });
});
