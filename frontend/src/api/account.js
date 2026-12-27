import apiClient, { authHeaders } from './client';

const member = (token, generation, signal) => ({
  headers: authHeaders(token), _salusAuthGeneration: generation, signal,
});

// 대화에서 저장한 조리 기억. before를 넘기면 그보다 오래된 기록을 이어 읽습니다.
export const getCookingMemories = (token, generation, signal, before) =>
  apiClient.get('/users/me/cooking-memories', { ...member(token, generation, signal), params: before ? { before } : undefined });
export const deleteCookingMemory = (id, token, generation) =>
  apiClient.delete('/users/me/cooking-memories/' + id, member(token, generation));

export const getPaymentOrders = (token, generation, signal) =>
  apiClient.get('/payments/orders', member(token, generation, signal));
