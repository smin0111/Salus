// null·빈 값·숫자가 아닌 값은 "모름"입니다. 0은 기록된 값으로 봅니다.
// 숫자이거나 숫자만 적힌 글자일 때만 기록값입니다("  "·true처럼 Number()로 0·1이 되는 값은 모름).
export const knownCalorie = value => (typeof value === 'number' && Number.isFinite(value) && value >= 0)
  || (typeof value === 'string' && Number.isFinite(Number(value)) && /^\d+(\.\d+)?$/.test(value.trim()));

export const aiFieldFor = slot => `isAi${slot.charAt(0).toUpperCase()}${slot.slice(1)}`;

// 일·주·월 집계를 같은 기준으로 셉니다.
// 끼니: 아침·점심·저녁 중 이름이 있는 칸. 간식: 항목 수(열량을 저장하지 않아 열량 합계에서는 뺌).
// 열량: 값을 아는 끼니만 더하고(0kcal도 아는 값), 모르는 끼니는 0으로 더하지 않고 따로 셉니다.
// AI 추천 저장: 실제 기록이 있는 끼니 중 isAi* 가 true인 것(카드의 'AI 추천' 표시와 같은 기준).
// 끼니 이름이 문자열이 아니거나(unreadableSlots) AI 여부가 true/false/없음이 아니면 '확인 불가'로 따로 셉니다.
export const MAIN_MEAL_SLOTS = ['breakfast', 'lunch', 'dinner'];
export const aiFlagOf = (record, slot) => {
  const value = record?.[aiFieldFor(slot)];
  return value === true ? 'ai' : value == null || value === false ? 'direct' : 'unknown';
};
export const mealCountsOf = meal => {
  const record = meal || {};
  const meals = MAIN_MEAL_SLOTS.filter(slot => typeof record[slot] === 'string' && record[slot].trim());
  const known = meals.filter(slot => knownCalorie(record[`${slot}Calories`]));
  const snacks = Array.isArray(record.snackItems) ? record.snackItems.length : Array.isArray(record.snacks) ? record.snacks.length : 0;
  return {
    meals: meals.length,
    mealUnknown: Array.isArray(record.unreadableSlots) ? record.unreadableSlots.length : 0,
    aiUnknown: meals.filter(slot => aiFlagOf(record, slot) === 'unknown').length,
    snacks,
    snackUnknown: record.snackUnreadable ? 1 : 0,
    knownCount: known.length,
    kcal: known.reduce((sum, slot) => sum + Number(record[`${slot}Calories`]), 0),
    unknown: meals.length - known.length,
    ai: meals.filter(slot => aiFlagOf(record, slot) === 'ai').length,
  };
};
export const summarizeMeals = (records, dateKeys) => dateKeys.reduce((total, key) => {
  const counts = mealCountsOf(records[key]);
  return {
    days: total.days + (counts.meals || counts.mealUnknown || counts.snacks || counts.snackUnknown ? 1 : 0),
    meals: total.meals + counts.meals,
    mealUnknown: total.mealUnknown + counts.mealUnknown,
    aiUnknown: total.aiUnknown + counts.aiUnknown,
    snacks: total.snacks + counts.snacks,
    snackUnknown: total.snackUnknown + counts.snackUnknown,
    knownCount: total.knownCount + counts.knownCount,
    kcal: total.kcal + counts.kcal,
    unknown: total.unknown + counts.unknown,
    ai: total.ai + counts.ai,
  };
}, { days: 0, meals: 0, mealUnknown: 0, aiUnknown: 0, snacks: 0, snackUnknown: 0, knownCount: 0, kcal: 0, unknown: 0, ai: 0 });
export const calorieTextOf = summary => (summary.knownCount
  ? `${summary.kcal.toLocaleString()} kcal`
  : summary.meals ? '열량 미상' : summary.mealUnknown ? '확인 불가' : summary.snacks || summary.snackUnknown ? '간식만 기록 · 열량 미상' : '기록 없음');
// 읽지 못한 간식이 있으면 간식 수는 확정하지 않습니다(읽은 항목 수만 따로 보여 줌).
export const snackTextOf = summary => (summary.snackUnknown
  ? `확인 불가${summary.snacks ? `(읽은 항목 ${summary.snacks}개)` : ''}`
  : `${summary.snacks}개`);
export const mealTextOf = summary => (summary.mealUnknown
  ? `확인 불가${summary.meals ? `(읽은 끼니 ${summary.meals}개)` : ''}`
  : `${summary.meals}개`);
// AI 추천·직접 기록 구분은 읽지 못한 끼니나 AI 여부가 있으면 확정하지 않습니다.
export const aiTextOf = summary => (summary.mealUnknown || summary.aiUnknown
  ? `AI 추천·직접 기록 구분 확인 불가(확인된 AI 추천 ${summary.ai}개)`
  : `AI 추천으로 저장한 끼니 ${summary.ai}개 · 직접 기록한 끼니 ${summary.meals - summary.ai}개`);
export const calorieNoteOf = summary => [
  summary.mealUnknown ? `읽지 못한 끼니 ${summary.mealUnknown}개는 합계에 없어요` : '',
  summary.knownCount && summary.unknown ? `열량을 모르는 끼니 ${summary.unknown}개는 빼고 더했어요` : '',
  summary.snacks && (summary.meals || summary.knownCount) ? `간식 ${summary.snacks}개는 열량을 저장하지 않아 합계에 없어요` : '',
  summary.snackUnknown ? `간식 기록을 읽지 못한 날이 ${summary.snackUnknown}일 있어 간식 수를 확정하지 않았어요` : '',
].filter(Boolean).join(' · ');


export const calorieLabelOf = summary => {
  if (!summary.knownCount) return '열량';
  return summary.unknown || summary.mealUnknown
    ? `열량을 아는 ${summary.knownCount}끼 합계`
    : `기록한 ${summary.knownCount}끼 합계`;
};

export const activityDaysText = (records, keys) => {
  if (!records || keys.some(key => records[key] && typeof records[key].hasAiInteraction !== 'boolean')) {
    return 'AI 활동 기록 확인 불가';
  }
  return `AI 활동 ${keys.filter(key => records[key]?.hasAiInteraction === true).length}일`;
};

export function activityUsageText(records, keys) {
  const days = activityDaysText(records, keys);
  if (!records || keys.some(key => records[key] && typeof records[key].hasAiInteraction !== 'boolean')) return days;
  let requests = 0;
  let partial = false;
  for (const key of keys) {
    const row = records[key];
    if (!row) continue;
    if (!Number.isSafeInteger(row.chatRequests) || row.chatRequests < 0 || typeof row.chatRequestsPartial !== 'boolean'
        || (row.chatRequests > 0 && !row.hasAiInteraction)) return days + ' · 채팅 요청 수 확인 불가';
    requests += row.chatRequests;
    partial ||= row.chatRequestsPartial;
  }
  if (partial && !requests) return days + ' · 과거 채팅 요청 수 미집계';
  return days + ' · 채팅 요청 ' + requests + '회' + (partial ? ' (미집계 기간 제외)' : '');
}
