const SAMPLE_RATE = 16000;
const START_FRAMES = 6;
const END_FRAMES = 24;
const MAX_FRAMES = 400;
const SPEECH_LEVEL = 0.023;

export function waveFromFrames(frames) {
    const sampleCount = frames.reduce((total, frame) => total + frame.length, 0);
    const view = new DataView(new ArrayBuffer(44 + sampleCount * 2));
    const tag = (offset, value) => {
        for (let i = 0; i < value.length; i += 1) view.setUint8(offset + i, value.charCodeAt(i));
    };
    tag(0, 'RIFF');
    view.setUint32(4, view.byteLength - 8, true);
    tag(8, 'WAVEfmt ');
    view.setUint32(16, 16, true);
    view.setUint16(20, 1, true);
    view.setUint16(22, 1, true);
    view.setUint32(24, SAMPLE_RATE, true);
    view.setUint32(28, SAMPLE_RATE * 2, true);
    view.setUint16(32, 2, true);
    view.setUint16(34, 16, true);
    tag(36, 'data');
    view.setUint32(40, sampleCount * 2, true);
    let offset = 44;
    for (const frame of frames) {
        for (const sample of frame) {
            const clipped = Math.max(-1, Math.min(1, sample));
            view.setInt16(offset, clipped * (clipped < 0 ? 32768 : 32767), true);
            offset += 2;
        }
    }
    return view.buffer;
}

export function createSpeechDetector(onSpeech, onUtterance) {
    let preRoll = [];
    let utterance = null;
    let loudFrames = 0;
    let quietFrames = 0;

    return (frame) => {
        const energy = frame.reduce((sum, sample) => sum + sample * sample, 0);
        const voiced = Math.sqrt(energy / frame.length) >= SPEECH_LEVEL;
        if (!utterance) {
            preRoll.push(frame);
            if (preRoll.length > 10) preRoll.shift();
            loudFrames = voiced ? loudFrames + 1 : 0;
            if (loudFrames < START_FRAMES) return;
            utterance = preRoll;
            preRoll = [];
            onSpeech();
            return;
        }
        utterance.push(frame);
        quietFrames = voiced ? 0 : quietFrames + 1;
        if (quietFrames < END_FRAMES && utterance.length < MAX_FRAMES) return;
        const completed = utterance.slice(0, utterance.length - Math.max(0, quietFrames - 5));
        utterance = null;
        loudFrames = 0;
        quietFrames = 0;
        onUtterance(waveFromFrames(completed));
    };
}

export function supportsCookingVoice() {
    return typeof window !== 'undefined' && Boolean(window.AudioContext && window.AudioWorkletNode
        && window.speechSynthesis && navigator.mediaDevices?.getUserMedia);
}

export async function openCookingVoiceCapture(signal, onSpeech, onUtterance) {
    const context = new AudioContext({ sampleRate: SAMPLE_RATE });
    let stream;
    let source;
    let node;
    const close = () => {
        if (node) {
            node.port.onmessage = null;
            node.disconnect();
        }
        source?.disconnect();
        stream?.getTracks().forEach(track => track.stop());
        if (context.state !== 'closed') void context.close().catch(() => {});
    };
    signal.addEventListener('abort', close, { once: true });
    try {
        const resumed = context.resume();
        void resumed.catch(() => {});
        stream = await navigator.mediaDevices.getUserMedia({
            audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true, autoGainControl: false },
        });
        signal.throwIfAborted();
        await resumed;
        await context.audioWorklet.addModule('/voice-capture.js');
        signal.throwIfAborted();
        if (context.sampleRate !== SAMPLE_RATE) throw new Error('Unsupported sample rate');
        source = context.createMediaStreamSource(stream);
        node = new AudioWorkletNode(context, 'salus-voice-capture');
        const detect = createSpeechDetector(onSpeech, onUtterance);
        node.port.onmessage = (event) => {
            if (!signal.aborted) detect(event.data);
        };
        source.connect(node);
        node.connect(context.destination);
    } catch (error) {
        close();
        throw error;
    }
}
