import assert from 'node:assert/strict';
import { test } from 'node:test';
import { parseChatMarkdown } from '../src/utils/chatMarkdown.js';

test('renders headings, paragraphs and ordered and unordered lists', () => {
    const blocks = parseChatMarkdown('## 재료\n- 양파 **반 개**\n\n### 조리 순서\n1. 중불에서 볶아요.');
    assert.deepEqual(blocks.map(({ kind, marker }) => [kind, marker]), [
        ['heading', null], ['list', '•'], ['heading', null], ['list', '1.'],
    ]);
    assert.deepEqual(blocks[1].parts, [{ text: '양파 ' }, { text: '반 개', kind: 'strong' }]);
    assert.equal(blocks[2].separated, true);
});

test('hides unfinished formatting markers and applies completed emphasis in place', () => {
    assert.deepEqual(parseChatMarkdown('**중불', true)[0].parts, [{ text: '중불' }]);
    assert.deepEqual(parseChatMarkdown('**중불**', true)[0].parts, [{ text: '중불', kind: 'strong' }]);
    assert.deepEqual(parseChatMarkdown('##', true), []);
    assert.deepEqual(parseChatMarkdown('2. ', true), []);
});

test('keeps untrusted HTML and links literal instead of creating interactive content', () => {
    const input = '<script>alert(1)</script> [링크](javascript:alert(1))';
    assert.deepEqual(parseChatMarkdown(input)[0].parts, [{ text: input }]);
});
