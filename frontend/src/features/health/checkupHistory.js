import { CHECKUP_FIELDS, validCheckupDate, calculateBmi } from './checkupModel.js';

// 검진일이 같으면 저장 순서를 보존한다. 예전 앱에서 같은 날 여러 건을 등록할 수 있었다.
export const newestFirst = (a, b) => b.checkupDate.localeCompare(a.checkupDate) || b.id - a.id;

export function readHistory(data, owner) {
  if (owner == null || !Array.isArray(data?.records) || !(data.weightGoal === null ||
      (Number.isFinite(data.weightGoal) && data.weightGoal >= 10 && data.weightGoal <= 500))) return null;
  const ids = new Set();
  for (const row of data.records) {
    if (!Number.isSafeInteger(row?.id) || row.id <= 0 || ids.has(row.id) ||
        String(row.userId) !== String(owner) || !validCheckupDate(row.checkupDate) ||
        !Number.isSafeInteger(row.version) || row.version < 0) return null;
    ids.add(row.id);
    for (const { key, integer, type } of CHECKUP_FIELDS) {
      if (type === 'date' || row[key] === null) continue;
      if (!Number.isFinite(row[key]) || (integer && !Number.isInteger(row[key]))) return null;
    }
  }
  return { records: [...data.records].sort(newestFirst), weightGoal: data.weightGoal };
}

export function matchesAnalysis(latest, analysis) {
  return latest?.id != null && analysis?.checkupId === latest.id &&
    analysis.checkupVersion === latest.version && analysis.checkupDate === latest.checkupDate &&
    typeof analysis.summary === 'string' &&
    [analysis.risks, analysis.recommendationPolicies, analysis.foodGuides]
      .every(items => Array.isArray(items) && items.every(item => typeof item === 'string'));
}

export const duplicateDate = (records, values, edit) =>
  edit?.checkupDate !== values.checkupDate && records.some(r => r.checkupDate === values.checkupDate);

export function previewCorrection(records, edit, values) {
  const next = { ...values, id: edit.id };
  next.bmi ??= calculateBmi(values.height, values.weight);
  const changes = CHECKUP_FIELDS.filter(({ key }) => next[key] !== edit[key]);
  const latest = [...records.filter(r => r.id !== edit.id), next].sort(newestFirst)[0];
  return { changes, next, latest };
}

// 한국 성인 참고 구간. 화면의 눈금 양 끝은 표시 범위이며 입력 허용 한계나 개인 치료 목표가 아니다.
// 대한비만학회 2022 진료지침, 대한당뇨병학회 진단 기준, 한국지질·동맥경화학회 5판 표 2-1.
// https://general.kosso.or.kr/html/user/core/view/reaction/main/kosso/inc/data/guideline2022_vol8.pdf
// https://diabetes.or.kr/bbs/download.php?code=guide&number=31
// https://www.lipid.or.kr/uploaded/board/guideline/_ce93749f6bdf94453c23ace0baa9c8421.pdf
export const RULERS = {
  bmi: [[15, 18.5, 23, 25, 29], ['저체중', '정상', '과체중', '비만']],
  fastingGlucose: [[70, 100, 126, 160], ['정상', '공복혈당장애', '확인 필요']],
  triglyceride: [[50, 150, 200, 300], ['정상', '경계', '높음']],
  ldl: [[60, 100, 130, 160, 190, 230], ['적정', '정상', '경계', '높음', '매우 높음']],
  totalCholesterol: [[120, 200, 240, 300], ['정상', '경계', '높음']],
};

export function position(value, ticks) {
  const min = ticks[0], max = ticks[ticks.length - 1];
  if (!Number.isFinite(value) || value < min || value > max || min >= max) return null;
  return ((value - min) / (max - min)) * 100 + '%';
}

// 체중 목표는 개인 비교용으로만 표시한다. 분류 기준이나 달성률을 추정하지 않는다.
export function weightTicks(...values) {
  const weights = values.filter(Number.isFinite);
  if (!weights.length) return [0, 10, 20];
  const min = Math.max(0, Math.floor(Math.min(...weights) / 5) * 5 - 5);
  const step = Math.ceil((Math.max(...weights) + 5 - min) / 4);
  return Array.from({ length: 5 }, (_, i) => min + i * step);
}
