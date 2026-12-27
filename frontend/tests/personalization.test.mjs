import { test } from 'node:test';
import assert from 'node:assert/strict';
import { firstEmptyProfileId, readPersonalization } from '../src/features/chat/personalization.js';

test('health basis separates compared, sent and unused items', () => {
  const basis = readPersonalization({
    profileEmpty: false,
    checkupDate: '2026-10-01',
    items: [
      { category: 'allergies', values: ['땅콩', '우유'], use: 'COMPARED' },
      { category: 'goals', values: ['규칙적인 식사'], use: 'SENT' },
      { category: 'medications', values: ['와파린'], use: 'NOT_USED' },
    ],
  });
  assert.deepEqual(basis.groups.map(group => group.use), ['COMPARED', 'SENT', 'NOT_USED']);
  assert.deepEqual(basis.groups[0].lines, ['알레르기: 땅콩, 우유', '건강검진 수치: 2026-10-01 검진']);
  assert.match(basis.groups[0].note, /안전하다는 뜻은 아니에요/);
  assert.match(basis.groups[2].note, /의사나 약사/);
  assert.equal(basis.checkupUsed, true);
});

test('unreadable basis is hidden instead of claiming a check', () => {
  for (const data of [null, {}, { items: 'x' }, { items: [{ category: 'other', values: ['a'], use: 'COMPARED' }] },
    { items: [{ category: 'allergies', values: [], use: 'COMPARED' }] }, { items: [{ category: 'allergies', values: ['a'], use: 'SAFE' }] }]) {
    assert.equal(readPersonalization(data), null);
  }
});

test('empty profile notice appears once per conversation', () => {
  const messages = [
    { id: 1, sender: 'user' },
    { id: 2, sender: 'ai', personalization: { profileEmpty: false } },
    { id: 3, sender: 'ai', personalization: { profileEmpty: true } },
    { id: 4, sender: 'ai', personalization: { profileEmpty: true } },
  ];
  assert.equal(firstEmptyProfileId(messages), 3);
  assert.equal(firstEmptyProfileId([]), null);
});
