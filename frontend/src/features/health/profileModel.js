// 건강 프로필 화면에서 쓰는 섹션 정의와 값 정리 함수 모음입니다.

// 건강 프로필의 항목 키(백엔드 HealthProfileDto 필드 이름과 같음)
export const PROFILE_KEYS = ['allergies', 'chronicConditions', 'dietaryRestrictions', 'medications', 'goals'];

// 항목당 최대 개수와 최대 글자 수(백엔드 검증 기준과 같음)
export const MAX_PROFILE_ITEMS = 30;
export const MAX_PROFILE_ITEM_LENGTH = 80;

// 화면에 표시할 섹션 정보(제목, 아이콘, 강조 색 톤, 설명 문구)
export const PROFILE_SECTIONS = [
  {
    key: 'allergies',
    // 빈 칸에서 먼저 보여 줄 대표 후보(국내 표시 대상 중 흔한 것)
    popular: ['우유', '달걀', '땅콩', '새우', '밀', '대두'],
    // 후보를 찾기 위한 다른 표기입니다. 검색에만 쓰고 저장값·알레르기 판정에는 쓰지 않습니다(판정은 서버 사전).
    aliases: { 달걀: ['계란'], 쇠고기: ['소고기'], 대두: ['콩', '메주콩'], 참깨: ['깨'], 우유: ['밀크', '유제품'], 땅콩: ['피넛'], 게: ['꽃게', '대게'], 돼지고기: ['돼지', '돈육'], 닭고기: ['닭'] },
    suggestions: ['바나나', '바질', '해바라기씨', '메밀', '밀', '땅콩', '호두', '잣', '아몬드', '캐슈넛', '대두', '참깨', '우유', '달걀', '새우', '게', '오징어', '굴', '전복', '홍합', '고등어', '연어', '복숭아', '토마토', '키위', '사과', '쇠고기', '돼지고기', '닭고기'],
    number: '01',
    title: '알레르기',
    shortTitle: '알레르기',
    icon: 'warning-outline',
    tone: 'critical',
    description: '반드시 제외해야 할 식품과 재료를 등록하세요.',
    helper: '추천 재료와 조리 단계에서 우선 확인합니다.',
  },
  {
    key: 'chronicConditions',
    suggestions: ['고혈압', '저혈압', '당뇨병', '이상지질혈증', '천식', '빈혈', '역류성식도염', '지방간'],
    number: '02',
    title: '건강 상태',
    shortTitle: '건강 상태',
    icon: 'medkit-outline',
    tone: 'caution',
    description: '식단 선택에 참고할 만성질환이나 건강 상태를 적어주세요.',
    helper: '질환명을 바탕으로 조리법과 영양 구성을 조정합니다.',
  },
  {
    key: 'dietaryRestrictions',
    suggestions: ['저염식', '저당식', '채식', '비건', '페스코 채식', '글루텐 제한', '유제품 제한'],
    number: '03',
    title: '식단 제한',
    shortTitle: '식단 제한',
    icon: 'nutrition-outline',
    tone: 'positive',
    description: '채식, 저염식처럼 평소 지키는 식사 원칙을 등록하세요.',
    helper: '선호가 아니라 계속 유지할 제한 조건으로 반영합니다.',
  },
  {
    key: 'medications',
    suggestions: ['메트포르민', '아토르바스타틴', '로수바스타틴', '암로디핀', '레보티록신', '와파린', '아스피린'],
    number: '04',
    title: '복용 중인 약',
    shortTitle: '복용약',
    icon: 'medical-outline',
    tone: 'info',
    description: '현재 복용 중인 약 이름을 정확히 적어주세요.',
    helper: '음식·약물 상호작용 가능성을 확인하는 단서로 사용합니다.',
  },
  {
    key: 'goals',
    suggestions: ['규칙적인 식사', '체중 관리', '단백질 섭취 늘리기', '채소 섭취 늘리기', '나트륨 섭취 줄이기', '수분 섭취 늘리기'],
    number: '05',
    title: '건강 목표',
    shortTitle: '건강 목표',
    icon: 'flag-outline',
    tone: 'accent',
    description: '체중 관리, 단백질 섭취처럼 원하는 방향을 등록하세요.',
    helper: '안전 조건을 지킨 범위 안에서 추천 우선순위를 조정합니다.',
  },
];

// 문자열 목록의 공백을 정리하고, 빈 값과 대소문자만 다른 중복 값을 제거합니다.
export const compactStringList = values => {
  if (!Array.isArray(values)) return [];
  const seen = new Set();
  return values
    .map(value => (typeof value === 'string' ? value.replace(/\s+/g, ' ').trim() : ''))
    .filter(Boolean)
    .filter(value => {
      const key = value.toLocaleLowerCase('ko-KR');
      if (seen.has(key)) return false;
      seen.add(key);
      return true;
    });
};

