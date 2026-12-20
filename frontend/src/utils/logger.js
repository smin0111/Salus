// 개발 모드(__DEV__)에서만 콘솔에 로그를 남깁니다. 운영 빌드에서는 아무것도 출력하지 않습니다.
export const debugLog = (...args) => {
    if (typeof __DEV__ !== 'undefined' && __DEV__) {
        console.log(...args);
    }
};

// 오류 종류는 "...Error" 형태의 클래스 이름만, 오류 코드는 axios·네트워크가 실제로 쓰는 이름만 남깁니다.
// 형태(대문자·접두어·정수)로 거르면 코드 자리에 들어온 임의 값이 그대로 찍힐 수 있어 이름 목록으로 정했습니다.
const SAFE_NAME = /^[A-Za-z]{0,40}Error$/;
const SAFE_CODES = new Set([
    'ERR_NETWORK', 'ERR_BAD_RESPONSE', 'ERR_BAD_REQUEST', 'ERR_CANCELED', 'ERR_BAD_OPTION', 'ERR_BAD_OPTION_VALUE',
    'ERR_FR_TOO_MANY_REDIRECTS', 'ERR_DEPRECATED', 'ERR_NOT_SUPPORT', 'ERR_INVALID_URL',
    'ECONNABORTED', 'ETIMEDOUT', 'ECONNREFUSED', 'ECONNRESET', 'ENOTFOUND',
]);

// 오류 객체를 그대로 찍으면 axios 오류에 요청 헤더(로그인 토큰)·요청 본문(건강 정보)·응답 본문이 함께 나옵니다.
// 로그에는 오류 종류, HTTP 상태, 오류 코드만 남깁니다. 메시지는 원문 일부가 섞일 수 있어 넣지 않습니다.
export const describeError = (error) => {
    if (error == null || typeof error !== 'object') return { kind: error == null ? 'none' : typeof error };
    const summary = { kind: typeof error.name === 'string' && SAFE_NAME.test(error.name) ? error.name : 'Error' };
    const status = error.response?.status;
    if (Number.isInteger(status)) summary.status = status;
    const code = error.code;
    if (typeof code === 'string' && SAFE_CODES.has(code)) summary.code = code;
    return summary;
};

// 운영 빌드에서도 남는 오류 로그. 작업 이름과 describeError 요약만 출력합니다.
export const logError = (label, error) => {
    console.error(label, describeError(error));
};
