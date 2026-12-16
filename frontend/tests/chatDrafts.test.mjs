import assert from 'node:assert/strict';
import { test } from 'node:test';
import { attachChatSession, createChatComposer, updateChatDraft } from '../src/utils/chatDrafts.js';

test('an interrupted write or deletion only changes its own draft', () => {
    let composer = createChatComposer();
    composer = updateChatDraft(composer, 1, '첫 번째 대화의 문장');
    composer = updateChatDraft(composer, 2, '두 번째 대화의 문장');
    composer = updateChatDraft(composer, 1, current => current || '전송에 실패한 문장');
    assert.equal(composer.drafts.get(1), '첫 번째 대화의 문장');
    composer = updateChatDraft(composer, 1, '');
    assert.equal(composer.drafts.has(1), false);
    assert.equal(composer.drafts.get(2), '두 번째 대화의 문장');
    assert.equal(createChatComposer().drafts.size, 0);
});

test('attaching the first server session moves the next draft into that conversation', () => {
    const starting = updateChatDraft(createChatComposer(), null, '답변을 기다리면서 입력한 질문');
    const adopted = attachChatSession(starting, 4);
    assert.equal(adopted.sessionId, 4);
    assert.equal(adopted.drafts.get(4), '답변을 기다리면서 입력한 질문');
    assert.equal(adopted.drafts.has(null), false);
    assert.equal(starting.drafts.get(null), '답변을 기다리면서 입력한 질문');
});

test('a late cancellation result cannot move a selected conversation', () => {
    const active = { ...updateChatDraft(createChatComposer(), 2, '둘째 대화에 남긴 질문'), sessionId: 2 };
    assert.equal(attachChatSession(active, 1, true), active);
});
