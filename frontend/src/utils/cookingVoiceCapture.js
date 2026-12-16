const SAMPLE_RATE = 16000;
const START_FRAMES = 6;
const END_FRAMES = 24;
const MAX_FRAMES = 400;
const MIN_SPEECH_LEVEL = 0.009;
const STEADY_NOISE_FRAMES = 10;
const FIRST_PREVIEW_FRAMES = 50;
const PREVIEW_INTERVAL_FRAMES = 90;
const AUDIO_SETUP_TIMEOUT = 8000;
const ECHO_TAIL_FRAMES = 6;
const INTERRUPT_CHECK_FRAMES = 5;
const INTERRUPT_VOICED_FRAMES = 3;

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

export function createSpeechDetector(onSpeech, onUtterance, onPreview, playback) {
    let preRoll = [];
    let utterance = null;
    let ambientLevel = null;
    const onsetLevels = [];
    let quietFrames = 0;
    let nextPreviewFrame = FIRST_PREVIEW_FRAMES;
    let probe = null;
    let fromPlayback = false;
    let wasPlaying = false;
    let tail = 0;
    let echoLevel = 0;

    const begin = (interrupted) => {
        utterance = preRoll;
        fromPlayback = interrupted;
        quietFrames = 0;
        nextPreviewFrame = FIRST_PREVIEW_FRAMES;
        preRoll = [];
        onsetLevels.length = 0;
        onSpeech();
    };

    return (frame) => {
        const energy = frame.reduce((sum, sample) => sum + sample * sample, 0);
        const level = Math.sqrt(energy / frame.length);
        ambientLevel ??= level;
        const playing = playback?.isPlaying() ?? false;
        if (wasPlaying && !playing) tail = ECHO_TAIL_FRAMES;
        wasPlaying = playing;
        const threshold = utterance
            ? Math.max(0.006, ambientLevel * 1.3, ambientLevel + 0.002)
            : Math.max(MIN_SPEECH_LEVEL, ambientLevel * 1.65, ambientLevel + 0.004);
        const voiced = level >= threshold;
        if (!utterance) {
            if (probe) {
                probe.frames++;
                preRoll.push(frame);
                if (probe.frames <= ECHO_TAIL_FRAMES) return;
                if (voiced) probe.voiced++;
                if (probe.voiced >= INTERRUPT_VOICED_FRAMES) {
                    probe = null;
                    tail = 0;
                    begin(true);
                } else if (probe.frames >= ECHO_TAIL_FRAMES + INTERRUPT_CHECK_FRAMES) {
                    echoLevel = Math.max(echoLevel, probe.level);
                    probe = null;
                    preRoll = [];
                    onsetLevels.length = 0;
                    playback.resume();
                }
                return;
            }
            // Keep a speaker's trailing sound out of a new turn when a reply ends naturally.
            if (!playing && tail > 0) {
                tail--;
                preRoll = [];
                onsetLevels.length = 0;
                return;
            }
            if (!playing) echoLevel = 0;
            preRoll.push(frame);
            if (preRoll.length > 10) preRoll.shift();
            if (!voiced) {
                onsetLevels.length = 0;
                if (playing) echoLevel *= 0.998;
                else ambientLevel += (level - ambientLevel) * (level < ambientLevel ? 0.18 : 0.025);
                return;
            }
            onsetLevels.push(level);
            if (onsetLevels.length < START_FRAMES) return;
            const highest = Math.max(...onsetLevels);
            const lowest = Math.min(...onsetLevels);
            // A fan switching on raises the energy, but stays at nearly the same level.
            if (highest - lowest < Math.max(0.002, highest * 0.13)) {
                if (onsetLevels.length >= STEADY_NOISE_FRAMES) {
                    ambientLevel = lowest;
                    onsetLevels.length = 0;
                }
                return;
            }
            if (playing) {
                if (highest < echoLevel * 1.1) {
                    onsetLevels.shift();
                    return;
                }
                probe = { frames: 0, voiced: 0, level: highest };
                playback.pause();
            } else {
                begin(false);
            }
            return;
        }
        utterance.push(frame);
        quietFrames = voiced ? 0 : quietFrames + 1;
        if (onPreview && voiced && utterance.length >= nextPreviewFrame && utterance.length < MAX_FRAMES) {
            nextPreviewFrame = utterance.length + PREVIEW_INTERVAL_FRAMES;
            onPreview(waveFromFrames(utterance), fromPlayback);
        }
        if (quietFrames < END_FRAMES && utterance.length < MAX_FRAMES) return;
        const completed = utterance.slice(0, utterance.length - Math.max(0, quietFrames - 5));
        utterance = null;
        quietFrames = 0;
        onUtterance(waveFromFrames(completed), fromPlayback);
    };
}

