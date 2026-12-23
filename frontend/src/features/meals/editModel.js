const slots = ['breakfast', 'lunch', 'dinner'];
const normalize = value => value.replace(/\s+/g, ' ').trim();
export const dayStamp = day => day && Number.isSafeInteger(day.id) && day.id > 0 &&
  Number.isSafeInteger(day.version) && day.version >= 0 ? { id: day.id, version: day.version } : null;
const ai = slot => 'isAi' + slot[0].toUpperCase() + slot.slice(1);

export function startMealEdit(records, date, slot) {
  const day = records[date];
  return {
    records, fromDate: date, fromSlot: slot, toDate: date, toSlot: slot,
    name: day[slot], calories: String(day[slot + 'Calories'] ?? ''),
    servings: String(day[slot + 'Servings'] ?? ''),
  };
}

// 처음 열었을 때의 날짜별 버전을 유지한다. 백그라운드 조회로 동의한 대상을 바꾸지 않는다.
export function prepareMealEdit(edit) {
  const { records, fromDate, fromSlot, toDate, toSlot } = edit;
  if (!/^[1-9]\d{3}-\d{2}-\d{2}$/.test(toDate) || !Number.isFinite(Date.parse(toDate)) ||
      new Date(toDate).toISOString().slice(0, 10) !== toDate) return { error: '실제 날짜를 YYYY-MM-DD로 입력해 주세요.' };
  const from = records[fromDate], to = records[toDate];
  if (!slots.includes(toSlot) || !slots.includes(fromSlot) || !dayStamp(from) || (to && !dayStamp(to)) ||
      from.detailsUnreadable || to?.detailsUnreadable || to?.unreadableSlots?.includes(toSlot)) {
    return { error: '기록을 확인할 수 없어요. 다시 불러온 뒤 시도해 주세요.', stale: true };
  }
  const name = normalize(edit.name);
  if (!name || name.length > 255) return { error: '메뉴를 1~255자로 입력해 주세요.' };
  const amount = edit.servings.trim(), energy = edit.calories.trim();
  if (amount && (!/^\d{1,3}(\.\d{1,2})?$/.test(amount) || Number(amount) <= 0)) {
    return { error: '인분은 0.01~999.99 사이로 입력해 주세요.' };
  }
  if (energy && (!/^\d+$/.test(energy) || Number(energy) > 5000)) return { error: '총열량은 0~5000 사이의 정수로 입력해 주세요.' };
  const moved = fromDate !== toDate || fromSlot !== toSlot;
  const replace = moved && Boolean(to && (to[toSlot] || to[ai(toSlot)] || to.mealDetails?.[toSlot] != null ||
    to[toSlot + 'Calories'] != null || to[toSlot + 'Servings'] != null));
  const detachRecipe = name !== normalize(from[fromSlot]) && !!(from[ai(fromSlot)] || from.mealDetails?.[fromSlot] != null);
  return {
    moved, existing: replace ? to[toSlot] || '기존 기록' : null,
    body: { fromDate, fromSlot, source: dayStamp(from), toDate, toSlot, destination: dayStamp(to), name,
      calories: energy ? Number(energy) : null, servings: amount ? Number(amount) : null, replace, detachRecipe },
  };
}
