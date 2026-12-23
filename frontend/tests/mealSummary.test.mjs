import test from 'node:test';
import assert from 'node:assert/strict';
import { activityUsageText, summarizeMeals, calorieLabelOf, calorieTextOf, activityDaysText, aiTextOf } from '../src/features/meals/summary.js';

const dec = '2026-12-31', jan = '2027-01-01';
const week = ['2026-12-27', '2026-12-28', '2026-12-29', '2026-12-30', dec, jan, '2027-01-02'];
const month = prefix => Array.from({ length: 31 }, (_, i) => prefix + String(i + 1).padStart(2, '0'));

test('연말 주간 합계는 일별 합과 같고 인분 수정·이동·삭제 후에도 총열량을 그대로 센다', () => {
  const data = { [dec]: { breakfast: '빵', breakfastCalories: 320 }, [jan]: { lunch: '밥', lunchCalories: 500 } };
  const check = (a, b) => {
    assert.equal(summarizeMeals(data, month('2026-12-')).kcal, a);
    assert.equal(summarizeMeals(data, month('2027-01-')).kcal, b);
    assert.equal(summarizeMeals(data, week).kcal, a + b);
    assert.equal(week.reduce((n, key) => n + summarizeMeals(data, [key]).kcal, 0), a + b);
  };
  check(320, 500);
  Object.assign(data[dec], { breakfastServings: 0.5, breakfastCalories: 160 });
  check(160, 500);
  Object.assign(data[jan], data[dec]);
  delete data[dec];
  check(0, 660);
  assert.equal(calorieLabelOf(summarizeMeals(data, [jan])), '기록한 2끼 합계');
  delete data[jan];
  check(0, 0);
  assert.equal(calorieTextOf(summarizeMeals(data, week)), '기록 없음');
});

test('미상·손상·간식은 0 kcal와 다르다', () => {
  const day = row => summarizeMeals({ [dec]: row }, [dec]);
  for (const value of [null, undefined, ' ', false, -1, 'abc', '9'.repeat(500)]) {
    const row = { lunch: '국', lunchCalories: value };
    assert.equal(calorieTextOf(day(row)), '열량 미상');
    const partial = day({ ...row, breakfast: '차', breakfastCalories: 0 });
    assert.equal(calorieTextOf(partial), '0 kcal');
    assert.equal(calorieLabelOf(partial), '열량을 아는 1끼 합계');
  }
  assert.equal(calorieTextOf(day({ unreadableSlots: ['dinner'] })), '확인 불가');
  assert.equal(calorieTextOf(day({ snackItems: ['배'] })), '간식만 기록 · 열량 미상');
});

test('AI 활동일과 추천 식사 수는 별개이며 조회 실패는 0일이 아니다', () => {
  const summary = summarizeMeals({ [dec]: { breakfast: '밥', lunch: '국', isAiBreakfast: true, isAiLunch: true } }, week);
  assert.equal(summary.ai, 2);
  assert.match(aiTextOf(summary), /AI 추천으로 저장한 끼니 2개/);
  assert.equal(activityDaysText({ [jan]: { hasAiInteraction: true } }, week), 'AI 활동 1일');
  for (const data of [null, { [dec]: { hasAiInteraction: null } }]) assert.match(activityDaysText(data, week), /확인 불가/);
});

test('채팅 접수 건수와 활동 일수는 다르며 이전 기록의 미집계 건수를 0으로 단정하지 않는다', () => {
  const data = {
    [dec]: { hasAiInteraction: true, chatRequests: 0, chatRequestsPartial: true },
    [jan]: { hasAiInteraction: true, chatRequests: 3, chatRequestsPartial: false },
  };
  assert.equal(activityUsageText(data, [jan]), 'AI 활동 1일 · 채팅 요청 3회');
  assert.match(activityUsageText(data, [dec]), /과거 채팅 요청 수 미집계/);
  assert.equal(activityUsageText(data, week), 'AI 활동 2일 · 채팅 요청 3회 (미집계 기간 제외)');
  assert.equal(activityUsageText({}, week), 'AI 활동 0일 · 채팅 요청 0회');
  for (const bad of [-1, 0.5, '3', null, undefined]) {
    assert.match(activityUsageText({ [jan]: { ...data[jan], chatRequests: bad } }, week), /확인 불가/);
  }
  assert.match(activityUsageText(null, week), /확인 불가/);
});
