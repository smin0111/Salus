// 앞말의 받침에 맞는 조사를 고릅니다. 한글로 끝나지 않으면(영문·숫자·괄호) 두 형태를 함께 적습니다.
const finalConsonant = word => {
  const code = (word || '').charCodeAt((word || '').length - 1) - 0xAC00;
  return code >= 0 && code <= 11171 ? code % 28 : null;
};

/** '광어' → '로', '무청' → '으로', '달' → '로' */
export const ro = word => {
  const final = finalConsonant(word);
  if (final === null) return '(으)로';
  return final === 0 || final === 8 ? '로' : '으로';
};

/** '알레르기' → '는', '식단 제한' → '은' */
export const eun = word => {
  const final = finalConsonant(word);
  if (final === null) return '은(는)';
  return final === 0 ? '는' : '은';
};
