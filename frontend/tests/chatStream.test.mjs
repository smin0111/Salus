import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createChatStream, parseChatHttpBody } from '../src/utils/chatStream.js';

test('renders a complete preview packet before the canonical reply and reads split packets once', () => {
    const seen = [];
    const stream = createChatStream(text => seen.push(text));
    const first = 'event:delta\r\ndata:{"text":"안녕하세요."}\r\n\r\n';
    const second = 'event:delta\ndata:{"text":" 반가워요."}\n\n';
    const final = { reply: '최종 답변', sessionId: 4, recipe: { title: '검증된 카드' } };
    stream.read(first.slice(0, -1));
    assert.deepEqual(seen, []);
    stream.read(first + second.slice(0, 14));
    assert.deepEqual(seen, ['안녕하세요.']);
    stream.read(first + second);
    assert.deepEqual(stream.finish(first + second + `event:done\ndata:${JSON.stringify(final)}\n\n`), final);
    assert.deepEqual(seen, ['안녕하세요.', ' 반가워요.']);
});

test('requires a final event and preserves the server error message', () => {
    const stream = createChatStream(() => {});
    const partial = 'event:delta\ndata:{"text":"미완성 답변"}\n\n';
    assert.throws(() => stream.finish(partial), /연결이 끊겨/);
    assert.throws(() => stream.finish(partial + 'event:error\ndata:{"message":"생성 중단"}\n\n'), /생성 중단/);
});

test('keeps compatibility with existing JSON API responses and JSON errors', () => {
    const body = '{"message":"가입 동의가 필요해요."}';
    assert.deepEqual(parseChatHttpBody(body, { 'content-type': 'application/json;charset=UTF-8' }),
        { message: '가입 동의가 필요해요.' });
    assert.equal(parseChatHttpBody(body, { 'content-type': 'text/event-stream' }), body);
});
