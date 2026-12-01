import * as Crypto from 'expo-crypto';
import SafeStorage from './storage';

const STORAGE_KEY = 'salus.guestSearchId';
const VALID_ID = /^[0-9a-f]{32}$/;
let pending;
let inMemoryId;

function readTabId() {
    try {
        if (typeof window !== 'undefined') {
            const id = window.sessionStorage?.getItem(STORAGE_KEY);
            if (id && VALID_ID.test(id)) return id;
        }
    } catch {
        // 브라우저 저장소를 둘 다 제한해도 열린 화면에서는 같은 번호를 씁니다.
    }
    return null;
}

function rememberInTab(id) {
    try {
        if (typeof window !== 'undefined') window.sessionStorage?.setItem(STORAGE_KEY, id);
    } catch {
        // 메모리에 저장된 번호는 현재 화면에서 계속 사용할 수 있습니다.
    }
}

async function readOrCreateId() {
    try {
        const existing = await SafeStorage.getItem(STORAGE_KEY);
        if (existing && VALID_ID.test(existing)) {
            inMemoryId = existing;
            return existing;
        }
    } catch {
        // 기본 저장소를 읽지 못해도 아래에서 탭 또는 메모리의 번호를 사용합니다.
    }

    if (!inMemoryId) {
        try {
            inMemoryId = readTabId() || Array.from(Crypto.getRandomValues(new Uint8Array(16)),
                byte => byte.toString(16).padStart(2, '0')).join('');
        } catch {
            return null;
        }
    }

    try {
        await SafeStorage.setItem(STORAGE_KEY, inMemoryId);
        const saved = await SafeStorage.getItem(STORAGE_KEY);
        if (saved && VALID_ID.test(saved)) {
            inMemoryId = saved;
            return saved;
        }
    } catch {
        // 쓰기나 확인이 실패한 경우에도 새 번호를 만들지 않습니다.
    }
    rememberInTab(inMemoryId);
    return inMemoryId;
}

export function getGuestSearchId() {
    if (!pending) {
        pending = readOrCreateId().finally(() => { pending = undefined; });
    }
    return pending;
}
