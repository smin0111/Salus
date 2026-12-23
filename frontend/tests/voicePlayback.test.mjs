import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createVoiceCaptionQueue, formatSpokenReply, playVoiceCaptions } from '../src/utils/voiceCaptionPlayback.js';

const answer = '### 순서\n1. **양파** 0.5개를 썰어요.\n2) 165°C에서 익혀요.\n'
    + '- [공식 자료](https://example.org/a_(b) "원문")\n출처: https://example.org/document\n'
    + '⚠️ 등록된 알레르기 재료는 넣지 마세요.';
const spoken = '순서\n1번 양파 0.5개를 썰어요.\n2번 165°C에서 익혀요.\n'
    + '공식 자료\n⚠️ 등록된 알레르기 재료는 넣지 마세요.';

test('starts speaking a streamed sentence and reads only the unseen part of the final answer', () => {
    const utterances = [];
    let ended = 0;
    const queue = createVoiceCaptionQueue({
        signal: new AbortController().signal,
        play: (text, callbacks) => utterances.push({ text, ...callbacks }),
        onCaption: () => {},
        onComplete: () => { ended += 1; },
    });
    queue.push('안녕하세요. **Salus**예요.');
    assert.equal(utterances.length, 1);
    queue.finish('안녕하세요. Salus예요. 도움이 필요하면 말씀하세요.');
    assert.equal(utterances.length, 1);
    utterances[0].onComplete();
    assert.equal(utterances[1].text, '도움이 필요하면 말씀하세요.');
    utterances[1].onComplete();
    assert.equal(ended, 1);
});

test('interruption ignores late captions and skips pending and final speech', () => {
    const controller = new AbortController();
    const utterances = [];
    const captions = [];
    const queue = createVoiceCaptionQueue({
        signal: controller.signal,
        play: (text, callbacks) => utterances.push({ text, ...callbacks }),
        onCaption: caption => captions.push(caption),
        onComplete: () => assert.fail('interrupted playback must not complete normally'),
    });
    queue.push('첫 문장.');
    queue.push('다음 문장.');
    controller.abort();
    utterances[0].onCaption('늦은 자막');
    utterances[0].onComplete();
    queue.finish('첫 문장. 다음 문장. 마지막 문장.');
    assert.deepEqual(captions, []);
    assert.equal(utterances.length, 1);
});

test('the spoken copy keeps quantities, instructions and link labels without reading URLs', () => {
    assert.equal(formatSpokenReply(answer), spoken);
    assert.equal(formatSpokenReply('-1.5°C에서 보관해요.'), '-1.5°C에서 보관해요.');
    assert.equal(formatSpokenReply('<https://example.org/document>'), '링크는 채팅에서 확인할 수 있어요.');
});

test('live playback and its captions use the same spoken copy', () => {
    const utterances = [];
    const captions = [];
    const speech = {
        speak(utterance) {
            utterances.push(utterance.text);
            utterance.onstart();
            utterance.onend();
        },
    };
    playVoiceCaptions(answer, {
        speech, createUtterance: text => ({ text }), signal: new AbortController().signal,
        onCaption: caption => captions.push(caption),
    });
    assert.deepEqual(utterances, spoken.split('\n'));
    assert.equal(captions.at(-1), spoken);
});

test('interrupting playback cancels audio and ignores late events from its active sentence', () => {
    const controller = new AbortController();
    const utterances = [];
    const captions = [];
    let cancelCount = 0;
    let complete = false;
    playVoiceCaptions('양파는 반 개예요. 불을 줄여요.', {
        speech: {
            speak: utterance => utterances.push(utterance),
            cancel: () => cancelCount++,
        },
        createUtterance: text => ({ text }),
        signal: controller.signal,
        onCaption: caption => captions.push(caption),
        onComplete: () => { complete = true; },
    });

    const [first] = utterances;
    first.onstart();
    first.onboundary({ name: 'word', charIndex: 4, charLength: 1 });
    assert.equal(captions.at(-1), '양파는 반');
    controller.abort();
    first.onend();
    first.onerror();
    assert.deepEqual(captions, ['양파는', '양파는 반']);
    assert.equal(utterances.length, 1);
    assert.equal(cancelCount, 1);
    assert.equal(complete, false);
});
