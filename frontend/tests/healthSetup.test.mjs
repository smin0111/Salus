import { test } from 'node:test';
import assert from 'node:assert/strict';
import { goalPriorityNotice, needsFirstSetup, PROFILE_SECTIONS, groupSuggestions } from '../src/features/health/profileModel.js';

const empty = { allergies: [], chronicConditions: [], dietaryRestrictions: [], medications: [], goals: [] };

test('first setup appears only while every section is empty', () => {
  assert.equal(needsFirstSetup(empty), true);
  for (const key of Object.keys(empty)) assert.equal(needsFirstSetup({ ...empty, [key]: ['x'] }), false);
});

test('the priority notice needs both a restriction and a goal', () => {
  assert.equal(goalPriorityNotice(empty), '');
  assert.equal(goalPriorityNotice({ ...empty, goals: ['체중 관리'] }), '');
  assert.equal(goalPriorityNotice({ ...empty, dietaryRestrictions: ['비건'] }), '');
  assert.match(goalPriorityNotice({ ...empty, dietaryRestrictions: ['비건'], goals: ['단백질 섭취 늘리기'] }), /제한을 먼저/);
});

test('medication help does not promise an interaction check', () => {
  assert.match(PROFILE_SECTIONS.find(section => section.key === 'medications').helper, /판단하지 않아요/);
});

test('grouped suggestions show every remaining candidate exactly once', () => {
  for (const section of PROFILE_SECTIONS) {
    const grouped = groupSuggestions(section, section.suggestions);
    assert.deepEqual(grouped.flatMap(group => group.items).sort(), [...section.suggestions].sort(), section.key);
    if (section.groups) assert.ok(!grouped.some(group => group.label === '그 밖'), section.key);
  }
  const conditions = PROFILE_SECTIONS.find(section => section.key === 'chronicConditions');
  assert.deepEqual(groupSuggestions(conditions, ['당뇨병', '새 항목']).map(group => [group.label, group.items]),
    [['AI가 새로 쓴 레시피에 재료 주의를 함께 보여 줘요', ['당뇨병']], ['그 밖', ['새 항목']]]);
});

test('condition guidance says it is about newly written recipes', () => {
  const conditions = PROFILE_SECTIONS.find(section => section.key === 'chronicConditions');
  for (const group of conditions.groups) assert.match(group.label, /AI가 (새로 쓴 레시피|레시피를 새로 쓸 때)/);
  assert.match(conditions.helper, /웹에서 찾은 레시피는 반영 범위가 더 좁아서/);
});
