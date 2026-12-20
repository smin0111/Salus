import test from 'node:test';
import assert from 'node:assert/strict';
import { validCheckupDate, validateCheckupForm, checkupToPayload, checkupToForm } from '../src/features/health/checkupModel.js';
import { readHistory, matchesAnalysis, duplicateDate, previewCorrection, position, weightTicks } from '../src/features/health/checkupHistory.js';

const row = {
  ...checkupToPayload({ checkupDate: '2024-02-29', weight: '60', ast: '0', alt: ' ' }),
  id: 3, userId: 7, version: 1,
};
const old = { ...row, id: 2, checkupDate: '2023-01-01' };
const read = (records, weightGoal = null, owner = 7) => readHistory({ records, weightGoal }, owner);

test('실제 검진일과 빈 폼을 검사하고 공백과 0을 구분한다', () => {
  assert.ok(validCheckupDate(row.checkupDate));
  for (const date of ['2023-02-29', '2024-04-31', '2024-3-1', '']) assert.equal(validCheckupDate(date), false);
  assert.ok(validateCheckupForm({ checkupDate: row.checkupDate, height: ' ' }));
  assert.ok(validateCheckupForm({ checkupDate: '9999-12-31', height: '165' }));
  assert.equal(checkupToForm(row).ast, '0');
  assert.equal(checkupToForm(row).alt, '');
});

test('같은 날짜는 최근 등록 순이며 기존 중복 기록은 그대로 정정 가능하다', () => {
  const next = { ...row, id: 4 };
  const items = [old, row, next];
  assert.deepEqual(read(items).records, [next, row, old]);
  assert.equal(items[0], old);
  assert.equal(duplicateDate(items, row), true);
  assert.equal(duplicateDate(items, row, row), false);
  assert.equal(duplicateDate(items, old, row), true);
});

test('타 회원, 누락, 중복, 잘못된 목표는 빈 이력으로 취급하지 않는다', () => {
  for (const change of [{ userId: 8 }, { version: undefined }, { id: -1 }, { alt: undefined }, { ldl: 1.5 }]) {
    assert.equal(read([{ ...row, ...change }]), null);
  }
  assert.equal(read([row, row]), null);
  assert.equal(read([], 0), null);
  assert.equal(read([], null, null), null);
  assert.deepEqual(read([], 65), { records: [], weightGoal: 65 });
});

test('분석이 최신 기록의 날짜, ID, 수정 버전과 일치해야 한다', () => {
  const analysis = { checkupId: 3, checkupVersion: 1, checkupDate: row.checkupDate,
    summary: '요약', risks: [], recommendationPolicies: [], foodGuides: [] };
  assert.ok(matchesAnalysis(row, analysis));
  for (const change of [{ checkupId: 2 }, { checkupVersion: 0 }, { checkupDate: old.checkupDate }, { risks: [null] }]) {
    assert.equal(matchesAnalysis(row, { ...analysis, ...change }), false);
  }
});

test('날짜 정정 후 최신 기록과 자동 BMI를 미리 계산하며 원본은 유지한다', () => {
  const preview = previewCorrection([row, old], row, { ...row, checkupDate: '2022-01-01', height: 170 });
  assert.equal(preview.latest, old);
  assert.equal(preview.next.bmi, 20.8);
  assert.equal(row.bmi, null);
  assert.deepEqual(preview.changes.map(x => x.key), ['checkupDate', 'height', 'bmi']);
});

test('개인 목표와 검진값은 같은 눈금을 쓰고 누락과 범위 밖은 숨긴다', () => {
  const ticks = weightTicks(65, 71);
  assert.equal(position(ticks[0], ticks), '0%');
  assert.equal(position(ticks.at(-1), ticks), '100%');
  assert.ok(parseFloat(position(65, ticks)) < parseFloat(position(71, ticks)));
  assert.equal(position(null, ticks), null);
  assert.equal(position(700, ticks), null);
});
