import test from 'node:test';
import assert from 'node:assert/strict';
import { startMealEdit, prepareMealEdit } from '../src/features/meals/editModel.js';
import { PROFILE_KEYS, readProfileResponse } from '../src/features/health/profileModel.js';

const date = '2026-01-22';
const records = { [date]: { id: 5, version: 1, lunch: '비빔밥', lunchCalories: 0, isAiLunch: true,
  mealDetails: { lunch: { fullText: '원본' } }, dinner: '우동' } };
const edit = startMealEdit(records, date, 'lunch');
const prepare = changes => prepareMealEdit({ ...edit, ...changes });

test('변경할 날짜별 버전과 교체 동의를 구분한다', () => {
  const same = prepare({ toSlot: 'dinner' });
  assert.equal(same.existing, '우동');
  assert.equal(same.body.replace, true);
  assert.deepEqual(same.body.source, { id: 5, version: 1 });
  assert.deepEqual(same.body.destination, same.body.source);
  const moved = prepare({ toDate: '2026-01-23' });
  assert.equal(moved.body.destination, null);
  assert.equal(moved.body.replace, false);
  assert.equal(moved.body.detachRecipe, false);
  assert.equal(prepare({ name: '새 메뉴' }).body.detachRecipe, true);
});

test('총열량 0, 미상, 소수 인분은 독립적으로 저장한다', () => {
  assert.equal(prepare({ servings: '0.5' }).body.calories, 0);
  assert.equal(prepare({ calories: ' ' }).body.calories, null);
  assert.equal(prepare({ calories: '350', servings: '0.5' }).body.calories, 350);
  assert.equal(prepare({ servings: '0.5' }).body.servings, 0.5);
  for (const servings of ['0', '-1', '1e2', '1.125', '1000']) assert.ok(prepare({ servings }).error);
  for (const calories of ['-1', '1.2', '5001']) assert.ok(prepare({ calories }).error);
});

test('잘못된 날짜와 확인 불가능한 기록은 비어 있는 끼니가 아니다', () => {
  for (const toDate of ['2026-02-29', '2026-13-01', '']) assert.ok(prepare({ toDate }).error);
  for (const change of [{ version: undefined }, { detailsUnreadable: true }, { unreadableSlots: ['dinner'] }]) {
    assert.ok(prepare({ toSlot: 'dinner', records: { [date]: { ...records[date], ...change } } }).stale);
  }
});

test('일부만 손상된 건강정보는 표시·저장하지 않고 정상 재조회 결과는 유지한다', () => {
  const profile = Object.fromEntries(PROFILE_KEYS.map(k => [k, []]));
  for (const allergies of [null, undefined, [true], ['우유', null], [' '], [23]]) {
    assert.throws(() => readProfileResponse({ ...profile, allergies }));
  }
  assert.deepEqual(readProfileResponse(profile).allergies, []);
  assert.deepEqual(readProfileResponse({ ...profile, allergies: ['땅콩'] }).allergies, ['땅콩']);
});
