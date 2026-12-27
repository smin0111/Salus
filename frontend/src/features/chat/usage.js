// 오늘 남은 새 요리 찾기 횟수(GET /api/chat/usage)를 안내 문구로 바꿉니다.
// 횟수를 확인하지 못했거나 응답이 이상하면 숫자를 추측하지 않고 null(안내 없음)을 돌려줍니다.
export function searchUsageText(data) {
  if (!data || data.known !== true || data.unlimited === true) return null;
  const { limit, remaining } = data;
  if (!Number.isSafeInteger(limit) || !Number.isSafeInteger(remaining) || remaining < 0 || remaining > limit) return null;
  // 한도가 0이면 내일도 쓸 수 없으므로 "자정에 다시"라고 안내하지 않습니다.
  if (limit === 0) return null;
  return remaining === 0
    ? '처음 보는 요리 찾기를 오늘 모두 썼어요. 자정(한국 시간)에 다시 쓸 수 있어요.'
    : `처음 보는 요리 찾기는 오늘 ${limit}번 중 ${remaining}번 남았어요.`;
}
