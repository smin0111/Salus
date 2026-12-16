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
