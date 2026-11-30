import * as Crypto from 'expo-crypto';
import SafeStorage from './storage';

const STORAGE_KEY = 'salus.guestSearchId';
const VALID_ID = /^[0-9a-f]{32}$/;
let pending;

async function readOrCreateId() {
    try {
        const existing = await SafeStorage.getItem(STORAGE_KEY);
        if (existing && VALID_ID.test(existing)) return existing;

        const bytes = Crypto.getRandomValues(new Uint8Array(16));
        const id = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');
        await SafeStorage.setItem(STORAGE_KEY, id);
        const saved = await SafeStorage.getItem(STORAGE_KEY);
        return saved && VALID_ID.test(saved) ? saved : null;
    } catch {
        return null;
    }
}

export function getGuestSearchId() {
    if (!pending) {
        pending = readOrCreateId().finally(() => { pending = undefined; });
    }
    return pending;
}
