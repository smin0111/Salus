const INLINE = /(?:\*\*([^*\n]+)\*\*|__([^_\n]+)__|`([^`\n]+)`)/g;

function inlineParts(text, partial) {
    const parts = [];
    const plain = value => partial ? value.replace(/\*\*|__|`/g, '') : value;
    let start = 0;
    for (const match of text.matchAll(INLINE)) {
        if (match.index > start) parts.push({ text: plain(text.slice(start, match.index)) });
        parts.push({ text: match[1] ?? match[2] ?? match[3], kind: match[3] ? 'code' : 'strong' });
        start = match.index + match[0].length;
    }
    if (start < text.length) parts.push({ text: plain(text.slice(start)) });
    return parts.filter(part => part.text);
}

export function parseChatMarkdown(text, partial = false) {
    const lines = (text || '').trim().split(/\r?\n/);
    return lines.flatMap((line, index) => {
        const value = line.trim();
        if (!value) return [];
        const heading = /^#{1,6}\s+(.+)$/.exec(value);
        const ordered = /^(\d{1,3})[.)]\s+(.+)$/.exec(value);
        const bullet = /^[-+*•]\s+(.+)$/.exec(value);
        const quote = /^>\s+(.+)$/.exec(value);
        if (partial && /^(?:#{1,6}|[-+*>]|\d{1,3}[.)])$/.test(value)) return [];
        const kind = heading ? 'heading' : ordered || bullet ? 'list' : quote ? 'quote' : 'paragraph';
        const parts = inlineParts(heading?.[1] ?? ordered?.[2] ?? bullet?.[1] ?? quote?.[1] ?? value,
            partial && index === lines.length - 1);
        if (!parts.length) return [];
        return [{ index, kind, parts, marker: ordered ? `${ordered[1]}.` : bullet ? '•' : null,
            separated: index > 0 && !lines[index - 1].trim() }];
    });
}
