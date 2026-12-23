export function createChatStream(onDelta) {
    let consumed = 0;
    let pending = '';
    let reply;
    let failure;

    const read = body => {
        pending += body.slice(consumed);
        consumed = body.length;
        const packets = pending.split(/\r?\n\r?\n/);
        pending = packets.pop();
        for (const packet of packets) {
            if (reply || failure) break;
            let event;
            const payload = [];
            for (const line of packet.split(/\r?\n/)) {
                if (line.startsWith('event:')) event = line.slice(6).trim();
                if (line.startsWith('data:')) payload.push(line.slice(5).trimStart());
            }
            if (!['delta', 'done', 'error'].includes(event)) continue;
            try {
                const data = JSON.parse(payload.join('\n'));
                if (event === 'delta' && typeof data?.text === 'string') onDelta(data.text);
                if (event === 'done' && typeof data?.reply === 'string') reply = data;
                if (event === 'error') failure = data?.message || '답변을 끝까지 받지 못했어요.';
            } catch {
                failure = '답변을 읽는 중 문제가 생겼어요.';
            }
        }
    };

    return {
        read,
        finish(body) {
            read(body);
            if (!reply) throw new Error(failure || '연결이 끊겨 답변을 끝까지 받지 못했어요.');
            return reply;
        },
    };
}

export function parseChatHttpBody(body, headers) {
    if (typeof body === 'string' && /application\/(?:[^;]+\+)?json\b/i.test(headers?.['content-type'] ?? '')) {
        try { return JSON.parse(body); } catch { return body; }
    }
    return body;
}