// 프로필의 모든 항목을 정리된 목록으로 바꿉니다(없는 항목은 빈 배열).
export const normalizeHealthProfile = (profile = {}) => PROFILE_KEYS.reduce((next, key) => {
  next[key] = compactStringList(profile[key]);
  return next;
}, {});

// 입력 완료된 섹션 수, 전체 항목 수, 진행률(0~1)을 계산합니다.
export const getProfileStats = profile => {
  const normalized = normalizeHealthProfile(profile);
  const completedSections = PROFILE_KEYS.filter(key => normalized[key].length > 0).length;
  const totalItems = PROFILE_KEYS.reduce((sum, key) => sum + normalized[key].length, 0);
  return {
    completedSections,
    totalSections: PROFILE_KEYS.length,
    totalItems,
    progress: completedSections / PROFILE_KEYS.length,
  };
};

// ---- 후보 검색(초성·띄어쓰기·다른 표기) ----
const CHOSUNG = ['ㄱ', 'ㄲ', 'ㄴ', 'ㄷ', 'ㄸ', 'ㄹ', 'ㅁ', 'ㅂ', 'ㅃ', 'ㅅ', 'ㅆ', 'ㅇ', 'ㅈ', 'ㅉ', 'ㅊ', 'ㅋ', 'ㅌ', 'ㅍ', 'ㅎ'];
const squash = text => (text || '').replace(/\s+/g, '').toLocaleLowerCase('ko-KR');

// "ㄸㅋ", "ㅅ ㅇ"처럼 자음·모음 낱자만 있는 글자는 검색어일 뿐 항목 이름이 아닙니다.
// "땅ㅋ"처럼 조합이 덜 끝난 낱자가 섞인 값도 항목 이름으로 보지 않습니다.
export const hasLooseJamo = text => /[ㄱ-ㅎㅏ-ㅣ]/.test(text || '');

export const isJamoOnly = text => /^[\sㄱ-ㅎㅏ-ㅣ]+$/.test(text || '') && /[ㄱ-ㅎㅏ-ㅣ]/.test(text || '');

export const toChosung = text => Array.from(text || '').map(char => {
  const code = char.charCodeAt(0) - 0xac00;
  return code >= 0 && code <= 11171 ? CHOSUNG[Math.floor(code / 588)] : char;
}).join('');

// 이미 고른 항목은 빼고, 검색어와 맞는 후보를 돌려줍니다. 검색어가 비면 대표 후보(없으면 앞쪽 후보)입니다.
export const searchSuggestions = (section, rawQuery, existing = []) => {
  const taken = new Set(existing.map(item => item.toLocaleLowerCase('ko-KR')));
  const pool = (section.suggestions || []).filter(item => !taken.has(item.toLocaleLowerCase('ko-KR')));
  const query = squash(rawQuery);
  if (!query) {
    const popular = (section.popular || []).filter(item => pool.includes(item));
    return popular.length ? popular : pool.slice(0, 6);
  }
  const consonantsOnly = /^[ㄱ-ㅎ]+$/.test(query);
  const key = name => (consonantsOnly ? squash(toChosung(name)) : squash(name));
  // 정확히 같음 → 앞부분 같음 → 중간 포함 → 다른 표기 순. 다른 표기는 완전히 같거나 두 글자 이상 앞부분이 같을 때만 봅니다
  // ("밀"에 밀크(우유)가 끼면 알레르기를 잘못 고르기 쉬움).
  const score = item => {
    const own = key(item);
    if (own === query) return 0;
    if (own.startsWith(query)) return 1;
    if (own.includes(query)) return 2;
    const aliases = ((section.aliases || {})[item] || []).map(key);
    if (aliases.some(alias => alias === query || (query.length >= 2 && alias.startsWith(query)))) return 3;
    return -1;
  };
  return pool.map((item, index) => ({ item, index, rank: score(item) }))
    .filter(entry => entry.rank >= 0)
    .sort((left, right) => left.rank - right.rank || left.index - right.index)
    .map(entry => entry.item);
};

export const readProfileResponse = data => {
  const complete = PROFILE_SECTIONS.every(section => (
    Array.isArray(data?.[section.key]) && data[section.key].every(item => typeof item === 'string' && item.trim().length > 0)
  ));
  if (!complete) throw new Error('건강 정보 응답을 확인하지 못했어요. 다시 불러온 뒤 시도해 주세요.');
  return Object.fromEntries(PROFILE_SECTIONS.map(({ key }) => [key, data[key]]));
};
