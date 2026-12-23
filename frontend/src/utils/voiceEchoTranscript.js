const ECHO_WINDOW_MS = 2400;
const MIN_ECHO_CHARACTERS = 7;

const normalize = text => text.normalize('NFC').toLowerCase().replace(/[^\p{L}\p{N}]/gu, '');

export function createVoiceEchoTranscript() {
    let recent = [];

    return {
        mark(text, now) {
            const normalized = normalize(text);
            recent = recent.filter(entry => now - entry.at < ECHO_WINDOW_MS);
            if (recent.at(-1)?.text === normalized) recent.pop();
            recent.push({ text: normalized, at: now });
            if (recent.length > 4) recent.shift();
        },
        snapshot(now) {
            const spoken = recent
                .filter(entry => now - entry.at < ECHO_WINDOW_MS)
                .map(entry => entry.text)
                .join('');
            return text => {
                const candidate = normalize(text);
                return candidate.length >= MIN_ECHO_CHARACTERS && spoken.includes(candidate);
            };
        },
    };
}
