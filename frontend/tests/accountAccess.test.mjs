import { test } from 'node:test';
import assert from 'node:assert/strict';
import { emailKey, secondsLeft, passwordIssue, remainingMethods, consentReady } from '../src/features/account/access.js';

test('resend timer uses one normalized mailbox and rounds up until the deadline', () => {
  assert.equal(emailKey(' AbC@Example.org '), 'abc@example.org');
  assert.equal(secondsLeft(60000, 59999), 1);
  assert.equal(secondsLeft(60000, 60000), 0);
  assert.equal(secondsLeft(60000, 80000), 0);
  assert.equal(secondsLeft(undefined, 1), 0);
});

test('password checks confirmation, email and UTF-8 bytes', () => {
  const valid = '가나다라'.repeat(6);
  assert.equal(passwordIssue(valid, valid), '');
  for (const bad of [valid + 'a', 'abcabcabc', 'username', '1234']) {
    assert.ok(passwordIssue(bad, bad, 'UserName@example.org'));
  }
  assert.ok(passwordIssue(valid, 'mismatch'));
});

test('disconnection needs a different method supported here', () => {
  const methods = ['KAKAO', 'GOOGLE'].map(provider => ({ provider }));
  assert.deepEqual(remainingMethods(methods, 'KAKAO', ['NAVER']), []);
  assert.deepEqual(remainingMethods(methods, 'GOOGLE', ['GOOGLE', 'KAKAO']), ['KAKAO']);
  assert.deepEqual(remainingMethods([...methods, { provider: 'EMAIL' }], 'KAKAO', []), ['EMAIL']);
});

test('consent requires an explicit response matching all displayed documents', () => {
  const versions = { TERMS: '1', PRIVACY: '2', HEALTH_INFO: '3' };
  assert.equal(consentReady({ required: false, versions }, versions), true);
  for (const data of [null, {}, { versions }, { required: true, versions }, { required: false },
    { required: false, versions: { ...versions, PRIVACY: '1' } }]) {
    assert.equal(consentReady(data, versions), false);
  }
});
