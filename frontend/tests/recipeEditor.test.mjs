import { test } from 'node:test';
import assert from 'node:assert/strict';
import { saveCardOnce } from '../src/features/recipes/cardSave.js';
import { changesAgainst, dietReviewLines, emptyForm, formFromDetail, prepareRecipe, readAllergyCheck, readRecipe } from '../src/features/recipes/editor.js';

const form = { ...emptyForm(), title: '감자전', ingredients: '감자\n소금', steps: '갈기\n굽기' };
const detail = { id: 1, version: 0, current: prepareRecipe(form).body };

test('빈 줄을 몰래 지우지 않고 재료와 순서의 위치를 알려 준다', () => {
  const result = prepareRecipe({ ...form, ingredients: '감자\n \n소금', steps: '\n굽기', servings: '1.5' });
  assert.equal(result.body, null);
  assert.match(result.errors.ingredients, /2번째/);
  assert.match(result.errors.steps, /1번째/);
  assert.match(result.errors.servings, /정수/);
});

test('숫자 범위와 미입력, 0을 구분하고 소수와 지수 표기를 거절한다', () => {
  for (const servings of ['-1', '0', '21', '1e1', '1.2']) assert.ok(prepareRecipe({ ...form, servings }).errors.servings);
  const { body } = prepareRecipe({ ...form, caloriesPerServing: '0', cookingTime: '0' });
  assert.equal(body.servings, null);
  assert.equal(body.caloriesPerServing, 0);
  assert.equal(body.cookingTime, 0);
});

test('긴 카드 원본은 편집 가능하며 충돌 비교는 변경한 필드만 보여 준다', () => {
  const original = { ...detail.current, title: '가'.repeat(65), servings: 25, difficulty: 3 };
  const saved = { ...detail, current: original, original };
  const draft = { ...formFromDetail(saved), steps: '굽기' };
  assert.equal(prepareRecipe(draft, saved).body.difficulty, 3);
  assert.equal(prepareRecipe(draft).body, null);
  assert.deepEqual(changesAgainst(draft, saved), [{ key: 'steps', label: '순서', mine: '굽기', latest: '갈기\n굽기' }]);
});

test('다른 저장본 또는 불완전한 저장 응답은 성공 처리하지 않는다', () => {
  assert.equal(readRecipe(detail, 1), detail);
  assert.throws(() => readRecipe(detail, 2));
  for (const data of [{}, { ...detail, version: null }, { ...detail, current: { title: '감자전' } }]) {
    assert.throws(() => readRecipe(data));
  }
});

test('알레르기 누락·버전 불일치·모순 응답을 정상 판정으로 바꾸지 않는다', () => {
  const ok = { version: 2, status: 'CHECKED', conflicts: [], labelCheckNotices: [], unrecognizedAllergies: [] };
  assert.equal(readAllergyCheck(ok, 2, ['감자']).state, 'done');
  for (const ingredients of [null, [], ['감자', ' ']]) {
    assert.equal(readAllergyCheck(ok, 2, ingredients).state, 'failed');
  }
  assert.equal(readAllergyCheck(ok, 3).state, 'stale');
  for (const data of [null, { ...ok, conflicts: null }, { ...ok, labelCheckNotices: [false] },
    { ...ok, status: 'NO_ALLERGIES', unrecognizedAllergies: ['기타'] }, { ...ok, status: 'UNAVAILABLE' }]) {
    assert.equal(readAllergyCheck(data, 2, ['감자']).state, 'failed');
  }
  for (const data of [{ ...ok, status: 'CONFLICT', conflicts: null }, { ...ok, conflicts: ['새우'] }]) {
    assert.equal(readAllergyCheck(data, 2, ['감자']).data.status, 'CONFLICT');
  }
});

test('출처 없는 카드와 연타는 추가 요청을 내지 않고 실패 후 다시 저장할 수 있다', async () => {
  const pending = { current: null };
  const calls = [];
  let finish;
  const send = id => new Promise(resolve => { calls.push(id); finish = resolve; });
  assert.equal(await saveCardOnce(pending, '  ', send), null);
  const first = saveCardOnce(pending, 'card1', send);
  assert.equal(await saveCardOnce(pending, 'card1', send), null);
  assert.deepEqual(calls, ['card1']);
  finish({ status: 201, data: { id: 1 } });
  assert.equal((await first).data.id, 1);
  for (const response of [{ status: 200, data: {} }, { status: 404 }]) {
    await assert.rejects(saveCardOnce(pending, 'card1', async () => response));
    assert.equal(pending.current, null);
  }
  const again = await saveCardOnce(pending, 'card1', async () => ({ status: 200, data: { id: 1 } }));
  assert.equal(again.data.id, 1);
});

test('식단 제한은 알레르기 없음·충돌 양쪽에서 따로 비교하고 미지원과 미조회도 구분한다', () => {
  const dietReviews = [
    { restriction: '저염식', supported: true, terms: ['소금'] },
    { restriction: '채식', supported: true, terms: [] },
    { restriction: '개인 기준', supported: false, terms: [] },
  ];
  for (const status of ['NO_ALLERGIES', 'CONFLICT']) {
    const result = readAllergyCheck({ version: 1, status, dietReviews, unrecognizedAllergies: [],
      conflicts: status === 'CONFLICT' ? ['우유'] : [], labelCheckNotices: [] }, 1, ['소금', '버터']);
    const lines = dietReviewLines(result.data.dietReviews);
    assert.match(lines[0], /소금/);
    assert.match(lines[1], /찾지 못했어요/);
    assert.match(lines[2], /직접 확인/);
    assert.equal(result.data.status, status);
  }
  assert.deepEqual(dietReviewLines([]), []);
  for (const invalid of [null, undefined, [null], [{ ...dietReviews[0], terms: [false] }]]) {
    assert.equal(dietReviewLines(invalid), null);
  }
});
