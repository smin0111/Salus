import apiClient, { authHeaders } from './client';

// 가장 최근 건강검진 결과 조회(기록이 없으면 204 응답)
export const getLatestHealthCheckup = token => apiClient.get('/health-checkups/latest', { headers: authHeaders(token) });
// 최근 검진 결과 기반 식단 분석 조회
export const getHealthCheckupAnalysis = token => apiClient.get('/health-checkups/analysis', { headers: authHeaders(token) });
// 건강검진 결과 저장
export const saveHealthCheckup = (payload, token, requestId) => apiClient.post('/health-checkups', payload, {
  headers: { ...authHeaders(token), 'Idempotency-Key': requestId },
});
// 저장 응답을 받지 못했을 때 요청 번호로 저장 여부만 확인합니다.
export const getCheckupSubmission = (token, requestId) => apiClient.get('/health-checkups/submission', {
  headers: { ...authHeaders(token), 'Idempotency-Key': requestId },
});
