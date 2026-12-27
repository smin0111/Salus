// 내 신고의 처리 상태를 화면 문구로 바꿉니다. 모르는 값은 처리됐다고 추측하지 않습니다.
const STATUS = {
  OPEN: '확인 중',
  RESOLVED: '확인 후 숨겼어요',
  DISMISSED: '확인을 마쳤어요',
};

export const REPORT_REASONS = [
  { code: 'SPAM', label: '광고·도배' },
  { code: 'ABUSE', label: '욕설·괴롭힘' },
  { code: 'HARMFUL_HEALTH_INFO', label: '위험한 건강 정보' },
  { code: 'ALLERGEN_INFO_ERROR', label: '알레르기 정보 오류' },
  { code: 'COPYRIGHT', label: '저작권 침해' },
  { code: 'PRIVACY', label: '개인정보 노출' },
  { code: 'OTHER', label: '기타' },
];

export const reportStatusText = status => STATUS[status] || '상태 확인 불가';

export const reportTitle = report => {
  const target = report.targetType === 'FEED_COMMENT' ? '댓글' : '공유 레시피';
  const reason = REPORT_REASONS.find(item => item.code === report.reason)?.label || '사유 확인 불가';
  return `${target} 신고 · ${reason}`;
};
