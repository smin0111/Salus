import apiClient, { authHeaders } from './client';

// 가장 최근 건강검진 결과 조회(기록이 없으면 204 응답)
export const getLatestHealthCheckup = (token, generation) => apiClient.get('/health-checkups/latest', {
  headers: authHeaders(token), _salusAuthGeneration: generation,
});
// 최근 검진 결과 기반 식단 분석 조회
export const getHealthCheckupAnalysis = (token, generation) => apiClient.get('/health-checkups/analysis', {
  headers: authHeaders(token), _salusAuthGeneration: generation,
});
// 건강검진 결과 저장
export const saveHealthCheckup = (payload, token, requestId, generation) => apiClient.post('/health-checkups', payload, {
  _salusAuthGeneration: generation,
  headers: { ...authHeaders(token), 'Idempotency-Key': requestId },
});
// 저장 응답을 받지 못했을 때 요청 번호로 저장 여부만 확인합니다.
export const getCheckupSubmission = (token, requestId, generation) => apiClient.get('/health-checkups/submission', {
  _salusAuthGeneration: generation,
  headers: { ...authHeaders(token), 'Idempotency-Key': requestId },
});
