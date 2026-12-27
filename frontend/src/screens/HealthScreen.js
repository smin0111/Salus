import React, { useEffect, useRef, useState } from 'react';
import { KeyboardAvoidingView, Platform, ScrollView, StyleSheet, Text, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import { useAuth } from '../context/AuthContext';
import { getHealthProfile, updateHealthProfileSection } from '../api/health';
import { getApiErrorMessage, isAuthError } from '../utils/apiError';
import { eun } from '../utils/josa';
import { Button, Card, ErrorState, FocusKeeper, IconButton, MEDICAL_NOTICE_TEXT, SectionHeader, Skeleton, Toast } from '../components/common';
import HealthProfileCard from '../components/health/HealthProfileCard';
import useResponsive from '../hooks/useResponsive';
import {
  MAX_PROFILE_ITEM_LENGTH,
  MAX_PROFILE_ITEMS,
  goalPriorityNotice,
  hasLooseJamo,
  needsFirstSetup,
  normalizeHealthProfile,
  readProfileResponse,
  PROFILE_SECTIONS,
} from '../features/health/profileModel';
import { personalPage } from '../theme/personalPage';
import { color, size, spacing, typography } from '../theme/tokens';

/**
 * 항목별 임시 목록을 편집하고, 저장할 때 바뀐 항목과 편집 시작 당시 값을 보냅니다.
 */
export default function HealthScreen({ healthProfile, setHealthProfile, onToggleSidebar, onNavigate, registerLeaveGuard, onSaveSettled, webMode = false }) {
  const { isLoggedIn, user, token, requestGeneration, isCurrentSession } = useAuth();
  const { isTablet } = useResponsive();
  const [editingKey, setEditingKey] = useState(null);
  const [draftItems, setDraftItems] = useState([]);
  const [originalItems, setOriginalItems] = useState([]);
  const [editConflict, setEditConflict] = useState(false);
  const [setupSkipped, setSetupSkipped] = useState(false);
  const [reviewNotice, setReviewNotice] = useState('');
  const [loading, setLoading] = useState(Boolean(isLoggedIn && token));
  const [saving, setSaving] = useState(false);
  const [loadError, setLoadError] = useState(null);
  const [editError, setEditError] = useState('');
  const [toast, setToast] = useState('');
  // 편집 중인 카드 입력창에 남은 글자(아직 추가하지 않은 값)도 저장하지 않은 변경으로 봅니다.
  const [pendingInput, setPendingInput] = useState('');
  const requestVersion = useRef(0);
  const savingRef = useRef(null);

  const loadProfile = async () => {
    const version = ++requestVersion.current;
    if (!isLoggedIn || !token) {
      setLoading(false);
      return;
    }
    setLoading(true);
    setLoadError(null);
    try {
      const response = await getHealthProfile(token, requestGeneration);
      if (version !== requestVersion.current) return;
      setHealthProfile(readProfileResponse(response.data));
    } catch (error) {
      if (version === requestVersion.current) setLoadError(error);
    } finally {
      if (version === requestVersion.current) setLoading(false);
    }
  };

  useEffect(() => {
    setEditingKey(null);
    setDraftItems([]);
    setOriginalItems([]);
    setPendingInput('');
    setEditError('');
    setEditConflict(false);
    setReviewNotice('');
    setSaving(false);
    loadProfile();
    return () => {
      requestVersion.current += 1;
      savingRef.current = null;
    };
  }, [isLoggedIn, user?.id, requestGeneration]);

  useEffect(() => {
    if (!toast) return undefined;
    const timer = setTimeout(() => setToast(''), 2600);
    return () => clearTimeout(timer);
  }, [toast]);

  // 편집을 시작할 때와 목록이 달라졌거나 입력창에 글자가 남아 있으면 "저장하지 않은 변경"입니다.
  const sameItems = (left, right) => left.length === right.length && left.every((item, index) => item === right[index]);
  const hasUnsavedChanges = Boolean(editingKey) && (!sameItems(draftItems, originalItems) || Boolean(pendingInput.trim()));
  const unsavedRef = useRef(false);
  unsavedRef.current = hasUnsavedChanges;

  // 화면 이동(탭·건강검진·설정·브라우저 뒤로 가기) 전에 묻도록 내비게이터에 알립니다. 화면이 사라지면 해제합니다.
  useEffect(() => {
    // 저장 요청이 진행 중이면 'saving'을 알려, 응답이 오기 전에 화면이 사라지지 않게 합니다.
    registerLeaveGuard?.(() => (savingRef.current ? 'saving' : unsavedRef.current));
    return () => registerLeaveGuard?.(null);
  }, [registerLeaveGuard]);

  // 요청이 끝나 화면에 반영된 뒤(커밋 후) 알립니다. 보류된 이동은 이 시점의 변경 여부로 이어 가거나 다시 묻습니다.
  useEffect(() => {
    if (!saving) onSaveSettled?.();
  }, [saving]);

  // 웹에서 새로고침하거나 탭을 닫을 때는 브라우저 기본 경고만 띄울 수 있습니다(문구는 브라우저가 정함).
  useEffect(() => {
    if (Platform.OS !== 'web' || typeof window === 'undefined' || !hasUnsavedChanges) return undefined;
    const warn = event => {
      event.preventDefault();
      event.returnValue = '';
    };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [hasUnsavedChanges]);

  const startEditing = section => {
    if (savingRef.current || editingKey || loading || loadError) return;
    const stored = healthProfile?.[section.key] ?? [];
    setOriginalItems(stored);
    setDraftItems(stored);
    setEditConflict(false);
    setReviewNotice('');
    setEditError('');
    setToast('');
    setPendingInput('');
    setEditingKey(section.key);
  };

  const cancelEditing = () => {
    if (savingRef.current) return;
    setEditingKey(null);
    setDraftItems([]);
    setPendingInput('');
    setEditError('');
    setEditConflict(false);
    setReviewNotice('');
    if (editConflict) loadProfile();
  };

  const appendItem = (section, rawValue) => {
    const value = rawValue.replace(/\s+/g, ' ').trim();
    if (!value) return draftItems;
    // 알레르기는 "ㄸㅋ", "땅ㅋ"처럼 초성이나 조합 중인 낱자가 섞인 값을 실제 항목으로 저장하지 않습니다.
    if (section.key === 'allergies' && hasLooseJamo(value)) {
      setEditError(`완성된 이름이 아니라 등록하지 않았어요(‘${value}’). 후보에서 고르거나 이름을 끝까지 입력해 주세요.`);
      return null;
    }
    if (value.length > MAX_PROFILE_ITEM_LENGTH) {
      setEditError(`${section.title} 항목은 ${MAX_PROFILE_ITEM_LENGTH}자 이하로 입력해 주세요.`);
      return null;
    }
    if (draftItems.some(item => item.toLocaleLowerCase('ko-KR') === value.toLocaleLowerCase('ko-KR'))) {
      setEditError('이미 추가한 항목이에요.');
      return null;
    }
    if (draftItems.length >= MAX_PROFILE_ITEMS) {
      setEditError(`${section.title}${eun(section.title)} ${MAX_PROFILE_ITEMS}개까지 등록할 수 있어요.`);
      return null;
    }
    return [...draftItems, value];
  };

  const addItem = (section, value) => {
    if (savingRef.current || !value.trim()) return false;
    const nextItems = appendItem(section, value);
    if (!nextItems) return false;
    setDraftItems(nextItems);
    setEditError('');
    return true;
  };

  const removeItem = item => {
    if (savingRef.current) return;
    setDraftItems(previous => previous.filter(value => value !== item));
    setEditError('');
  };

  // 지운 항목을 되돌리면 원래 순서 자리로 돌려놓습니다(지웠다 되돌리면 변경 없음으로 보이게).
  const restoreItem = item => {
    if (savingRef.current || !originalItems.includes(item) || draftItems.includes(item)) return;
    // 되돌리기도 추가와 같은 기준(대소문자 무시 중복, 최대 개수)을 지킵니다.
    if (draftItems.some(value => value.toLocaleLowerCase('ko-KR') === item.toLocaleLowerCase('ko-KR'))) {
      setEditError(`같은 항목이 이미 있어 ‘${item}’을(를) 되돌리지 않았어요.`);
      return;
    }
    if (draftItems.length >= MAX_PROFILE_ITEMS) {
      setEditError(`${MAX_PROFILE_ITEMS}개까지 등록할 수 있어 되돌리지 않았어요. 다른 항목을 지운 뒤 다시 시도해 주세요.`);
      return;
    }
    const kept = originalItems.filter(value => value === item || draftItems.includes(value));
    const added = draftItems.filter(value => !originalItems.includes(value));
    setDraftItems([...kept, ...added]);
    setEditError('');
  };

  const runEditRequest = async (action, failure) => {
    const request = {};
    savingRef.current = request;
    setSaving(true);
    setEditError('');
    const current = () => savingRef.current === request && isCurrentSession(requestGeneration);
    try {
      await action(current);
    } catch (error) {
      if (current() && !isAuthError(error)) failure(error);
    } finally {
      if (savingRef.current === request) {
        savingRef.current = null;
        setSaving(false);
      }
    }
  };

  const reviewLatest = async section => {
    if (savingRef.current || !editConflict || editingKey !== section.key || !token) return;
    await runEditRequest(async current => {
      const { data } = await getHealthProfile(token, requestGeneration);
      if (!current()) return;
      const profile = readProfileResponse(data);
      const latest = profile[section.key];
      const original = new Set(originalItems);
      const draft = new Set(draftItems);
      const updated = new Set(latest.map(item => item.toLocaleLowerCase('ko-KR')));
      const added = draftItems.filter(item => !original.has(item) && !updated.has(item.toLocaleLowerCase('ko-KR')));
      const removalsToReview = latest.some(item => original.has(item) && !draft.has(item));
      setHealthProfile(profile);
      setOriginalItems(latest);
      setDraftItems([...latest, ...added]);
      setReviewNotice(removalsToReview
        ? '최신 목록을 반영했어요. 지우려던 항목은 목록에서 다시 선택해 주세요.'
        : '최신 목록을 반영했어요. 저장할 항목을 확인해 주세요.');
      setEditConflict(false);
    }, error => setEditError(getApiErrorMessage(error, '최신 정보를 불러오지 못했어요. 입력 내용은 유지됩니다.')));
  };

  const persistSection = async (section, pendingValue) => {
    if (savingRef.current || editConflict || editingKey !== section.key) return;
    if (!isLoggedIn || !token) {
      setEditError('다시 로그인한 뒤 건강 정보를 저장해 주세요.');
      return;
    }
    const items = appendItem(section, pendingValue);
    if (!items) return;
    if (items.length > MAX_PROFILE_ITEMS) {
      setEditError(`${section.title}${eun(section.title)} ${MAX_PROFILE_ITEMS}개까지 저장할 수 있어요.`);
      return;
    }
    await runEditRequest(async current => {
      const response = await updateHealthProfileSection(section.key, originalItems, items, token, requestGeneration);
      if (!current()) return;
      const nextProfile = readProfileResponse(response.data);
      setHealthProfile(nextProfile);
      setEditingKey(null);
      setDraftItems([]);
      setPendingInput('');
      setToast(`${section.title} 정보를 저장했어요.`);
    }, error => {
      if (error.response?.status === 409) {
        setEditConflict(true);
        setReviewNotice('');
      } else {
        setEditError(getApiErrorMessage(error, '저장하지 못했어요. 입력 내용은 유지됩니다. 다시 시도해 주세요.'));
      }
    });
  };

  return (
    <View style={styles.container}>
      {!webMode ? (
        <View style={styles.mobileHeader}>
          <IconButton icon="menu" label="메뉴 열기" onPress={onToggleSidebar} />
          <View style={styles.mobileHeaderCopy}>
            <Text style={styles.mobileTitle}>건강 프로필</Text>
            <Text style={styles.mobileSubtitle}>추천에 반영할 기준</Text>
          </View>
        </View>
      ) : null}

      <KeyboardAvoidingView behavior={Platform.OS === 'ios' ? 'padding' : undefined} style={styles.fill}>
        <ScrollView keyboardShouldPersistTaps="handled" showsVerticalScrollIndicator={false} contentContainerStyle={personalPage.content}>
          <View>
            <Text accessibilityRole="header" aria-level={1} style={personalPage.title}>건강 정보</Text>
            <Text style={personalPage.description}>알레르기, 식단 제한, 건강 목표 등을 등록하면 식사를 추천할 때 참고해요.</Text>
          </View>
          <View style={styles.healthNotice}>
            <Ionicons name="information-circle-outline" size={18} color={color.brandText} />
            <Text style={styles.healthNoticeText}>{MEDICAL_NOTICE_TEXT.health}</Text>
          </View>

          <View style={styles.sectionIntro}>
            <SectionHeader title="등록한 건강 정보"
              description={editingKey ? '편집 중인 항목을 저장하거나 취소한 뒤 다른 항목을 수정할 수 있어요.' : '필요한 항목의 추가 버튼을 눌러 등록하세요.'} />
          </View>

          {loading ? (
            <View style={personalPage.section}>
              {PROFILE_SECTIONS.map(section => (
                <Skeleton key={section.key} height={57} style={styles.skeletonRow} />
              ))}
            </View>
          ) : loadError ? (
            <ErrorState description={getApiErrorMessage(loadError, '건강 정보를 불러오지 못했어요. 다시 불러온 뒤 수정할 수 있어요.')} onAction={loadProfile} />
          ) : (
            <FocusKeeper>
            {!setupSkipped && !editingKey && needsFirstSetup(healthProfile) && (
              <View style={[personalPage.section, styles.firstSetup]}>
                <Text accessibilityRole="header" aria-level={2} style={personalPage.sectionTitle}>피할 재료가 있나요?</Text>
                <Text style={styles.checkupText}>알레르기가 있는 재료를 등록하면 레시피를 보여 주기 전에 그 재료가 있는지 따로 검사해요.</Text>
                <Text style={styles.checkupText}>싫어하는 재료는 알레르기로 등록하지 말고, 대화에서 ‘오이 빼고 알려줘’처럼 말해 주세요.</Text>
                <View style={styles.firstSetupActions}>
                  <Button label="피할 재료 등록" onPress={() => startEditing(PROFILE_SECTIONS.find(section => section.key === 'allergies'))} />
                  <Button variant="secondary" label="나중에" onPress={() => setSetupSkipped(true)} />
                </View>
              </View>
            )}
            {setupSkipped && needsFirstSetup(healthProfile) && (
              <Text accessibilityLiveRegion="polite" style={styles.setupNote}>아직 등록한 정보가 없어요. 알레르기가 없다고 저장한 것은 아니에요.</Text>
            )}
            <Card style={styles.profileList}>
              {PROFILE_SECTIONS.map(section => (
                <HealthProfileCard
                  key={section.key}
                  section={section}
                  items={editingKey === section.key ? draftItems : normalizeHealthProfile(healthProfile)[section.key]}
                  editing={editingKey === section.key}
                  disabled={Boolean(editingKey && editingKey !== section.key)}
                  saving={saving}
                  error={editingKey !== section.key ? '' : editError || (editConflict
                    ? '다른 화면에서 이 항목을 먼저 바꿨어요. 최신 목록을 불러와 이어서 수정할 수 있어요.' : '')}
                  notice={editingKey === section.key ? reviewNotice : ''}
                  onReviewLatest={editConflict && editingKey === section.key ? () => reviewLatest(section) : undefined}
                  onEdit={() => startEditing(section)}
                  onCancel={cancelEditing}
                  onSave={value => persistSection(section, value)}
                  onAdd={value => addItem(section, value)}
                  onRemove={removeItem}
                  onRestore={restoreItem}
                  originalItems={editingKey === section.key ? originalItems : undefined}
                  unsaved={editingKey === section.key && hasUnsavedChanges}
                  onInputChange={editingKey === section.key ? setPendingInput : undefined}
                />
              ))}
            </Card>
            {!!goalPriorityNotice(healthProfile) && <Text style={[styles.setupNote, styles.goalNote]}>{goalPriorityNotice(healthProfile)}</Text>}
            </FocusKeeper>
          )}

          <View style={[personalPage.section, styles.checkupCta, isTablet && styles.checkupCtaWide]}>
            <View style={styles.checkupCopy}>
              <Text style={personalPage.sectionTitle} accessibilityRole="header" aria-level={2}>건강검진 분석</Text>
              <Text style={styles.checkupText}>검진 수치를 입력하고 식사에서 고려할 내용을 확인해요.</Text>
            </View>
            <Button variant="secondary" label="건강검진 분석 보기" icon="arrow-forward" onPress={() => onNavigate?.('health-checkup')} />
          </View>
        </ScrollView>
      </KeyboardAvoidingView>

      <Toast visible={Boolean(toast)} message={toast} tone="success" />
    </View>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1, backgroundColor: color.canvas },
  fill: { flex: 1 },
  mobileHeader: { minHeight: size.header, paddingHorizontal: spacing.xs, paddingTop: Platform.OS === 'android' ? spacing.lg : 0, flexDirection: 'row', alignItems: 'center', backgroundColor: color.surface, borderBottomWidth: 1, borderBottomColor: color.borderSubtle },
  mobileHeaderCopy: { flex: 1, paddingHorizontal: spacing.xs },
  mobileTitle: { ...typography.label, fontSize: 16, color: color.text },
  mobileSubtitle: { ...typography.caption, color: color.textMuted, marginTop: 1 },
  healthNotice: { flexDirection: 'row', alignItems: 'flex-start', gap: spacing.xs, marginTop: spacing.md, padding: spacing.sm, backgroundColor: color.surfaceTint, borderRadius: 8 },
  healthNoticeText: { ...typography.bodySmall, color: color.textSecondary, flex: 1 },
  sectionIntro: { marginTop: spacing.xl, marginBottom: spacing.md },
  profileList: { paddingVertical: 0, borderColor: color.border },
  firstSetup: { gap: spacing.xs, marginBottom: spacing.md },
  firstSetupActions: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.sm, marginTop: spacing.sm },
  setupNote: { ...typography.bodySmall, color: color.textSecondary, marginBottom: spacing.md },
  goalNote: { marginTop: spacing.sm, marginBottom: 0 },
  skeletonRow: { marginBottom: spacing.xs },
  checkupCta: { marginTop: spacing.xl, gap: spacing.sm },
  checkupCtaWide: { flexDirection: 'row', alignItems: 'center' },
  checkupCopy: { flex: 1 },
  checkupText: { ...typography.body, color: color.textSecondary, marginTop: spacing.xxs },
});
