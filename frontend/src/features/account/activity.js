// 계정 화면의 조리 기억·결제 내역 응답을 확인하고 화면 문구로 바꿉니다. 형식이 다르면 null을 돌려 "없음"으로 보이지 않게 합니다.

const DATE = /^\d{4}-\d{2}-\d{2}/;
const isDate = value => typeof value === 'string' && DATE.test(value);
const day = value => value.slice(0, 10);
const optional = (value, check) => value == null || check(value);

export function readMemoryPage(data) {
  if (!data || !Array.isArray(data.items) || !optional(data.nextBefore, Number.isSafeInteger)) return null;
  const valid = data.items.every(item => Number.isSafeInteger(item?.id)
    && typeof item.change === 'string' && item.change.trim() !== ''
    && optional(item.dish, value => typeof value === 'string')
    && optional(item.cookedOn, isDate)
    && optional(item.cookedServings, Number.isSafeInteger)
    && typeof item.preferred === 'boolean');
  return valid ? { items: data.items, nextBefore: data.nextBefore ?? null } : null;
}

// 저장한 기억이 무엇에 쓰이는지 한 줄로 설명합니다.
export function memoryDetail(item) {
  return [
    item.cookedOn ? `${day(item.cookedOn)}에 만듦${item.cookedServings ? ` · ${item.cookedServings}인분` : ''}` : null,
    item.preferred ? '다음에도 적용' : null,
  ].filter(Boolean).join(' · ');
}

const STATUS = { PENDING: '결제 확인 안 됨', PAID: '결제 완료', CANCELLED: '취소됨' };

export function readPaymentHistory(data) {
  if (!data || !Array.isArray(data.orders) || typeof data.truncated !== 'boolean') return null;
  const valid = data.orders.every(order => typeof order?.paymentId === 'string' && order.paymentId !== ''
    && typeof order.monthly === 'boolean'
    && Number.isSafeInteger(order.amount) && order.amount >= 0
    && Number.isSafeInteger(order.plusDays)
    && Object.hasOwn(STATUS, order.status)
    && isDate(order.orderedAt)
    && [order.paidAt, order.cancelledAt, order.plusStartsAt, order.plusEndsAt].every(value => optional(value, isDate)));
  return valid ? { orders: data.orders, truncated: data.truncated } : null;
}

export function paymentSummary(order) {
  const details = [`주문 ${day(order.orderedAt)}`];
  if (order.status === 'PAID' && order.plusStartsAt && order.plusEndsAt) {
    details.push(`이용 ${day(order.plusStartsAt)} ~ ${day(order.plusEndsAt)}`);
  }
  if (order.status === 'CANCELLED' && order.cancelledAt) details.push(`취소 ${day(order.cancelledAt)}`);
  return {
    title: order.monthly ? 'PLUS 월 구독' : `PLUS ${order.plusDays}일 이용권`,
    amount: `${order.amount.toLocaleString('ko-KR')}원`,
    status: STATUS[order.status],
    detail: details.join(' · '),
  };
}
