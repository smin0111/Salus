import { test } from 'node:test';
import assert from 'node:assert/strict';
import { searchUsageText } from '../src/features/chat/usage.js';
import { takeStoppedQuestion } from '../src/features/chat/stoppedQuestion.js';

test('search usage shows a number only when the server counted it', () => {
  assert.match(searchUsageText({ known: true, unlimited: false, limit: 3, remaining: 2 }), /3번 중 2번 남았/);
  assert.match(searchUsageText({ known: true, unlimited: false, limit: 3, remaining: 0 }), /자정/);
  for (const data of [null, '', {}, { known: true, unlimited: true }, { known: false, limit: 3, remaining: null },
    { known: true, limit: 3, remaining: null }, { known: true, limit: 3, remaining: 4 }, { known: true, limit: 3, remaining: -1 },
    { known: true, unlimited: false, limit: 0, remaining: 0 }]) {
    assert.equal(searchUsageText(data), null);
  }
});

test('only the last stopped question can be taken back for editing', () => {
  const answered = { id: 'a', sender: 'user', text: '김치찌개' };
  const reply = { id: 'b', sender: 'ai', text: '답' };
  const first = { id: 'c', sender: 'user', text: '우유 빼고', interrupted: true };
  const last = { id: 'd', sender: 'user', text: '2인분으로', interrupted: true };
  const messages = [answered, reply, first, last];
  assert.deepEqual(takeStoppedQuestion(messages, 'd'), { text: '2인분으로', messages: [answered, reply, first] });
  assert.equal(messages.length, 4);
  assert.equal(takeStoppedQuestion(messages, 'c'), null);
  assert.equal(takeStoppedQuestion([answered], 'a'), null);
  assert.equal(takeStoppedQuestion([reply], 'b'), null);
  assert.equal(takeStoppedQuestion([{ ...last, sendFailure: '실패' }], 'd'), null);
  assert.equal(takeStoppedQuestion([], 'd'), null);
});
