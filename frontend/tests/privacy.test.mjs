import { test } from 'node:test';
import assert from 'node:assert/strict';
import { privacyMail, PRIVACY_CONTACT, readConsentHistory, readSummary } from '../src/features/account/privacy.js';

const versions = { AGE_OVER_14: '1', TERMS: '2', PRIVACY: '3', HEALTH_INFO: '4' };
const current = { type: 'TERMS', version: '2', agreedOn: '2026-12-22' };
const previous = { ...current, version: '1', agreedOn: '2025-05-01' };

test('history separates current and old versions even when both were signed on one day', () => {
  const old = { ...previous, agreedOn: current.agreedOn };
  const result = readConsentHistory({ versions, agreements: [old, current] });
  assert.deepEqual(result.previous, [old]);
  assert.equal(result.current.find(r => r.type === 'TERMS').agreedOn, current.agreedOn);
  assert.equal(result.current.find(r => r.type === 'PRIVACY').agreedOn, undefined);
  assert.equal(readConsentHistory({ versions, agreements: [] }).current.length, 4);
});

test('invalid responses cannot show a false consent status', () => {
  for (const agreements of [null, undefined, [null], [current, current], [{ ...current, type: 'unknown' }],
    [{ ...current, agreedOn: '2026-02-30' }], [{ ...previous, version: '' }]]) {
    assert.equal(readConsentHistory({ versions, agreements }), null);
  }
  assert.equal(readConsentHistory({ versions: {}, agreements: [] }), null);
});

test('only explicit nonnegative counts appear as stored data', () => {
  const fields = [['healthProfiles'], ['chatSessions']];
  for (const healthProfiles of [undefined, null, -1, 0.5, '0']) {
    assert.equal(readSummary({ healthProfiles, chatSessions: 2 }, fields), null);
  }
  assert.equal(readSummary({ healthProfiles: 0, chatSessions: 2 }, fields).healthProfiles, 0);
});

test('mail drafts use a fixed recipient and subject only', () => {
  for (const action of ['export', 'withdraw']) {
    const url = new URL(privacyMail(action));
    assert.equal(url.protocol, 'mailto:');
    assert.equal(url.pathname, PRIVACY_CONTACT);
    assert.deepEqual([...url.searchParams.keys()], ['subject']);
    assert.match(url.searchParams.get('subject'), action === 'export' ? /내보내기/ : /철회/);
  }
  assert.throws(() => privacyMail('other'));
});
