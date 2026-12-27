// 레시피 답변에 내 건강 정보가 어떻게 쓰였는지(응답의 personalization)를 화면용 묶음으로 바꿉니다.
const LABELS = {
  allergies: '알레르기',
  chronicConditions: '건강 상태',
  dietaryRestrictions: '식단 제한',
  goals: '건강 목표',
  medications: '복용약',
};

const GROUPS = [
  { use: 'COMPARED', title: '재료와 비교했어요', note: '겹치는 재료가 없어도 안전하다는 뜻은 아니에요. 제품의 원재료 표시도 확인해 주세요.' },
  { use: 'SENT', title: 'AI에 참고로 전달했어요', note: '답변이 지켰는지는 재료를 보고 확인해 주세요.' },
  { use: 'NOT_USED', title: '이 답변에는 쓰지 못했어요', note: '' },
];

const DATE = /^\d{4}-\d{2}-\d{2}$/;

// 형식이 다르면 "확인했다"고 추측하지 않도록 null(표시 안 함)을 돌려줍니다.
export function readPersonalization(data) {
  if (!data || typeof data !== 'object' || !Array.isArray(data.items)) return null;
  const valid = data.items.every(item => LABELS[item?.category] && GROUPS.some(group => group.use === item.use)
    && Array.isArray(item.values) && item.values.length > 0 && item.values.every(value => typeof value === 'string' && value.trim()));
  if (!valid) return null;
  const checkupDate = typeof data.checkupDate === 'string' && DATE.test(data.checkupDate) ? data.checkupDate : null;
  const groups = GROUPS.map(({ use, title, note }) => {
    const items = data.items.filter(item => item.use === use);
    const lines = items.map(item => `${LABELS[item.category]}: ${item.values.join(', ')}`);
    if (use === 'COMPARED' && checkupDate) lines.push(`건강검진 수치: ${checkupDate} 검진`);
    const medication = use === 'NOT_USED' && items.some(item => item.category === 'medications');
    return { use, title, lines, note: medication ? '약과 음식을 함께 먹어도 되는지는 의사나 약사에게 확인해 주세요.' : note };
  }).filter(group => group.lines.length > 0);
  return { profileEmpty: data.profileEmpty === true, checkupUsed: Boolean(checkupDate), groups };
}

// 건강 정보가 비었다는 안내는 대화마다 처음 한 번만 보여 줍니다.
export const firstEmptyProfileId = messages => (
  messages.find(message => message.sender === 'ai' && message.personalization?.profileEmpty)?.id ?? null
);