export function supportsCookingVoice() {
    return typeof window !== 'undefined' && Boolean(window.AudioContext && window.AudioWorkletNode
        && window.speechSynthesis && navigator.mediaDevices?.getUserMedia);
}

async function waitForAudioSetup(setup, signal) {
    let deadline;
    let abort;
    try {
        await Promise.race([setup, new Promise((_, reject) => {
            abort = () => reject(signal.reason);
            signal.addEventListener('abort', abort, { once: true });
            deadline = setTimeout(() => reject(new DOMException('Audio setup timed out', 'TimeoutError')), AUDIO_SETUP_TIMEOUT);
        })]);
    } finally {
        clearTimeout(deadline);
        signal.removeEventListener('abort', abort);
    }
}

export async function openCookingVoiceCapture(signal, onSpeech, onUtterance, onPreview, onDisconnect, playback) {
    signal.throwIfAborted();
    const context = new AudioContext();
    let tracks = [];
    let source;
    let node;
    let closingContext = false;
    const disconnect = () => {
        if (signal.aborted) return;
        close();
        onDisconnect?.();
    };
    const close = () => {
        if (node) {
            node.port.onmessage = null;
            node.onprocessorerror = null;
            node.disconnect();
            node = null;
        }
        source?.disconnect();
        source = null;
        for (const track of tracks) {
            track.removeEventListener('ended', disconnect);
            track.stop();
        }
        tracks = [];
        if (!closingContext && context.state !== 'closed') {
            closingContext = true;
            void context.close().catch(() => {});
        }
    };
    signal.addEventListener('abort', close, { once: true });
    try {
        const resumed = context.resume();
        void resumed.catch(() => {});
        const audio = { channelCount: 1, echoCancellation: true, noiseSuppression: true, autoGainControl: false };
        const stream = await navigator.mediaDevices.getUserMedia({ audio });
        tracks = stream.getTracks();
        signal.throwIfAborted();
        const track = stream.getAudioTracks?.()[0];
        if (track?.getCapabilities?.().echoCancellation?.includes?.('all')) {
            await track.applyConstraints({ ...audio, echoCancellation: { ideal: 'all' } }).catch(() => {});
            signal.throwIfAborted();
        }
        await waitForAudioSetup(resumed.then(() => {
            if (!closingContext) return context.audioWorklet.addModule('/voice-capture.js?pcm=2');
        }), signal);
        signal.throwIfAborted();
        if (tracks.every(track => track.readyState === 'ended')) {
            throw new DOMException('Audio input disconnected', 'NotReadableError');
        }
        source = context.createMediaStreamSource(stream);
        node = new AudioWorkletNode(context, 'salus-voice-capture');
        const detect = createSpeechDetector(onSpeech, onUtterance, onPreview, playback);
        node.port.onmessage = (event) => {
            if (!signal.aborted) detect(event.data);
        };
        node.onprocessorerror = disconnect;
        tracks.forEach(track => track.addEventListener('ended', disconnect));
        source.connect(node);
        node.connect(context.destination);
    } catch (error) {
        signal.removeEventListener('abort', close);
        close();
        throw error;
    }
}
