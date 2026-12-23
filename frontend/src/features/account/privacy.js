export const PRIVACY_CONTACT = 'seungmin6385@gmail.com';

export const CONSENT_LABELS = {
  TERMS: '서비스 이용약관',
  PRIVACY: '개인정보 수집·이용',
  HEALTH_INFO: '건강정보 수집·이용',
  AGE_OVER_14: '만 14세 이상 확인',
};

const validVersion = value => typeof value === 'string' && value.trim() !== '';
const validDate = value => {
  if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const date = new Date(value + 'T00:00:00Z');
  return Number.isFinite(date.getTime()) && date.toISOString().slice(0, 10) === value;
};

export function readConsentHistory(data) {
  const { versions, agreements } = data || {};
  const types = Object.keys(CONSENT_LABELS);
  if (!versions || !types.every(type => validVersion(versions[type])) || !Array.isArray(agreements)) return null;
  const previous = [];
  const dates = new Map();
  const seen = new Set();
  for (const row of agreements) {
    if (!types.includes(row?.type) || !validVersion(row.version) || !validDate(row.agreedOn)) return null;
    const key = row.type + '/' + row.version;
    if (seen.has(key)) return null;
    seen.add(key);
    if (versions[row.type] === row.version) dates.set(row.type, row.agreedOn);
    else previous.push(row);
  }
  return {
    current: types.map(type => ({ type, version: versions[type], agreedOn: dates.get(type) })),
    previous,
  };
}

export function readSummary(data, fields) {
  if (!data || !fields.every(([key]) => Number.isSafeInteger(data[key]) && data[key] >= 0)) return null;
  return data;
}

// 메일은 사용자가 검토한 뒤 보낸다. 계정·건강·인증 정보는 넣지 않는다.
export function privacyMail(action) {
  const subject = { export: '내 데이터 내보내기 요청', withdraw: '필수 동의 철회 문의' }[action];
  if (typeof subject !== 'string') throw new Error('Unknown request');
  return 'mailto:' + PRIVACY_CONTACT + '?subject=' + encodeURIComponent('[Salus] ' + subject);
}
