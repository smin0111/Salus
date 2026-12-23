export const emailKey = value => value.trim().toLowerCase();

export const secondsLeft = (deadline, now) => Math.max(0, Math.ceil(((deadline || 0) - now) / 1000));

export function passwordIssue(password, confirmation, email = '') {
  if (password.length < 8) return '비밀번호는 8자 이상이어야 해요.';
  // React Native 환경에서도 같은 UTF-8 길이를 계산한다.
  let bytes = 0;
  for (const c of password) {
    const n = c.codePointAt(0);
    bytes += n < 128 ? 1 : n < 2048 ? 2 : n < 65536 ? 3 : 4;
  }
  if (bytes > 72) return '비밀번호는 영문 72자 또는 한글 24자 이내로 입력해 주세요.';
  if (!password.trim() || new Set(password.split('')).size < 4) return '서로 다른 문자를 4개 이상 사용해 주세요.';
  const normalized = emailKey(email);
  if (normalized && [normalized, normalized.split('@')[0]].includes(password.toLowerCase())) {
    return '이메일과 다른 비밀번호를 입력해 주세요.';
  }
  return password !== confirmation ? '비밀번호 확인이 맞지 않아요.' : '';
}

export function remainingMethods(methods, target, allowed) {
  return methods.map(method => method.provider)
    .filter(provider => provider !== target && (provider === 'EMAIL' || allowed.includes(provider)));
}

export function consentReady(data, versions) {
  return data?.required === false && Object.entries(versions).every(([key, version]) =>
    !!version && data.versions?.[key] === version);
}
