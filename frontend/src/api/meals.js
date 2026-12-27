import apiClient, { authHeaders } from './client';

// 내 식단 기록 전체 조회
export const getMealLogs = token => apiClient.get('/meallogs', { headers: authHeaders(token) });
export const editMeal = (body, token, requestGeneration) => apiClient.patch('/meallogs/meal', body, {
  headers: authHeaders(token), _salusAuthGeneration: requestGeneration, timeout: 15000,
});
export const deleteMealSlot = (date, slot, token, requestGeneration, day) => apiClient.delete(
  `/meallogs/${encodeURIComponent(date)}/${encodeURIComponent(slot)}`,
  { headers: authHeaders(token), _salusAuthGeneration: requestGeneration, timeout: 15000,
    params: day && { dayId: day.id, version: day.version } },
);
// 하루 식단 저장. 보낸 끼니만 바뀌고(null인 끼니는 그대로), 상세 정보는 키 단위로 합쳐집니다. AI를 호출하지 않습니다.
export const saveMealLog = (body, token, requestGeneration) => apiClient.post('/meallogs', body, {
  headers: authHeaders(token), _salusAuthGeneration: requestGeneration, timeout: 15000,
});
// 간식 하나 추가·이름 수정·삭제. requestId가 같으면 다시 보내도 한 번만 추가됩니다.
// 수정·삭제는 그사이 목록이 바뀌었으면 409입니다(expectedId·expectedName, 예전 항목은 expectedSnacks(받은 목록 전체)로 확인).
export const addSnackItem = (date, body, token, requestGeneration) => apiClient.post(
  `/meallogs/${encodeURIComponent(date)}/snacks`, body,
  { headers: authHeaders(token), _salusAuthGeneration: requestGeneration, timeout: 15000 },
);
export const updateSnackItem = (date, index, body, token, requestGeneration) => apiClient.patch(
  `/meallogs/${encodeURIComponent(date)}/snacks/${index}`, body,
  { headers: authHeaders(token), _salusAuthGeneration: requestGeneration, timeout: 15000 },
);
export const deleteSnackItem = (date, index, body, token, requestGeneration) => apiClient.delete(
  `/meallogs/${encodeURIComponent(date)}/snacks/${index}`,
  { data: body, headers: authHeaders(token), _salusAuthGeneration: requestGeneration, timeout: 15000 },
);
// 지정한 연/월의 AI 식단 총평 조회
export const getMonthlyMealAnalysis = (year, month, token) => apiClient.get('/meallogs/analysis/monthly', { params: { year, month }, headers: authHeaders(token) });
// 날짜별 활동 기록(AI 사용 여부 포함) 조회
export const getActivities = token => apiClient.get('/activities', { headers: authHeaders(token) });
