export const emptyForm = () => ({
  title: '', description: '', ingredients: '', steps: '', servings: '', cookingTime: '', caloriesPerServing: '', modificationNote: '',
});

export const formFromDetail = (detail) => ({
  title: detail.current?.title || '',
  description: detail.current?.description || '',
  ingredients: (detail.current?.ingredients || []).join('\n'),
  steps: (detail.current?.steps || []).join('\n'),
  servings: detail.current?.servings != null ? String(detail.current.servings) : '',
  cookingTime: detail.current?.cookingTime != null ? String(detail.current.cookingTime) : '',
  caloriesPerServing: detail.current?.caloriesPerServing != null ? String(detail.current.caloriesPerServing) : '',
  modificationNote: detail.modificationNote || '',
});

const fields = { title: '이름', description: '설명', ingredients: '재료', steps: '순서',
  servings: '인분', cookingTime: '조리 시간', caloriesPerServing: '열량', modificationNote: '메모' };

export function changesAgainst(form, latest) {
  const other = formFromDetail(latest);
  return Object.keys(fields).filter(key => form[key] !== other[key])
    .map(key => ({ key, label: fields[key], mine: form[key], latest: other[key] }));
}

export function prepareRecipe(form, detail) {
  const original = detail?.original || {};
  const errors = {};
  const body = { difficulty: detail?.current?.difficulty ?? null };
  for (const [key, limit] of [['title', 60], ['description', 500], ['modificationNote', 500]]) {
    const max = Math.max(limit, original[key]?.trim().length || 0);
    body[key] = form[key].trim();
    if (key === 'title' && !body[key]) errors[key] = '이름을 입력해 주세요.';
    else if (body[key].length > max) errors[key] = max + '자까지 입력할 수 있어요.';
  }
  for (const [key, count, length] of [['ingredients', 50, 100], ['steps', 30, 500]]) {
    const lines = form[key].split('\n').map(line => line.trim());
    const previous = original[key] || [];
    const max = Math.max(count, previous.length);
    const size = previous.reduce((n, line) => Math.max(n, line?.trim().length || 0), length);
    const problems = [];
    lines.forEach((line, i) => {
      if (!line) problems.push((i + 1) + '번째 줄이 비어 있어요.');
      else if (line.length > size) problems.push((i + 1) + '번째 줄을 ' + size + '자 이내로 줄여 주세요.');
    });
    if (lines.length > max) problems.unshift(max + '줄까지 입력할 수 있어요.');
    if (problems.length) errors[key] = problems.slice(0, 3).join(' ');
    body[key] = lines;
  }
  for (const [key, min, max] of [['servings', 1, 20], ['cookingTime', 0, 1440], ['caloriesPerServing', 0, 5000]]) {
    const text = form[key].trim();
    const n = text ? Number(text) : null;
    if (text && text !== String(original[key] ?? '') && (!/^\d+$/.test(text) || n < min || n > max)) {
      errors[key] = min + '~' + max + ' 사이 정수로 입력해 주세요.';
    }
    body[key] = n;
  }
  return { errors, body: Object.keys(errors).length ? null : body };
}

export function readRecipe(data, expectedId, saving = false) {
  if (!Number.isSafeInteger(data?.id) || data.id < 1 || (expectedId != null && data.id !== expectedId)
    || !Number.isSafeInteger(data.version) || data.version < 0 || !data.current?.title?.trim()
    || !['ingredients', 'steps'].every(key => Array.isArray(data.current[key]) &&
      (!saving || data.current[key].length > 0) && data.current[key].every(line => typeof line === 'string' && (!saving || line.trim())))) throw new Error('Invalid recipe');
  return data;
}

// 누락·손상된 결과가 '비교 완료'로 보이지 않게 한다. 충돌 신호는 상세 목록이 깨져도 유지한다.
export function readAllergyCheck(data, version, ingredients) {
  if (!Number.isSafeInteger(data?.version)) return { state: 'failed' };
  if (data.version !== version) return { state: 'stale' };
  const valid = list => Array.isArray(list) && list.every(item => typeof item === 'string' && item.trim());
  const { conflicts, labelCheckNotices, unrecognizedAllergies, status } = data;
  if (status === 'CONFLICT' || (Array.isArray(conflicts) && conflicts.length)) {
    return { state: 'done', data: { status: 'CONFLICT', dietReviews: data.dietReviews,
      conflicts: valid(conflicts) ? conflicts : [],
      labelCheckNotices: valid(labelCheckNotices) ? labelCheckNotices : [],
      unrecognizedAllergies: valid(unrecognizedAllergies) ? unrecognizedAllergies : [] } };
  }
  if (!valid(ingredients) || !ingredients.length) return { state: 'failed' };
  if (!valid(conflicts) || !valid(labelCheckNotices) || !valid(unrecognizedAllergies)) return { state: 'failed' };
  if (status === 'CHECKED' || (status === 'NO_ALLERGIES' && !labelCheckNotices.length && !unrecognizedAllergies.length)) {
    return { state: 'done', data };
  }
  return { state: 'failed' };
}

// 식단 제한은 알레르기 결과와 독립적이다. 목록 누락은 등록 항목 없음과 구분한다.
export function dietReviewLines(rows) {
  const valid = value => typeof value === 'string' && value.trim();
  if (!Array.isArray(rows) || rows.some(row => !valid(row?.restriction) ||
    typeof row.supported !== 'boolean' || !Array.isArray(row.terms) || !row.terms.every(valid))) return null;
  return rows.map(({ restriction, supported, terms }) => {
    if (!supported) return restriction + ' · 자동 비교 대상이 아니에요. 직접 확인해 주세요.';
    return restriction + ' · ' + (terms.length ? terms.join(', ') + ' 관련 표현 확인' : '관련 표현을 찾지 못했어요.');
  });
}
