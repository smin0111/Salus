export function createChatComposer() {
    return { sessionId: null, drafts: new Map() };
}

export function updateChatDraft(composer, sessionId, change) {
    const current = composer.drafts.get(sessionId) ?? '';
    const next = typeof change === 'function' ? change(current) : change;
    if (next === current) return composer;
    const drafts = new Map(composer.drafts);
    if (next) drafts.set(sessionId, next);
    else drafts.delete(sessionId);
    return { ...composer, drafts };
}

export function attachChatSession(composer, sessionId, onlyNew = false) {
    if (composer.sessionId === sessionId || (onlyNew && composer.sessionId !== null)) return composer;
    if (composer.sessionId !== null || !composer.drafts.has(null)) return { ...composer, sessionId };
    const drafts = new Map(composer.drafts);
    drafts.set(sessionId, drafts.get(null));
    drafts.delete(null);
    return { sessionId, drafts };
}

// 게스트가 로그인 화면에서 직접 선택한 입력만 다음 세션으로 한 번 넘긴다.
// 대화 내역, 전송한 질문, 음성 인식 중간 결과는 포함하지 않는다.
export function createGuestDraft(generation) {
    let draft = '';
    return {
        update(text) { draft = text; },
        get available() { return Boolean(draft.trim()); },
        take(nextGeneration, selected) {
            const text = draft;
            draft = '';
            return selected === true && nextGeneration === generation + 1 && text.trim() ? text : null;
        },
    };
}
