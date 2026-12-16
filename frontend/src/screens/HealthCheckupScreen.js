import React, { useEffect, useRef, useState } from 'react';
import { KeyboardAvoidingView, Platform, ScrollView, StyleSheet, Text, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import * as Crypto from 'expo-crypto';
import { useAuth } from '../context/AuthContext';
import { getCheckupSubmission, getHealthCheckupAnalysis, getLatestHealthCheckup, saveHealthCheckup } from '../api/healthCheckups';
import { getApiErrorMessage, isAuthError } from '../utils/apiError';
import { readCheckupSubmission, writeCheckupSubmission } from '../utils/checkupSubmission';
import { Button, Card, IconButton, Input, SectionHeader, Skeleton, Tabs, Toast } from '../components/common';
import CheckupAnalysis from '../components/health/CheckupAnalysis';
import useResponsive from '../hooks/useResponsive';
import {
  calculateBmi,
  CHECKUP_GROUPS,
  checkupToForm,
  checkupToPayload,
  createDemoCheckupForm,
  createEmptyCheckupForm,
  validateCheckupForm,
} from '../features/health/checkupModel';
import { personalPage } from '../theme/personalPage';
import { color, radius, size, spacing, typography } from '../theme/tokens';

// 화면 보기 전환 탭(분석 결과 / 입력)
const VIEW_ITEMS = [
  { id: 'analysis', label: '분석 결과' },
  { id: 'input', label: '검진 수치 입력' },
];

/**
 * 건강검진 분석 화면입니다.
 * - 분석 결과 탭: 최신 검진 수치와 서버 분석 결과(CheckupAnalysis)
 * - 입력 탭: 검진 수치 입력 폼. 키/몸무게를 입력하면 BMI를 자동 계산합니다(사용자가 BMI를 직접 입력한 경우는 제외).
 */
export default function HealthCheckupScreen({ onToggleSidebar, onNavigate, webMode = false }) {
  const { token, user, requestGeneration, isCurrentSession } = useAuth();
  const { isTablet } = useResponsive();
  const [view, setView] = useState('analysis');
  const [form, setForm] = useState(createEmptyCheckupForm);
  // undefined는 조회 전 또는 실패, null은 서버가 확인한 기록 없음입니다.
  const [latest, setLatest] = useState(undefined);
  const [analysis, setAnalysis] = useState(null);
  const [loading, setLoading] = useState(Boolean(token));
  const [saving, setSaving] = useState(false);
  const [restoredOwner, setRestoredOwner] = useState(null);
  const [receipt, setReceipt] = useState(null);
  const [loadError, setLoadError] = useState('');
  const [saveError, setSaveError] = useState('');
  const [toast, setToast] = useState('');
  const hasDraft = useRef(false);
  const savePending = useRef(false);
  const saveAttempt = useRef(null);
  const receiptPending = useRef(null);
  const owner = user?.id ?? null;
  const checkingReceipt = receipt === 'checking';
  const hasSubmittedValues = Boolean(saveAttempt.current?.payload);
  const awaitingRecovery = receipt === 'unknown' && !hasSubmittedValues;
  const submissionUnavailable = owner == null || restoredOwner !== owner || checkingReceipt || awaitingRecovery;
  const formLocked = submissionUnavailable || saving || (Boolean(receipt) && hasSubmittedValues);
  const loadVersion = useRef(0);
  const mounted = useRef(false);
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);
  const canUpdate = () => mounted.current && isCurrentSession(requestGeneration);
  // BMI를 사용자가 직접 입력했는지 여부. true면 키/몸무게가 바뀌어도 BMI를 덮어쓰지 않습니다.
  const [bmiManuallyEdited, setBmiManuallyEdited] = useState(false);

  // 최신 검진과 분석 결과를 동시에 불러옵니다. 검진 기록이 없으면(204) 입력 탭으로 바로 보냅니다.
  const loadCheckup = async () => {
    if (!token) {
      setLoading(false);
      return;
    }
    const version = ++loadVersion.current;
    setLoading(true);
    setLoadError('');
    const [latestResult, analysisResult] = await Promise.allSettled([
      getLatestHealthCheckup(token, requestGeneration),
      getHealthCheckupAnalysis(token, requestGeneration),
    ]);
    if (version !== loadVersion.current || !canUpdate()) return;

    const latestResponse = latestResult.status === 'fulfilled' ? latestResult.value : null;
    const nextLatest = latestResponse?.status === 204 ? null
      : latestResponse?.data?.id != null ? latestResponse.data : undefined;
    const nextAnalysis = analysisResult.status === 'fulfilled' ? analysisResult.value.data : null;
    const analysisMatches = nextLatest?.id != null && nextAnalysis?.checkupId === nextLatest.id
      && typeof nextAnalysis.summary === 'string' && Array.isArray(nextAnalysis.risks)
      && Array.isArray(nextAnalysis.recommendationPolicies) && Array.isArray(nextAnalysis.foodGuides);
    setLatest(nextLatest);
    setAnalysis(analysisMatches ? nextAnalysis : null);
    if (nextLatest !== undefined && !hasDraft.current) {
      setForm(nextLatest ? checkupToForm(nextLatest) : createEmptyCheckupForm());
      setBmiManuallyEdited(Boolean(nextLatest?.bmi));
      if (nextLatest === null) setView('input');
    }
    if (nextLatest === undefined && !isAuthError(latestResult.reason)) {
      setLoadError('최근 검진 기록을 불러오지 못했어요.');
    } else if (nextLatest && !analysisMatches && !isAuthError(analysisResult.reason)) {
      setLoadError('검진 수치는 확인했지만 이 기록의 분석 결과를 불러오지 못했어요.');
    }
    setLoading(false);
  };

  useEffect(() => {
    loadCheckup();
    return () => { loadVersion.current += 1; };
  }, [token, requestGeneration]);

  const confirmSubmission = async (attempt = saveAttempt.current) => {
    if (!attempt || attempt.owner !== owner || savePending.current || receiptPending.current) return;
    receiptPending.current = attempt;
    setReceipt('checking');
    const isCurrentAttempt = () => canUpdate() && saveAttempt.current === attempt;
    try {
      const response = await getCheckupSubmission(token, attempt.requestId, requestGeneration);
      if (!isCurrentAttempt()) return;
      if (response.data?.saved === false) {
        setReceipt('not-found');
        if (attempt.recovered && !hasDraft.current) {
          hasDraft.current = true;
          setForm({ ...createEmptyCheckupForm(), checkupDate: '' });
          setBmiManuallyEdited(false);
          setView('input');
        }
        return;
      }
      if (response.data?.saved !== true) throw new Error('저장 상태가 확인되지 않았습니다.');
      await writeCheckupSubmission(attempt.owner, null, attempt.requestId);
      if (!isCurrentAttempt()) return;
      saveAttempt.current = null;
      setReceipt(null);
      setSaveError('');
      if (attempt.payload || !hasDraft.current) {
        hasDraft.current = false;
        setView('analysis');
      }
      setToast('이전에 보낸 검진 기록이 저장됐어요.');
      loadCheckup();
    } catch {
      if (isCurrentAttempt()) setReceipt('unknown');
    } finally {
      if (receiptPending.current === attempt) receiptPending.current = null;
    }
  };

  useEffect(() => {
    if (!token || owner == null || saveAttempt.current?.owner === owner) return undefined;
    let active = true;
    setReceipt(null);
    readCheckupSubmission(owner).then(requestId => {
      if (!active || !canUpdate()) return;
      if (requestId) {
        const attempt = { owner, requestId, recovered: true };
        saveAttempt.current = attempt;
        confirmSubmission(attempt);
      }
      setRestoredOwner(owner);
    });
    return () => { active = false; };
  }, [token, owner, requestGeneration]);

  useEffect(() => {
    if (!toast) return undefined;
    const timeout = setTimeout(() => setToast(''), 2800);
    return () => clearTimeout(timeout);
  }, [toast]);

  // 입력값을 폼에 반영하고, 키/몸무게가 바뀌면 BMI를 다시 계산합니다.
  const updateField = (key, value) => {
    if (formLocked || savePending.current || receiptPending.current) return;
    hasDraft.current = true;
    setSaveError('');
    if (key === 'bmi') setBmiManuallyEdited(Boolean(value));
    setForm(previous => {
      const next = { ...previous, [key]: value };
      if ((key === 'height' || key === 'weight') && !bmiManuallyEdited) {
        const bmi = calculateBmi(next.height, next.weight);
        next.bmi = bmi == null ? '' : String(bmi);
      }
      return next;
    });
  };

  // 체험용 예시 수치로 폼을 채웁니다.
  const fillDemo = () => {
    if (formLocked || savePending.current || receiptPending.current) return;
    hasDraft.current = true;
    setSaveError('');
    const demo = createDemoCheckupForm();
    demo.bmi = String(calculateBmi(demo.height, demo.weight));
    setForm(demo);
    setBmiManuallyEdited(false);
    setView('input');
  };

  // 입력 내용을 마지막으로 저장된 검진 값(없으면 빈 폼)으로 되돌립니다.
  const resetForm = () => {
    if (formLocked || savePending.current || receiptPending.current) return;
    hasDraft.current = false;
    setSaveError('');
    setForm(latest ? checkupToForm(latest) : createEmptyCheckupForm());
    setBmiManuallyEdited(Boolean(latest?.bmi));
  };

  // 폼을 검증한 뒤 저장하고, 새 분석 결과를 다시 불러와 분석 탭으로 전환합니다.
  const persist = async () => {
    if (savePending.current || receiptPending.current || submissionUnavailable) return;
    const validationError = validateCheckupForm(form);
    if (validationError) {
      setSaveError(validationError);
      return;
    }
    savePending.current = true;
    setSaving(true);
    setSaveError('');
    const previous = saveAttempt.current;
    let attempt;
    try {
      attempt = previous?.owner === owner ? previous : { owner, requestId: Crypto.randomUUID() };
      attempt.payload ??= checkupToPayload(form);
      saveAttempt.current = attempt;
      if (attempt !== previous) {
        await writeCheckupSubmission(owner, attempt.requestId);
      }
      if (!canUpdate()) return;
      const response = await saveHealthCheckup(attempt.payload, token, attempt.requestId, requestGeneration);
      if (response.data?.id == null) throw new Error('저장 결과를 확인하지 못했어요. 다시 확인해 주세요.');
      await writeCheckupSubmission(owner, null, attempt.requestId);
      if (!canUpdate()) return;
      saveAttempt.current = null;
      setReceipt(null);
      hasDraft.current = false;
      await loadCheckup();
      if (!canUpdate()) return;
      setView('analysis');
      setToast('검진 수치를 저장했어요.');
    } catch (nextError) {
      const firstRejected = attempt && attempt !== previous && [400, 403, 422].includes(nextError?.response?.status);
      if (firstRejected) await writeCheckupSubmission(owner, null, attempt.requestId);
      if (canUpdate() && !isAuthError(nextError)) {
        if (firstRejected) saveAttempt.current = null;
        setReceipt(!attempt || firstRejected ? null : 'unknown');
        setSaveError(getApiErrorMessage(nextError, '저장 결과를 확인하지 못했어요. 입력 내용은 유지됩니다.'));
      }
    } finally {
      savePending.current = false;
      if (canUpdate()) setSaving(false);
    }
  };


  return (
    <View style={styles.container}>
      {!webMode ? (
        <View style={styles.mobileHeader}>
          <IconButton icon="menu" label="메뉴 열기" onPress={onToggleSidebar} />
          <View style={styles.mobileHeaderCopy}>
            <Text style={styles.mobileTitle}>건강검진 분석</Text>
            <Text style={styles.mobileSubtitle}>검진 수치를 식단 기준으로</Text>
          </View>
        </View>
      ) : null}

      <KeyboardAvoidingView behavior={Platform.OS === 'ios' ? 'padding' : undefined} style={styles.fill}>
        <ScrollView keyboardShouldPersistTaps="handled" showsVerticalScrollIndicator={false} contentContainerStyle={personalPage.content}>
          <View style={styles.pageIntro}>
            <View>
              <Text accessibilityRole="header" aria-level={1} style={personalPage.title}>건강검진 분석</Text>
              <Text style={personalPage.description}>검진 결과를 입력하고 식사에서 고려할 내용을 확인해요.</Text>
            </View>
            {latest && !loading && (
              <View style={styles.checkupMeta}>
                <Text style={styles.statusLabel}>최근 검진일</Text>
                <Text style={styles.statusDate}>{latest.checkupDate || '날짜 미입력'}</Text>
              </View>
            )}
            <Tabs items={VIEW_ITEMS} value={view} onChange={setView} style={styles.tabs} />
          </View>

          {loadError && !loading ? (
            <View style={styles.partialNotice}>
              <Ionicons name="cloud-offline-outline" size={18} color={color.info} />
              <Text style={styles.partialText} accessibilityRole="alert">{loadError}</Text>
              <Button label="검진 정보 다시 불러오기" size="sm" variant="secondary" disabled={saving} onPress={loadCheckup} />
            </View>
          ) : null}

          {receipt ? (
            <View style={styles.partialNotice}>
              <Text style={styles.partialText} accessibilityLiveRegion="polite">
                {checkingReceipt ? '이전에 보낸 검진 기록의 저장 여부를 확인하고 있어요.'
                  : receipt === 'not-found' ? '아직 저장된 기록을 찾지 못했어요. 같은 요청으로 저장을 다시 시도할 수 있어요.'
                  : '저장 결과를 확인해 주세요. 처음 보낸 수치가 있으면 그대로 다시 보낼 수 있어요.'}
              </Text>
              <Button label="저장 결과 확인" size="sm" variant="secondary" loading={checkingReceipt}
                disabled={saving} onPress={() => confirmSubmission()} />
            </View>
          ) : null}

          {loading ? (
            <View style={styles.loading}>
              <Skeleton width="34%" height={28} />
              <Skeleton height={150} style={styles.loadingBlock} />
              <View style={[styles.loadingGrid, isTablet && styles.loadingGridWide]}>
                <Skeleton height={210} style={styles.loadingCard} />
                <Skeleton height={210} style={styles.loadingCard} />
              </View>
            </View>
          ) : view === 'analysis' ? (
            latest !== undefined && <CheckupAnalysis
              latest={latest}
              analysis={analysis}
              onStartInput={() => setView('input')}
              onAskAi={() => onNavigate?.('chat')}
              wide={isTablet}
            />
          ) : (
            <View style={styles.formArea}>
              <SectionHeader
                title={latest === null ? '첫 검진 결과 등록' : '검진 결과 등록'}
                description="빈 항목은 건너뛰어도 됩니다. 검진일과 확인 가능한 주요 수치만 정확히 입력해 주세요."
              />

              <Button variant="secondary" size="sm" label="예시 수치 채우기" icon="flask-outline" onPress={fillDemo} disabled={formLocked} style={styles.demoButton} />

              <Card style={styles.inputNotice}>
                <Ionicons name="lock-closed-outline" size={19} color={color.brandText} />
                <View style={styles.inputNoticeCopy}>
                  <Text style={styles.inputNoticeTitle}>입력한 검진 정보는 내 계정에 저장됩니다</Text>
                  <Text style={styles.inputNoticeText}>수치 자체를 피드에 공개하지 않으며, 개인화된 식단 추천을 만드는 데 사용합니다.</Text>
                </View>
              </Card>

              <View style={styles.formGroups}>
                {CHECKUP_GROUPS.map(group => (
                  <Card key={group.id} style={styles.formCard}>
                    <View style={styles.formHeader}>
                      <View style={styles.formHeaderCopy}>
                        <Text style={styles.formTitle}>{group.title}</Text>
                        <Text style={styles.formDescription}>{group.description}</Text>
                      </View>
                    </View>
                    <View style={[styles.fieldGrid, isTablet && styles.fieldGridWide]}>
                      {group.fields.map(field => (
                        <Input
                          key={field.key}
                          label={`${field.label}${field.unit ? ` · ${field.unit}` : ''}`}
                          value={form[field.key] || ''}
                          onChangeText={value => updateField(field.key, value)}
                          editable={!formLocked}
                          placeholder={field.placeholder}
                          keyboardType={field.keyboardType}
                          autoCapitalize="none"
                          maxLength={field.type === 'date' ? 10 : 12}
                          help={field.key === 'bmi' && form.bmi ? (bmiManuallyEdited ? '직접 입력한 값' : '키와 몸무게로 자동 계산한 값') : undefined}
                          style={[styles.field, isTablet && styles.fieldWide]}
                        />
                      ))}
                    </View>
                  </Card>
                ))}
              </View>

              <Card style={[styles.saveBar, isTablet && styles.saveBarWide]}>
                <View style={styles.saveCopy}>
                  <Text style={styles.saveTitle}>입력 내용을 확인했나요?</Text>
                  <Text style={styles.saveText}>가장 최근 검진일의 기록을 분석과 AI 추천에 사용합니다.</Text>
                  {!!saveError && <Text accessibilityRole="alert" style={styles.saveError}>{saveError}</Text>}
                </View>
                <View style={styles.saveActions}>
                  <Button variant="ghost" label="입력 되돌리기" onPress={resetForm} disabled={formLocked || latest === undefined} />
                  <Button label={hasSubmittedValues && receipt ? '같은 수치 다시 보내기' : '저장하고 분석 보기'} icon="analytics-outline" onPress={persist}
                    loading={saving} disabled={submissionUnavailable} />
                </View>
              </Card>
            </View>
          )}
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
  pageIntro: { gap: spacing.md, marginBottom: spacing.lg },
  checkupMeta: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.xs, alignItems: 'center' },
  statusLabel: { ...typography.bodySmall, color: color.textSecondary },
  statusDate: { ...typography.label, color: color.text },
  tabs: { width: '100%', maxWidth: 430 },
  demoButton: { alignSelf: 'flex-start' },
  partialNotice: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', gap: spacing.xs, backgroundColor: color.safety.partialBg, borderRadius: radius.md, padding: spacing.md, marginBottom: spacing.lg },
  partialText: { ...typography.bodySmall, color: color.info, flexGrow: 1, flexShrink: 1 },
  loading: { gap: spacing.md },
  loadingBlock: { marginTop: spacing.sm },
  loadingGrid: { gap: spacing.md },
  loadingGridWide: { flexDirection: 'row' },
  loadingCard: { flex: 1 },
  formArea: { gap: spacing.md },
  inputNotice: { flexDirection: 'row', alignItems: 'flex-start', gap: spacing.sm, backgroundColor: color.surfaceTint, borderColor: color.border },
  inputNoticeCopy: { flex: 1 },
  inputNoticeTitle: { ...typography.label, color: color.text },
  inputNoticeText: { ...typography.body, color: color.textSecondary, marginTop: 2 },
  formGroups: { gap: spacing.md },
  formCard: { borderColor: color.border },
  formHeader: { flexDirection: 'row', alignItems: 'flex-start', gap: spacing.md, paddingBottom: spacing.lg, borderBottomWidth: 1, borderBottomColor: color.borderSubtle },
  formHeaderCopy: { flex: 1 },
  formTitle: { ...typography.h3, color: color.text },
  formDescription: { ...typography.body, color: color.textSecondary, marginTop: 3 },
  fieldGrid: { gap: spacing.md, marginTop: spacing.lg },
  fieldGridWide: { flexDirection: 'row', flexWrap: 'wrap' },
  field: { width: '100%' },
  fieldWide: { width: '48.9%' },
  saveBar: { gap: spacing.lg, borderColor: color.border },
  saveBarWide: { flexDirection: 'row', alignItems: 'center' },
  saveCopy: { flex: 1 },
  saveTitle: { ...typography.h3, color: color.text },
  saveText: { ...typography.body, color: color.textSecondary, marginTop: 4 },
  saveError: { ...typography.bodySmall, color: color.error, marginTop: spacing.xs },
  saveActions: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.xs },
});
