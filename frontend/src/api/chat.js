import apiClient, { authHeaders } from './client';

// 오늘의 새 요리 찾기 이용량. 게스트는 채팅과 같은 저장소 ID로 셉니다. 웹 검색을 쓰지 않는 서버면 204입니다.
export const getSearchUsage = (token, generation, guestId, signal) => apiClient.get('/chat/usage', {
  headers: { ...authHeaders(token), ...(guestId ? { 'X-Salus-Guest-Id': guestId } : {}) },
  _salusAuthGeneration: generation, signal, timeout: 10000,
});
