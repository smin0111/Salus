const SENTENCE_END = /[!?。！？]+|\.(?=\s|$)|\n/g;
const BOUNDARY_GRACE_MS = 180;
const MARKDOWN_LINK = /!?\[([^\]\r\n]+)\]\((?:<[^>\r\n]+>|[^()\s]*(?:\([^()\r\n]*\)[^()\s]*)*)(?:[ \t]+"[^"\r\n]*")?\)/g;
const WEB_ADDRESS = /<https?:\/\/[^>\s]+>|\(https?:\/\/[^()\s]+\)|https?:\/\/[^\s<>]+/gi;

export function formatSpokenReply(text) {
    let removedAddress = false;
    const formatted = text
        .replace(MARKDOWN_LINK, '$1')
        .replace(WEB_ADDRESS, address => {
            removedAddress = true;
            return address.match(/[.!?。！？,;:]+$/)?.[0] ?? '';
        })
        .replace(/^[ \t]*(?:#{1,6}|>|[-*+•])[ \t]+/gm, '')
        .replace(/^[ \t]*(\d{1,3})[.)][ \t]+/gm, '$1번 ')
        .replace(/\*\*|__|`/g, '')
        .split('\n')
        .map(line => line.trim())
        .filter(line => line && !/^[.!?。！？,;:]+$|^[-*_]{3,}$/.test(line))
        .filter(line => !removedAddress || !/^출처[:：]$/.test(line))
        .join('\n');
    return formatted || (removedAddress ? '링크는 채팅에서 확인할 수 있어요.' : '');
}

export function voiceCaptionSegments(text) {
    const segments = [];
    let start = 0;
    for (const boundary of text.matchAll(SENTENCE_END)) {
        const end = boundary.index + boundary[0].length;
        const segment = text.slice(start, end);
        if (segment.trim()) {
            segments.push(segment);
            start = end;
        }
    }
    if (text.slice(start).trim()) segments.push(text.slice(start));
    return segments;
}

export function playVoiceCaptions(text, { speech, createUtterance, signal, onCaption, onComplete }) {
    if (signal.aborted) return;
    const spokenText = formatSpokenReply(text);
    const segments = voiceCaptionSegments(spokenText);
    let index = 0;
    let spoken = '';
    let fallback;
    const cancel = () => {
        clearTimeout(fallback);
        speech.cancel();
    };
    signal.addEventListener('abort', cancel, { once: true });

    const next = () => {
        if (signal.aborted) return;
        if (index >= segments.length) {
            signal.removeEventListener('abort', cancel);
            onComplete?.();
            return;
        }
        const segment = segments[index++];
        const sequence = index;
        const sentence = segment.trim();
        const leadingSpace = segment.slice(0, segment.length - segment.trimStart().length);
        const utterance = createUtterance(sentence);
        let revealed = 0;
        let done = false;
        const isCurrent = () => !done && sequence === index && !signal.aborted;
        const reveal = end => {
            if (!isCurrent() || end <= revealed) return;
            revealed = end;
            onCaption((spoken + leadingSpace + sentence.slice(0, end)).trim());
        };
        utterance.onstart = () => {
            if (!isCurrent() || revealed) return;
            reveal(sentence.match(/^\S+/)[0].length);
            // Some system voices only emit start and end. Keep their active sentence readable.
            fallback = setTimeout(() => reveal(sentence.length), BOUNDARY_GRACE_MS);
        };
        utterance.onboundary = ({ name, charIndex, charLength }) => {
            if (!isCurrent() || name !== 'word' || !Number.isInteger(charIndex)
                || charIndex < 0 || charIndex >= sentence.length) return;
            const length = charLength > 0 ? charLength : sentence.slice(charIndex).match(/^\S+/)?.[0].length;
            if (!length) return;
            clearTimeout(fallback);
            reveal(Math.min(sentence.length, charIndex + length));
        };
        utterance.onend = () => {
            if (!isCurrent()) return;
            clearTimeout(fallback);
            reveal(sentence.length);
            done = true;
            spoken += segment;
            next();
        };
        utterance.onerror = () => {
            if (!isCurrent()) return;
            done = true;
            clearTimeout(fallback);
            signal.removeEventListener('abort', cancel);
            onCaption(spokenText);
            onComplete?.();
        };
        try {
            speech.speak(utterance);
        } catch {
            utterance.onerror();
        }
    };
    next();
}

export function createVoiceCaptionQueue({ play, signal, onCaption, onComplete }) {
    const pending = [];
    let accepted = '';
    let playing = false;
    let closed = false;

    const next = () => {
        if (signal.aborted || playing) return;
        const chunk = pending.shift();
        if (!chunk) {
            if (closed) onComplete();
            return;
        }
        playing = true;
        play(chunk, {
            onCaption: caption => {
                if (!signal.aborted) onCaption(caption);
            },
            onComplete: () => {
                if (signal.aborted) return;
                playing = false;
                next();
            },
        });
    };

    const push = text => {
        if (closed || signal.aborted) return;
        const normalized = formatSpokenReply(text).replace(/\s+/g, ' ').trim();
        if (!normalized) return;
        accepted = [accepted, normalized].filter(Boolean).join(' ');
        // Keep the original line breaks for pauses between headings, ingredients and steps.
        pending.push(text);
        next();
    };

    return {
        push,
        finish(text) {
            if (closed || signal.aborted) return;
            const final = formatSpokenReply(text);
            const comparison = final.replace(/\s+/g, ' ').trim();
            if (!accepted) push(text);
            else if (comparison.startsWith(`${accepted} `)) {
                // Consume the accepted words in the formatted reply while preserving line breaks in the rest.
                const words = [...final.matchAll(/\S+/g)];
                const suffixStart = words[accepted.split(' ').length].index;
                push(final.slice(suffixStart));
            } else if (comparison && comparison !== accepted) {
                pending.length = 0;
                push(`최종 답변을 다시 정리할게요. ${final}`);
            }
            closed = true;
            next();
        },
    };
}
