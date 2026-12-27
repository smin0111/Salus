// 렌더 전에 연속으로 눌러도 서버가 발급한 카드 하나만 전송한다.
export async function saveCardOnce(pending, cardId, send) {
  if (pending.current || typeof cardId !== 'string' || !cardId.trim()) return null;
  pending.current = cardId;
  try {
    const response = await send(cardId);
    if (![200, 201].includes(response?.status) || !Number.isSafeInteger(response.data?.id) || response.data.id <= 0) {
      throw new Error('Unconfirmed recipe save');
    }
    return response;
  } finally {
    pending.current = null;
  }
}
