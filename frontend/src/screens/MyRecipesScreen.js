import { CommunityNicknamePrompt } from './NicknameScreen';
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { ActivityIndicator, Alert, Linking, Platform, Pressable, SafeAreaView, ScrollView, StyleSheet, Text, TouchableOpacity, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import { useAuth } from '../context/AuthContext';
import * as Crypto from 'expo-crypto';
import { createMyRecipe, deleteMyRecipe, getMyRecipe, getMyRecipeAllergyCheck, getMyRecipes, setRecipeFavorite, updateMyRecipe } from '../api/myRecipes';
import { getFeedStatus, shareToFeed } from '../api/feed';
import { getApiErrorMessage, isAuthError } from '../utils/apiError';
import { readFeedShareAttempt, saveFeedShareAttempt } from '../utils/feedShareAttempt';
import { Button, Card, Chip, IconButton, SearchInput, EmptyState, ErrorState, FocusKeeper, Input, MedicalNotice, Toast } from '../components/common';
import { changesAgainst, dietReviewLines, emptyForm, formFromDetail, prepareRecipe, readAllergyCheck, readRecipe } from '../features/recipes/editor';
import ShoppingList from '../components/recipes/ShoppingList';
import { colors } from '../theme/colors';

// 레시피가 어디서 왔는지 보여 주는 문구입니다(AI가 만든 레시피는 검증되지 않았다는 점을 알립니다).
export const PROVENANCE_LABELS = {
  APPROVED_CATALOG: '살루스 검토 레시피',
  WEB_EXTRACTED: '웹 레시피에서 가져온 레시피',
  INTERNAL_DB_EXTRACTED: '살루스 레시피에서 가져온 레시피',
  AI_FROM_INTERNAL_DB: '살루스 레시피를 참고해 AI가 구성한 레시피',
  AI_FROM_WEB_SEARCH: '웹 검색 결과를 참고해 AI가 구성한 레시피',
  VARIANT: '대화에서 요청해 고친 레시피',
};

// 출처 역할 이름입니다(검색만 된 자료는 서버가 보내지 않음).
export const SOURCE_ROLE_LABELS = {
  REGISTERED: '등록 출처',
  PRIMARY: '원본',
  COMPARED: '비교한 자료',
  INHERITED: '원래 레시피의 출처',
  UNCLASSIFIED: '출처',
};

export const originLabel = (recipe) => (recipe?.originType === 'MANUAL'
  ? '직접 작성한 레시피'
  : PROVENANCE_LABELS[recipe?.provenance] || '채팅에서 저장한 레시피');

const formatDate = (value) => (typeof value === 'string' ? value.slice(0, 10) : '');

const ingredientChanges = (detail) => {
  const current = detail?.current?.ingredients || [];
  const original = detail?.original?.ingredients || [];
  return {
    added: current.filter(item => !original.includes(item)),
    removed: original.filter(item => !current.includes(item)),
  };
};

const confirmAction = (title, message, confirmLabel = '삭제') => new Promise(resolve => {
  if (Platform.OS === 'web') {
    resolve(window.confirm(`${title}\n${message}`));
    return;
  }
  Alert.alert(title, message, [
    { text: '취소', style: 'cancel', onPress: () => resolve(false) },
    { text: confirmLabel, style: 'destructive', onPress: () => resolve(true) },
  ]);
});

/**
 * 내 레시피 화면입니다(나만 봄). 목록 → 상세 → 수정, 그리고 직접 작성을 한 화면 안에서 전환합니다.
 * 채팅에서 저장한 레시피는 원본(저장 당시 내용)이 남고, 지금 버전과 수정 메모만 고칠 수 있습니다.
 * 레시피는 의료 조언이 아니며 알레르기 성분은 직접 확인해야 한다는 안내를 상세 화면에 보여 줍니다.
 */
export default function MyRecipesScreen({ onToggleSidebar, onNavigate, webMode = false, drafts: sessionDrafts }) {
  const localDrafts = useRef(new Map());
  const drafts = sessionDrafts || localDrafts.current;
  const mounted = useRef(false);
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);
  const [query, setQuery] = useState('');
  const [origin, setOrigin] = useState('');
  const [favorites, setFavorites] = useState(false);
  const [starring, setStarring] = useState(null);
  const [errors, setErrors] = useState({});
  const [opening, setOpening] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const listRequest = useRef(0);
  const savingRef = useRef(false);
  const starRef = useRef(false);
  const deleteRef = useRef(false);
  const formScroll = useRef(null);
  const filtered = !!(query.trim() || origin || favorites);
  const { token, user } = useAuth();
  const [nicknameOpen, setNicknameOpen] = useState(false);
  const [mode, setMode] = useState('list'); // list | detail | edit | create | shopping
  const [items, setItems] = useState([]);
  const [nextCursor, setNextCursor] = useState(null);
  const [loading, setLoading] = useState(true);
  const [loadingMore, setLoadingMore] = useState(false);
  const [error, setError] = useState(null);
  const [detail, setDetail] = useState(null);
  const [form, setForm] = useState(emptyForm);
  const [saving, setSaving] = useState(false);
  const [toast, setToast] = useState('');
  // 수정 충돌(409): 작성 중인 폼은 그대로 두고, 다른 곳에서 저장된 최신 내용을 따로 들고 사용자가 고르게 합니다.
  const [conflict, setConflict] = useState(null); // { message, latest }
  // 지금 등록된 알레르기로 다시 비교한 결과입니다. key가 지금 상세(id·버전·로그인)와 다르면 늦게 온 응답이라 버립니다.
  const [allergyCheck, setAllergyCheck] = useState(null); // { key, state: 'loading'|'done'|'failed', data }
  const [allergyRetry, setAllergyRetry] = useState(0);
  const [detailOpenCount, setDetailOpenCount] = useState(0);
  // 피드 공유: 서버에서 피드가 켜져 있을 때만 버튼을 보여 줍니다(꺼져 있으면 서버도 공유를 404로 막음).
  const [feedEnabled, setFeedEnabled] = useState(false);
  const [shareNote, setShareNote] = useState('');
  const [shareAttempt, setShareAttempt] = useState(null);
  const shareAttemptsRef = useRef(new Map());
  const shareViewRef = useRef(null);
  const shareRestoring = shareAttempt?.status === 'restoring';
  const sharing = shareAttempt?.status === 'sending';
  const sharePending = shareAttempt?.status === 'pending';
  const shareStale = shareAttempt?.status === 'stale';
  const sharedPostId = shareAttempt?.postId;
  const shareVersionChanged = sharePending && shareAttempt.version !== detail?.version;

  const showToast = (message) => {
    setToast(message);
    setTimeout(() => setToast(''), 2500);
  };

  const fetchPage = useCallback(async cursor => {
    if (!token || !mounted.current) return;
    const seq = ++listRequest.current;
    if (cursor) setLoadingMore(true);
    else {
      setLoading(true);
      setError(null);
      setNextCursor(null);
    }
    try {
      const { data } = await getMyRecipes(token, cursor, {
        q: query.trim() || undefined, origin: origin || undefined, favorites: favorites || undefined,
      });
      if (seq !== listRequest.current) return;
      if (!Array.isArray(data?.items) || data.items.some(item => !item?.id || typeof item.title !== 'string')) {
        throw new Error('Unreadable recipe list');
      }
      setItems(prev => cursor ? [...new Map([...prev, ...data.items].map(item => [item.id, item])).values()] : data.items);
      setNextCursor(data.nextCursor || null);
    } catch (e) {
      if (seq !== listRequest.current || isAuthError(e)) return;
      if (cursor) showToast(getApiErrorMessage(e, '더 불러오지 못했어요.'));
      else setError(e);
    } finally {
      if (seq === listRequest.current) {
        setLoading(false);
        setLoadingMore(false);
      }
    }
  }, [token, query, origin, favorites]);

  const loadList = () => fetchPage(null);
  useEffect(() => {
    setLoading(true);
    setNextCursor(null);
    const timer = setTimeout(() => fetchPage(null), query.trim() ? 250 : 0);
    return () => { clearTimeout(timer); listRequest.current++; };
  }, [fetchPage]);

  const toggleFavorite = async item => {
    if (starRef.current) return;
    starRef.current = true;
    setStarring(item.id);
    const seq = listRequest.current;
    try {
      await setRecipeFavorite(item.id, !item.favorite, token);
      if (seq !== listRequest.current || favorites) reloadCurrent.current();
      else setItems(prev => prev.map(r => r.id === item.id ? { ...r, favorite: !item.favorite } : r));
    } catch (e) {
      if (!isAuthError(e)) showToast('즐겨찾기를 변경하지 못했어요.');
    } finally {
      starRef.current = false;
      setStarring(null);
    }
  };
  const reloadCurrent = useRef(loadList);
  reloadCurrent.current = loadList;

  useEffect(() => {
    if (!token) return;
    getFeedStatus(token)
      .then(response => setFeedEnabled(!!response.data?.enabled))
      .catch(() => setFeedEnabled(false));
  }, [token]);

  const shareRecipe = async () => {
    const key = shareViewRef.current;
    if (!key || !detail || deleteRef.current) return;
    const attempts = shareAttemptsRef.current;
    const previous = attempts.get(key);
    if (previous?.status === 'sending' || previous?.status === 'restoring' || previous?.status === 'stale' || previous?.postId) return;
    if (previous?.requestId && previous.version !== detail.version) return;
    if (!user?.nickname) {
      setNicknameOpen(true);
      return;
    }
    const attempt = {
      requestId: previous?.requestId ?? Crypto.randomUUID(),
      note: previous?.requestId ? previous.note : (shareNote.trim() || null),
      version: previous?.requestId ? previous.version : detail.version,
      status: 'sending',
    };
    const updateAttempt = (next) => {
      attempts.set(key, next);
      if (shareViewRef.current === key) setShareAttempt(next);
    };
    updateAttempt(attempt);
    try {
      if (!previous?.requestId) await saveFeedShareAttempt(key, attempt);
      const response = await shareToFeed({
        userRecipeId: detail.id,
        note: attempt.note,
        clientRequestId: attempt.requestId,
        recipeVersion: attempt.version,
      }, token);
      if (!response.data?.postId) throw new Error('공유 결과를 확인하지 못했습니다.');
      const posted = { ...attempt, status: 'posted', postId: response.data.postId };
      await saveFeedShareAttempt(key, posted, attempt.requestId);
      updateAttempt(posted);
      if (shareViewRef.current === key) showToast('피드에 공유했어요.');
    } catch (e) {
      const status = e.response?.status;
      const stale = status === 412;
      const rejected = stale || (!previous?.requestId && status >= 400 && status < 500
        && ![408, 409, 425, 429].includes(status));
      // 응답이 유실됐으면 레시피를 다시 열어도 같은 메모와 요청 번호로 결과를 확인합니다.
      if (rejected) await saveFeedShareAttempt(key, null, attempt.requestId);
      updateAttempt(rejected
        ? { note: attempt.note, version: attempt.version, status: stale ? 'stale' : 'draft' }
        : { ...attempt, status: 'pending' });
      if (shareViewRef.current !== key) return;
      if (status === 428) setNicknameOpen(true);
      else if (!stale && !isAuthError(e) && (rejected || status === 429)) showToast(getApiErrorMessage(e, '공유하지 못했어요.'));
    }
  };

  const leaveDetail = () => {
    shareViewRef.current = null;
    setMode('list');
  };

  const changeShareNote = (note) => {
    setShareNote(note);
    const key = shareViewRef.current;
    const saved = shareAttemptsRef.current.get(key);
    if (key && !shareRestoring && !saved?.requestId) {
      shareAttemptsRef.current.set(key, { ...saved, note });
    }
  };

  const showDetail = (data) => {
    if (!mounted.current) return;
    setDetail(data);
    setDetailOpenCount(n => n + 1); // 같은 레시피를 다시 열어도 그사이 바뀐 알레르기로 새로 비교합니다.
    setMode('detail');
    if (user?.id == null) {
      shareViewRef.current = null;
      setShareAttempt(null);
      setShareNote('');
      return;
    }
    const key = `salus.feedShare.${user.id}.${data.id}`;
    const attempts = shareAttemptsRef.current;
    const apply = (saved) => {
      const updated = saved?.version !== data.version;
      const attempt = updated && saved?.postId ? null
        : updated && saved?.status === 'stale' ? { note: saved.note } : saved;
      attempts.set(key, attempt);
      if (shareViewRef.current !== key) return;
      setShareAttempt(attempt);
      setShareNote(attempt?.note ?? '');
    };
    shareViewRef.current = key;
    if (attempts.has(key)) {
      apply(attempts.get(key));
      return;
    }
    const restoring = { status: 'restoring' };
    apply(restoring);
    readFeedShareAttempt(key).then(saved => {
      if (attempts.get(key) === restoring) apply(saved);
    });
  };

  // 상세 화면일 때만 검사합니다. 수정 화면에 갔다가 돌아오면 키가 다시 생겨 그사이 바뀐 알레르기로 새로 비교합니다.
  const allergyKey = mode === 'detail' && detail?.id != null && token ? `${detail.id}:${detail.version}:${detailOpenCount}:${token}` : null;
  useEffect(() => {
    if (!allergyKey) { setAllergyCheck(null); return undefined; }
    let alive = true;
    setAllergyCheck({ key: allergyKey, state: 'loading' });
    getMyRecipeAllergyCheck(detail.id, token)
      .then(response => {
        if (!alive) return;
        // 다른 기기에서 레시피가 바뀌면 서버는 최신 버전을 검사합니다. 보고 있는 버전과 다르면 결과를 쓰지 않습니다.
        setAllergyCheck({ key: allergyKey, ...readAllergyCheck(response.data, detail.version, detail.current.ingredients) });
      })
      // 실패는 "문제없음"이 아니라 확인하지 못한 상태로 남깁니다.
      .catch(() => { if (alive) setAllergyCheck({ key: allergyKey, state: 'failed' }); });
    return () => { alive = false; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [allergyKey, allergyRetry]);

  const renderAllergyCheck = () => {
    const check = allergyCheck?.key === allergyKey ? allergyCheck : null;
    if (!check || check.state === 'loading') {
      return <Text style={styles.allergyMuted}>알레르기와 식단 제한을 확인하고 있어요…</Text>;
    }
    const data = check.data || {};
    if (check.state === 'stale') {
      return (
        <Card style={styles.allergyCard}>
          <Text style={styles.allergyTitle}>레시피가 다른 곳에서 바뀌어 알레르기와 식단 제한을 확인하지 못했어요.</Text>
          <Text style={styles.allergyText}>최신 레시피를 불러온 뒤 다시 비교해요.</Text>
          <Button label="최신 레시피 보기" variant="secondary" onPress={() => openDetail(detail.id)} style={styles.allergyRetry} />
        </Card>
      );
    }
    const status = check.state === 'done' ? data.status : 'UNAVAILABLE';
    if (status === 'NO_ALLERGIES') {
      return <Text style={styles.allergyMuted}>등록한 알레르기가 없어 비교하지 않았어요. 건강 정보에서 등록할 수 있어요.</Text>;
    }
    const conflictFound = status === 'CONFLICT';
    const checked = status === 'CHECKED';
    const title = conflictFound
      ? (data.conflicts.length ? `등록한 알레르기(${data.conflicts.join(', ')})와 겹치는 재료가 있어요.`
        : '등록한 알레르기와 겹치는 재료가 있어요. 상세 목록을 확인하지 못했어요.')
      : checked
        ? '등록한 알레르기와 이름이 겹치는 재료는 찾지 못했어요.'
        : '알레르기와 식단 제한을 확인하지 못했어요.';
    const detailText = conflictFound
      ? '저장한 뒤 알레르기를 등록했거나 직접 쓰거나 고친 레시피일 수 있어요. 이 레시피로 요리하지 마세요.'
      : checked
        ? '안전하다는 뜻은 아니에요. 가공식품은 원재료 표시를 직접 확인해 주세요.'
        : '건강 정보나 재료 정보를 읽지 못했어요. 재료를 직접 확인하거나 잠시 뒤 다시 시도해 주세요.';
    return (
      <Card style={[styles.allergyCard, conflictFound && styles.allergyCardDanger]}>
        <Text style={[styles.allergyTitle, conflictFound && styles.allergyTitleDanger]}>{title}</Text>
        <Text style={styles.allergyText}>{detailText}</Text>
        {(conflictFound || checked) && (data.labelCheckNotices || []).map((notice, index) => (
          <Text key={`l-${index}`} style={styles.allergyText}>• {notice}</Text>
        ))}
        {(conflictFound || checked) && (data.unrecognizedAllergies || []).length > 0 && (
          <Text style={styles.allergyText}>
            • {data.unrecognizedAllergies.join(', ')}: 사전에 없는 항목이라 이름이 그대로 적힌 재료만 찾았어요.
          </Text>
        )}
        {!conflictFound && !checked && (
          <Button label="다시 확인" variant="secondary" onPress={() => setAllergyRetry(n => n + 1)} style={styles.allergyRetry} />
        )}
      </Card>
    );
  };

  const renderDietReview = () => {
    if (allergyCheck?.key !== allergyKey || allergyCheck.state !== 'done') return null;
    const lines = dietReviewLines(allergyCheck.data?.dietReviews);
    if (lines?.length === 0) return null;
    return (
      <Card style={styles.allergyCard}>
        <Text style={styles.allergyTitle}>내 식단 제한</Text>
        {lines ? <>
          {lines.map((line, index) => <Text key={index} style={styles.allergyText}>{line}</Text>)}
          <Text style={styles.shareHint}>재료와 조리법에 나온 표현을 비교했어요. 실제 함량과 식단에 맞는지는 직접 확인해 주세요.</Text>
        </> : <>
          <Text style={styles.allergyText}>식단 제한을 확인하지 못했어요.</Text>
          <Button label="식단 제한 다시 확인" variant="secondary" onPress={() => setAllergyRetry(n => n + 1)} />
        </>}
      </Card>
    );
  };

  const openDetail = async id => {
    if (opening || deleting) return;
    setOpening(true);
    try {
      const response = await getMyRecipe(id, token);
      showDetail(readRecipe(response.data, id));
    } catch (e) {
      if (!isAuthError(e)) showToast(getApiErrorMessage(e, '레시피를 불러오지 못했어요.'));
    } finally {
      setOpening(false);
    }
  };

  const startForm = base => {
    const draft = drafts.get(base?.id ?? 'new');
    if (draft?.saving) { showToast('저장 결과를 확인하고 있어요.'); return; }
    setErrors({});
    setConflict(draft && base && draft.version !== base.version
      ? { message: '초안을 작성한 뒤 다른 곳에서 수정했어요.', latest: base } : null);
    setForm(draft?.form || (base ? formFromDetail(base) : emptyForm()));
    setMode(base ? 'edit' : 'create');
  };

  const draftKey = mode === 'edit' ? detail?.id : 'new';
  const discard = async () => {
    if (savingRef.current || !await confirmAction('초안 삭제', '작성 중인 내용만 지울까요?')) return;
    drafts.delete(draftKey);
    setConflict(null);
    setMode(mode === 'edit' ? 'detail' : 'list');
  };

  // version: 보통은 수정을 시작할 때의 버전. 충돌 뒤 사용자가 "내 내용으로 덮어쓰기"를 고른 경우에만 최신 버전을 씁니다.
  const submit = async (version = detail?.version) => {
    if (savingRef.current || drafts.get(draftKey)?.saving || (conflict?.latest && version !== conflict.latest.version)) return;
    const { body, errors: issues } = prepareRecipe(form, mode === 'edit' ? detail : null);
    setErrors(issues);
    if (!body) {
      showToast('표시된 입력란을 확인해 주세요.');
      return;
    }
    savingRef.current = true;
    drafts.set(draftKey, { form, version: drafts.get(draftKey)?.version ?? detail?.version, saving: true });
    setSaving(true);
    try {
      if (mode === 'edit') {
        const response = await updateMyRecipe(detail.id, { ...body, version }, token);
        const updated = readRecipe(response.data, detail.id, true);
        drafts.delete(draftKey);
        setConflict(null);
        showDetail(updated);
        showToast('수정했어요.');
      } else {
        const response = await createMyRecipe(body, token);
        const created = readRecipe(response.data, null, true);
        drafts.delete(draftKey);
        showDetail(created);
        showToast('내 레시피에 저장했어요.');
      }
      loadList();
    } catch (e) {
      if (!mounted.current || isAuthError(e)) return;
      if (e?.response?.status === 409 && mode === 'edit') {
        // 다른 곳에서 먼저 고친 경우: 작성 중인 폼은 그대로 두고, 최신 내용을 따로 불러와 사용자가 고르게 합니다.
        // 버전만 바꿔 자동으로 다시 저장하지 않습니다(다른 곳의 수정을 몰래 덮어쓰게 되므로).
        let latest = null;
        try {
          latest = readRecipe((await getMyRecipe(detail.id, token)).data, detail.id);
        } catch (loadError) {
          if (isAuthError(loadError)) return;
        }
        formScroll.current?.scrollTo({ y: 0 });
        setConflict({ message: getApiErrorMessage(e, '다른 곳에서 먼저 수정했어요.'), latest });
        return;
      }
      showToast(getApiErrorMessage(e, '저장하지 못했어요.'));
    } finally {
      const draft = drafts.get(draftKey);
      if (draft) draft.saving = false;
      savingRef.current = false;
      setSaving(false);
    }
  };

  // 충돌 선택 1: 내 작성 내용을 버리고 최신 내용으로 다시 수정을 시작합니다.
  const restartFromLatest = async () => {
    const confirmed = await confirmAction('최신 내용으로 다시 시작', '지금 작성한 내용은 사라지고, 다른 곳에서 저장한 최신 내용이 폼에 들어와요.', '다시 시작');
    if (!confirmed || !conflict?.latest) return;
    drafts.delete(draftKey);
    setErrors({});
    setDetail(conflict.latest);
    setForm(formFromDetail(conflict.latest));
    setConflict(null);
  };

  // 충돌 선택 2: 다른 곳에서 저장한 내용을 내 작성 내용으로 덮어씁니다(사용자가 확인한 경우에만).
  const overwriteWithMine = async () => {
    const confirmed = await confirmAction('내 내용으로 덮어쓰기', '다른 곳에서 저장한 수정 내용이 지금 작성한 내용으로 바뀌어요.', '덮어쓰기');
    if (!confirmed || !conflict?.latest) return;
    await submit(conflict.latest.version);
  };

  const remove = async () => {
    const key = shareViewRef.current;
    const confirmed = await confirmAction('레시피 삭제', drafts.has(detail.id)
      ? '이 레시피와 작성 중인 초안을 지울까요? 되돌릴 수 없어요.'
      : '이 레시피를 내 레시피에서 지울까요? 되돌릴 수 없어요.');
    if (!confirmed || deleteRef.current || !key || key !== shareViewRef.current ||
        ['sending', 'pending', 'restoring'].includes(shareAttemptsRef.current.get(key)?.status)) return;
    deleteRef.current = true;
    setDeleting(true);
    try {
      await deleteMyRecipe(detail.id, token);
      drafts.delete(detail.id);
      shareAttemptsRef.current.delete(key);
      if (key) await saveFeedShareAttempt(key, null);
      setDetail(null);
      leaveDetail();
      showToast('삭제했어요.');
      loadList();
    } catch (e) {
      if (!isAuthError(e)) showToast(getApiErrorMessage(e, '삭제하지 못했어요.'));
    } finally {
      deleteRef.current = false;
      setDeleting(false);
    }
  };

  const header = (title, onBack) => (
    <View style={styles.header}>
      {onBack ? (
        <TouchableOpacity disabled={saving || deleting} onPress={onBack} style={styles.headerButton} accessibilityRole="button" accessibilityLabel="뒤로">
          <Ionicons name="chevron-back" size={22} color={colors.text} />
        </TouchableOpacity>
      ) : !webMode ? (
        <TouchableOpacity onPress={onToggleSidebar} style={styles.headerButton} accessibilityRole="button" accessibilityLabel="메뉴 열기">
          <Ionicons name="menu" size={22} color={colors.action} />
        </TouchableOpacity>
      ) : null}
      <Text style={styles.headerTitle} accessibilityRole="header">{title}</Text>
    </View>
  );

  const renderList = () => (
    <>
      {header('내 레시피')}
      <ScrollView contentContainerStyle={styles.content}>
        <SearchInput value={query} onChangeText={setQuery} maxLength={200}
          accessibilityLabel="제목 또는 재료 검색" placeholder="제목 또는 재료 검색" />
        <View style={styles.filters}>
          {[['', '전체'], ['MANUAL', '직접 작성'], ['CHAT_CARD', '채팅']].map(([value, label]) =>
            <Chip key={value} label={label} selected={origin === value} onPress={() => setOrigin(value)} />)}
          <Chip icon={favorites ? 'star' : 'star-outline'} label="즐겨찾기"
            selected={favorites} onPress={() => setFavorites(!favorites)} />
        </View>
        <View style={styles.toolbar}>
          <Text style={[styles.itemMeta, styles.toolbarNote]}>최근 수정순</Text>
          <View style={styles.toolbarActions}>
            {feedEnabled && onNavigate && <Button label="피드" variant="ghost" size="sm" onPress={() => onNavigate('feed')} />}
            {items.length > 0 && <Button label="장보기" icon="cart-outline" variant="ghost" size="sm" disabled={opening} onPress={() => setMode('shopping')} />}
            <Button label={drafts.has('new') ? '이어서 작성' : '직접 작성하기'} icon="create-outline"
              variant="secondary" size="sm" disabled={opening} onPress={() => startForm(null)} />
          </View>
        </View>
        {loading ? <ActivityIndicator color={colors.action} style={styles.loader} /> : null}
        {!loading && error ? <ErrorState description={getApiErrorMessage(error, '목록을 불러오지 못했어요.')} onAction={loadList} /> : null}
        {!loading && !error && items.length === 0 ? (
          filtered ? <EmptyState title="조건에 맞는 레시피가 없어요" description="검색어나 필터를 바꿔 보세요." />
            : <EmptyState title="아직 저장한 레시피가 없어요" description="채팅 카드에서 저장하거나 직접 작성해 보세요." />
        ) : null}
        {!loading && !error && items.map(item => (
          <View key={item.id} style={styles.listItem}>
            <Pressable style={styles.itemBody} disabled={opening} onPress={() => openDetail(item.id)}
              accessibilityRole="button" accessibilityLabel={item.title + ' 열기'}>
              <Text style={styles.itemTitle} numberOfLines={1}>{item.title}</Text>
              <Text style={styles.itemMeta}>{originLabel(item)} · {formatDate(item.updatedAt)}{drafts.has(item.id) ? ' · 초안 있음' : ''}</Text>
            </Pressable>
            {starring === item.id ? <ActivityIndicator color={colors.action} /> :
              <IconButton icon={item.favorite ? 'star' : 'star-outline'} selected={!!item.favorite}
                label={item.title + (item.favorite ? ' 즐겨찾기 해제' : ' 즐겨찾기 추가')}
                disabled={starring !== null || opening} onPress={() => toggleFavorite(item)} />}
          </View>
        ))}
        {opening && <ActivityIndicator color={colors.action} />}
        {!loading && nextCursor ? <Button label="더 보기" variant="ghost" loading={loadingMore}
          onPress={() => fetchPage(nextCursor)} /> : null}
      </ScrollView>
    </>
  );

  const renderDetail = () => {
    const changes = ingredientChanges(detail);
    const current = detail.current || {};
    return (
      <>
        {header(current.title || '레시피', leaveDetail)}
        <ScrollView contentContainerStyle={styles.content}>
          <Text style={styles.originBadge}>{originLabel(detail)}</Text>
          <MedicalNotice kind="recipe" lead="AI가 만들었거나 직접 고친 레시피는 검증되지 않았어요." style={styles.notice} />
          {renderAllergyCheck()}
          {renderDietReview()}
          {!!current.description && <Text style={styles.body}>{current.description}</Text>}
          <Text style={styles.meta}>
            {[current.servings && `${current.servings}인분`, current.cookingTime != null && `${current.cookingTime}분`,
              current.caloriesPerServing != null && `1인분 ${current.caloriesPerServing}kcal`].filter(Boolean).join(' · ')}
          </Text>

          <Text style={styles.sectionTitle}>재료</Text>
          {(current.ingredients || []).map((item, index) => <Text key={`i-${index}`} style={styles.listLine}>• {item}</Text>)}

          <Text style={styles.sectionTitle}>조리 순서</Text>
          {(current.steps || []).map((item, index) => <Text key={`s-${index}`} style={styles.listLine}>{index + 1}. {item}</Text>)}

          {(!!detail.modificationNote || changes.added.length > 0 || changes.removed.length > 0) && (
            <Card style={styles.changeCard}>
              <Text style={styles.sectionTitleInCard}>내가 바꾼 점</Text>
              {!!detail.modificationNote && <Text style={styles.body}>{detail.modificationNote}</Text>}
              {changes.added.length > 0 && <Text style={styles.changeLine}>더한 재료: {changes.added.join(', ')}</Text>}
              {changes.removed.length > 0 && <Text style={styles.changeLine}>뺀 재료: {changes.removed.join(', ')}</Text>}
            </Card>
          )}

          {(detail.sources || []).length > 0 && (
            <>
              <Text style={styles.sectionTitle}>출처</Text>
              {detail.sources.map((source, index) => (
                <Pressable key={`src-${index}`} disabled={!source.url} onPress={() => source.url && Linking.openURL(source.url)}
                  accessibilityRole={source.url ? 'link' : 'text'}>
                  <Text style={[styles.listLine, !!source.url && styles.link]}>
                    [{SOURCE_ROLE_LABELS[source.role] || '출처'}] {source.title || source.url || '이름 없는 출처'}
                  </Text>
                </Pressable>
              ))}
            </>
          )}

          {feedEnabled && (
            <Card style={styles.changeCard}>
              <Text style={styles.sectionTitleInCard}>피드에 공유</Text>
              <Text style={styles.shareHint}>
                {detail.originType === 'MANUAL' || ['APPROVED_CATALOG', 'INTERNAL_DB_EXTRACTED', 'AI_FROM_INTERNAL_DB'].includes(detail.provenance)
                  ? '지금 버전이 닉네임으로 공유돼요. 공유한 뒤에 레시피를 고쳐도 공유본은 바뀌지 않아요.'
                  : '웹 레시피를 바탕으로 해서 조리 순서는 공개되지 않고, 재료·원본 링크·공개 메모만 공유돼요.'}
              </Text>
              {!sharedPostId ? (
                <Input label="공개 메모 (선택)" style={styles.shareNote} help="피드에서 다른 사람에게 보여요. 내 레시피에 적은 수정 메모는 공유되지 않아요." value={shareNote} onChangeText={changeShareNote} multiline maxLength={500}
                  placeholder="예: 간을 줄이고 두부를 더했어요" editable={!sharing && !sharePending && !shareRestoring} />
              ) : null}
              {sharePending ? (
                <Text style={styles.shareHint} accessibilityLiveRegion="polite">
                  {shareVersionChanged
                    ? '공유를 시도한 뒤 레시피가 변경됐어요. 피드에서 이전 공유가 등록됐는지 확인해 주세요.'
                    : '아직 공유 결과를 확인하지 못했어요. 같은 요청으로 다시 확인할 수 있어요.'}
                </Text>
              ) : null}
              {shareStale ? (
                <Text style={styles.shareHint} accessibilityLiveRegion="polite">
                  레시피가 변경됐어요. 최신 내용을 확인한 뒤 다시 공유해 주세요.
                </Text>
              ) : null}
              {sharedPostId ? (
                <Button label="공유한 글 보기" icon="arrow-forward" onPress={() => onNavigate('feed', { postId: sharedPostId })} />
              ) : shareStale ? (
                <Button label="최신 레시피 보기" icon="refresh-outline" loading={loading} onPress={() => openDetail(detail.id)} />
              ) : shareVersionChanged ? (
                <Button label="피드에서 확인" icon="arrow-forward" onPress={() => onNavigate('feed')} />
              ) : (
                <Button label={sharePending ? '공유 결과 다시 확인' : '피드에 공유'} icon="share-social-outline"
                  disabled={deleting} loading={sharing || shareRestoring} onPress={shareRecipe} />
              )}
            </Card>
          )}

          <View style={styles.actions}>
            <Button label={drafts.has(detail.id) ? '이어서 수정' : '수정하기'} icon="create-outline" disabled={deleting || sharing || sharePending || shareRestoring}
              onPress={() => startForm(detail)} style={styles.actionButton} />
            <Button label="삭제" icon="trash-outline" variant="secondary" loading={deleting} disabled={sharing || sharePending || shareRestoring}
              onPress={remove} style={styles.actionButton} />
          </View>
        </ScrollView>
      </>
    );
  };

  const renderForm = () => {
    const isEdit = mode === 'edit';
    const bind = key => ({
      value: form[key], error: errors[key], editable: !saving,
      onChangeText: value => {
        if (savingRef.current) return;
        const next = { ...form, [key]: value };
        drafts.set(draftKey, { form: next, version: drafts.get(draftKey)?.version ?? detail?.version });
        setForm(next);
        setErrors(prev => ({ ...prev, [key]: null }));
      },
    });
    return (
      <>
        {header(isEdit ? '레시피 수정' : '직접 작성하기', () => { setConflict(null); setMode(isEdit ? 'detail' : 'list'); })}
        <ScrollView ref={formScroll} contentContainerStyle={[styles.content, styles.editor]} keyboardShouldPersistTaps="handled">
          {isEdit && conflict && (
            <Card style={styles.conflictCard}>
              <Text style={styles.conflictText}>{conflict.message} 작성 중인 내용은 그대로 있어요.</Text>
              {conflict.latest ? (
                <View style={styles.comparison}>
                  {changesAgainst(form, conflict.latest).map(change => (
                    <View key={change.key}>
                      <Text style={styles.sectionTitleInCard}>{change.label}</Text>
                      <Text style={styles.meta}>최신 저장본 · {change.latest || '비어 있음'}</Text>
                      <Text style={styles.body}>내 초안 · {change.mine || '비어 있음'}</Text>
                    </View>
                  ))}
                  <Button disabled={saving} label="최신 내용으로 다시 시작" variant="secondary" onPress={restartFromLatest} />
                  <Button label="내 내용으로 덮어쓰기" variant="secondary" loading={saving} onPress={overwriteWithMine} />
                </View>
              ) : (
                <Text style={styles.conflictText}>최신 내용을 불러오지 못했어요. 잠시 뒤 다시 저장해 보세요.</Text>
              )}
            </Card>
          )}
          {isEdit && detail?.originType === 'CHAT_CARD' && (
            <Text style={styles.notice}>처음 저장한 원본과 출처는 그대로 남고, 지금 버전만 바뀌어요.</Text>
          )}
          <Input label="레시피 이름" {...bind('title')} />
          <Input label="설명 (선택)" {...bind('description')} multiline />
          <Input label="재료 (한 줄에 하나)" {...bind('ingredients')} multiline numberOfLines={6} inputStyle={styles.longInput}
            placeholder={'김치 300g\n돼지고기 150g'} />
          <Input label="조리 순서 (한 줄에 한 단계)" {...bind('steps')} multiline numberOfLines={6} inputStyle={styles.longInput}
            placeholder={'김치와 돼지고기를 볶는다.\n물을 붓고 20분 끓인다.'} />
          <View style={styles.row}>
            <Input label="인분 (선택)" {...bind('servings')} keyboardType="number-pad" style={styles.rowInput} />
            <Input label="조리 시간(분)" {...bind('cookingTime')} keyboardType="number-pad" style={styles.rowInput} />
            <Input label="1인분 열량" {...bind('caloriesPerServing')} keyboardType="number-pad" style={styles.rowInput} />
          </View>
          <Input label={isEdit ? '수정 메모 (예: 싱거워서 간장을 더했어요)' : '메모 (선택)'} {...bind('modificationNote')} multiline maxLength={500} />
          {(!conflict?.latest) && <Button label={isEdit ? '수정 저장' : '내 레시피에 저장'} loading={saving} onPress={() => submit()} />}
          {drafts.has(draftKey) && <>
            <Text style={styles.meta}>화면을 나가도 이어 쓸 수 있어요. 새로고침하거나 로그아웃하면 초안이 사라져요.</Text>
            <Button variant="ghost" disabled={saving} label="초안 버리기" onPress={discard} />
          </>}
        </ScrollView>
      </>
    );
  };

  return (
    <SafeAreaView style={styles.container}>
      <FocusKeeper style={styles.container} fallback="heading">
        {mode === 'list' && renderList()}
        {mode === 'detail' && detail && renderDetail()}
        {(mode === 'edit' || mode === 'create') && renderForm()}
        {mode === 'shopping' && (
          <>
            {header('장보기 목록', () => setMode('list'))}
            <ShoppingList recipes={items} token={token} hasMore={!!nextCursor} loadingMore={loadingMore}
              onMore={() => fetchPage(nextCursor)} onNotice={showToast} />
          </>
        )}
      </FocusKeeper>
      <CommunityNicknamePrompt open={nicknameOpen} onClose={() => setNicknameOpen(false)} />
      <Toast visible={!!toast} message={toast} />
    </SafeAreaView>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1, backgroundColor: colors.background },
  header: { flexDirection: 'row', alignItems: 'center', paddingHorizontal: 24, paddingTop: 24, paddingBottom: 12, backgroundColor: colors.background },
  headerButton: { width: 40, height: 40, borderRadius: 12, alignItems: 'center', justifyContent: 'center', marginRight: 8 },
  headerTitle: { flex: 1, fontSize: 26, fontWeight: '600', color: colors.text },
  content: { padding: 16, paddingBottom: 48, width: '100%', maxWidth: 900, alignSelf: 'center' },
  loader: { marginTop: 24 },
  filters: { flexDirection: 'row', flexWrap: 'wrap', gap: 6, marginVertical: 12 },
  toolbar: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', marginBottom: 8 },
  editor: { gap: 16 },
  comparison: { gap: 10, marginTop: 12 },
  listItem: { flexDirection: 'row', alignItems: 'center', borderBottomWidth: 1, borderBottomColor: colors.divider },
  itemBody: { flex: 1, minWidth: 0, paddingVertical: 18, paddingRight: 8 },
  itemTitle: { fontSize: 16, fontWeight: '700', color: colors.text },
  itemMeta: { fontSize: 12, color: colors.textTertiary, marginTop: 4 },
  originBadge: { alignSelf: 'flex-start', fontSize: 12, fontWeight: '700', color: colors.secondary, backgroundColor: colors.secondaryLight, paddingHorizontal: 10, paddingVertical: 4, borderRadius: 8, overflow: 'hidden', marginBottom: 10 },
  notice: { fontSize: 13, color: colors.textSecondary, backgroundColor: colors.warningLight, padding: 10, borderRadius: 10, lineHeight: 19, marginBottom: 12 },
  body: { fontSize: 15, color: colors.text, lineHeight: 22, marginBottom: 8 },
  meta: { fontSize: 13, color: colors.textSecondary, marginBottom: 8 },
  sectionTitle: { fontSize: 16, fontWeight: '600', color: colors.text, marginTop: 16, marginBottom: 8 },
  sectionTitleInCard: { fontSize: 15, fontWeight: '600', color: colors.text, marginBottom: 6 },
  listLine: { fontSize: 15, color: colors.text, lineHeight: 23, marginBottom: 4 },
  link: { color: colors.info, textDecorationLine: 'underline' },
  changeCard: { marginTop: 16 },
  changeLine: { fontSize: 14, color: colors.textSecondary, marginTop: 4 },
  shareHint: { fontSize: 13, color: colors.textSecondary, lineHeight: 19, marginTop: 4, marginBottom: 8 },
  actions: { flexDirection: 'row', marginTop: 24 },
  actionButton: { flex: 1, marginRight: 8 },
  row: { flexDirection: 'row' },
  toolbarNote: { flexShrink: 0, marginRight: 8 },
  toolbarActions: { flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'flex-end', flexShrink: 1 },
  conflictCard: { marginBottom: 16, borderColor: colors.warning, backgroundColor: colors.warningLight },
  allergyCard: { marginBottom: 12, borderColor: colors.warning, backgroundColor: colors.warningLight },
  allergyCardDanger: { borderColor: colors.error, backgroundColor: colors.errorLight },
  allergyTitle: { fontSize: 15, fontWeight: '600', color: colors.text, lineHeight: 21, marginBottom: 4 },
  allergyTitleDanger: { color: colors.error },
  allergyText: { fontSize: 13, color: colors.text, lineHeight: 19, marginTop: 2 },
  allergyMuted: { fontSize: 13, color: colors.textSecondary, lineHeight: 19, marginBottom: 12 },
  allergyRetry: { alignSelf: 'flex-start', marginTop: 8 },
  conflictText: { fontSize: 14, color: colors.text, lineHeight: 20 },
  // 여러 줄을 한눈에 확인할 수 있게 여섯 줄쯤 보여 줍니다.
  longInput: { minHeight: 148, paddingTop: 12, textAlignVertical: 'top' },
  shareNote: { marginBottom: 12 },
  rowInput: { flex: 1, marginRight: 8 },
});
