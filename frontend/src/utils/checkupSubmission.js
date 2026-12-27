import { Platform } from 'react-native';
import SafeStorage from './storage';

const REQUEST_ID = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;

export async function readCheckupSubmission(owner) {
  const key = `salus.checkupSubmission.${owner}`;
  try {
    const id = Platform.OS === 'web' ? window.sessionStorage.getItem(key) : await SafeStorage.getItem(key);
    return id && REQUEST_ID.test(id) ? id : null;
  } catch {
    return null;
  }
}

export async function writeCheckupSubmission(owner, requestId, expectedId) {
  const key = `salus.checkupSubmission.${owner}`;
  try {
    if (expectedId && await readCheckupSubmission(owner) !== expectedId) return;
    if (Platform.OS === 'web') {
      if (requestId) window.sessionStorage.setItem(key, requestId);
      else window.sessionStorage.removeItem(key);
    } else if (requestId) {
      await SafeStorage.setItem(key, requestId);
    } else {
      await SafeStorage.removeItem(key);
    }
  } catch {
    // 현재 화면에서는 메모리의 요청 번호로 계속 확인할 수 있습니다.
  }
}
