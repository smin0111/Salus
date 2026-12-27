// 화면이 바뀌면서 포커스가 있던 버튼이 사라지면 브라우저는 포커스를 문서 맨 위로 보냅니다.
// 그러면 키보드·스크린 리더 사용자는 처음부터 다시 찾아와야 하므로, 이어서 쓸 자리를 골라 줍니다.
const usable = element => !!element && !element.disabled && element.getAttribute('aria-disabled') !== 'true';

/** 포커스를 옮길 자리: 새로 열린 패널의 입력칸 → 패널 → (화면이면) 제목 → 첫 버튼 → 영역 자체 */
export function recoveryTarget(root, fallback = 'button') {
  const panel = root.querySelector('[data-focus-panel]');
  if (panel) return [...panel.querySelectorAll('input,textarea')].find(usable) || panel;
  if (fallback === 'heading') return root.querySelector('h1,[role="heading"]') || root;
  return [...root.querySelectorAll('button,[role="button"]')].find(usable) || root;
}

/**
 * 화면이 갱신된 뒤 할 일을 정합니다.
 * before: 갱신 직전 이 영역 안에 있던 포커스 요소(없으면 null), waiting: 저장 중이라 잠시 눌리지 않게 된 요소.
 * 사용자가 이미 다른 곳으로 옮긴 포커스는 건드리지 않습니다.
 * @returns {{ focus: Element|null, waiting: Element|null }}
 */
export function nextFocus({ root, before, waiting, active, body, fallback }) {
  const element = before || waiting;
  const none = { focus: null, waiting: null };
  if (!element || (active && active !== body && active !== element)) return none;
  if (!root.contains(element)) return { focus: recoveryTarget(root, fallback), waiting: null };
  if (!usable(element)) return { focus: null, waiting: element };
  return { focus: active === element ? null : element, waiting: null };
}
