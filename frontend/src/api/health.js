import apiClient, { authHeaders } from './client';

// 건강 프로필(알레르기, 질환, 식단 제한, 복용 약, 목표) 조회
const requestOptions = (token, requestGeneration) => ({
    headers: authHeaders(token),
    _salusAuthGeneration: requestGeneration,
});

export const getHealthProfile = (token, requestGeneration) =>
    apiClient.get('/users/me/health-profile', requestOptions(token, requestGeneration));

// 현재 편집하는 항목만 저장. 같은 항목을 다른 곳에서 바꿨으면 서버가 409로 응답합니다.
export const updateHealthProfileSection = (section, previousItems, items, token, requestGeneration) =>
    apiClient.patch('/users/me/health-profile', { section, previousItems, items }, requestOptions(token, requestGeneration));
