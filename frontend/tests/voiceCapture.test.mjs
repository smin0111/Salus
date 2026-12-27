import assert from 'node:assert/strict';
import { test } from 'node:test';
import { createSpeechDetector } from '../src/utils/cookingVoiceCapture.js';
import { createVoiceEchoTranscript } from '../src/utils/voiceEchoTranscript.js';

const SAMPLE_RATE = 16000;
const FRAME_SAMPLES = 320;
const quietSpeech = [0.014, 0.022, 0.016, 0.021, 0.015, 0.018, 0.013, 0.020];

function capture(playback) {
    const turns = [];
    const previews = [];
    let starts = 0;
    const interrupted = [];
    let sampleIndex = 0;
    const detect = createSpeechDetector(() => starts++, (wav, fromPlayback) => {
        turns.push(wav);
        interrupted.push(fromPlayback);
    }, wav => previews.push(wav), playback);

    return {
        get starts() { return starts; },
        turns,
        previews,
        interrupted,
        feed(frameCount, { fan = false, speechGain = 0 } = {}) {
            for (let frame = 0; frame < frameCount; frame++) {
                const speechLevel = quietSpeech[frame % quietSpeech.length] * speechGain;
                const samples = Float32Array.from({ length: FRAME_SAMPLES }, () => {
                    const phase = 2 * Math.PI * sampleIndex++ / SAMPLE_RATE;
                    const background = fan ? 0.044 * Math.sin(phase * 137) + 0.014 * Math.sin(phase * 281) : 0;
                    return background + Math.SQRT2 * speechLevel * Math.sin(phase * 540);
                });
                detect(samples);
            }
        },
    };
}

test('an already running fan or a fan switching on does not send voice requests', () => {
    for (const quietFrames of [0, 50]) {
        const result = capture();
        result.feed(quietFrames);
        result.feed(500, { fan: true });
        assert.equal(result.starts, 0);
        assert.equal(result.turns.length, 0);
        assert.equal(result.previews.length, 0);
    }
});

test('quiet speech and speech over a fan each send one complete 16 kHz turn', () => {
    for (const fan of [false, true]) {
        const result = capture();
        result.feed(50, { fan });
        result.feed(90, { fan, speechGain: fan ? 4.1 : 1 });
        result.feed(50, { fan });
        assert.equal(result.starts, 1);
        assert.equal(result.previews.length, 1);
        assert.equal(result.turns.length, 1);
        const wav = new DataView(result.turns[0]);
        assert.equal(wav.getUint32(24, true), SAMPLE_RATE);
        assert.ok(wav.byteLength >= 44 + 90 * FRAME_SAMPLES * 2);
    }
});

test('interim captions have fresh audio throughout a longer utterance', () => {
    const result = capture();
    result.feed(30);
    result.feed(340, { speechGain: 1 });
    assert.equal(result.starts, 1);
    assert.equal(result.turns.length, 0);
    assert.deepEqual(result.previews.map(wav => (wav.byteLength - 44) / (2 * FRAME_SAMPLES)), [50, 140, 230, 320]);
    result.feed(30);
    assert.equal(result.turns.length, 1);
    assert.ok(result.turns[0].byteLength > result.previews.at(-1).byteLength);
});

test('speaker-only echo pauses briefly without creating user captions or a user turn', () => {
    let pauses = 0;
    let resumes = 0;
    const result = capture({ isPlaying: () => true, pause: () => pauses++, resume: () => resumes++ });
    result.feed(30);
    result.feed(6, { speechGain: 1 });
    assert.equal(pauses, 1);
    result.feed(3, { speechGain: 1 });
    result.feed(30);
    result.feed(65, { speechGain: 1 });
    assert.equal(resumes, 1);
    assert.equal(pauses, 1);
    assert.equal(result.starts, 0);
    assert.deepEqual(result.previews, []);
    assert.deepEqual(result.turns, []);
});

test('independent speech during playback confirms an interruption and preserves its audio', () => {
    let playing = true;
    let pauses = 0;
    const result = capture({ isPlaying: () => playing, pause: () => pauses++, resume: () => assert.fail('real speech keeps playback stopped') });
    result.feed(30);
    result.feed(6, { speechGain: 2 });
    assert.equal(pauses, 1);
    assert.equal(result.starts, 0);
    result.feed(9, { speechGain: 2 });
    assert.equal(result.starts, 1);
    playing = false;
    result.feed(50, { speechGain: 2 });
    result.feed(30);
    assert.equal(result.turns.length, 1);
    assert.deepEqual(result.interrupted, [true]);
});

test('the last speaker echo after normal playback does not open a turn', () => {
    let playing = true;
    const result = capture({ isPlaying: () => playing, pause: () => assert.fail('late echo must not pause'), resume: () => {} });
    result.feed(30);
    playing = false;
    result.feed(6, { speechGain: 2 });
    result.feed(30);
    assert.equal(result.starts, 0);
});

test('recognizes a sufficiently long recent echo and preserves an independent or short reply', () => {
    const transcripts = createVoiceEchoTranscript();
    transcripts.mark('저는 살루스예요. 식사 기록을 도와드려요.', 100);
    const isEcho = transcripts.snapshot(1100);
    assert.equal(isEcho('식사 기록을 도와드려요'), true);
    assert.equal(isEcho('잠깐, 식사 기록만 알려줘'), false);
    assert.equal(isEcho('살루스예요'), false);
    assert.equal(transcripts.snapshot(3000)('식사 기록을 도와드려요'), false);
});
