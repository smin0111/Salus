import { Platform } from 'react-native';
import SafeStorage from './storage';

const REQUEST_ID = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
const writes = new Map();

export async function readFeedShareAttempt(key) {
    await writes.get(key);
    try {
        const attempt = await readStoredAttempt(key);
        if (!Number.isSafeInteger(attempt?.version) || attempt.version < 0) return null;

        if (Number.isSafeInteger(attempt.postId) && attempt.postId > 0) {
            return { status: 'posted', version: attempt.version, postId: attempt.postId };
        }
        if (typeof attempt.requestId === 'string' && REQUEST_ID.test(attempt.requestId)
            && (attempt.note === null || (typeof attempt.note === 'string' && attempt.note.length <= 500))) {
            return { status: 'pending', version: attempt.version, requestId: attempt.requestId, note: attempt.note };
        }
    } catch {
        // 현재 화면에서는 메모리의 공유 상태를 계속 사용합니다.
    }
    return null;
}

async function readStoredAttempt(key) {
    const raw = Platform.OS === 'web' ? window.sessionStorage.getItem(key) : await SafeStorage.getItem(key);
    return raw ? JSON.parse(raw) : null;
}

export async function saveFeedShareAttempt(key, attempt, expectedRequestId) {
    const previous = writes.get(key);
    const write = (async () => {
        await previous;
        try {
            if (expectedRequestId && (await readStoredAttempt(key))?.requestId !== expectedRequestId) return;
            if (!attempt?.requestId && !attempt?.postId) {
                if (Platform.OS === 'web') window.sessionStorage.removeItem(key);
                else await SafeStorage.removeItem(key);
                return;
            }
            const { version, postId, requestId, note } = attempt;
            const value = JSON.stringify(postId ? { version, postId } : { version, requestId, note });
            if (Platform.OS === 'web') window.sessionStorage.setItem(key, value);
            else await SafeStorage.setItem(key, value);
        } catch {
            // 저장소를 쓸 수 없어도 열린 화면에서 같은 요청으로 다시 확인할 수 있습니다.
        }
    })();
    writes.set(key, write);
    await write;
    if (writes.get(key) === write) writes.delete(key);
}
