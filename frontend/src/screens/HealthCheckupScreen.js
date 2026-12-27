import React, { useEffect, useRef, useState } from 'react';
import { KeyboardAvoidingView, Platform, ScrollView, StyleSheet, Text, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import * as Crypto from 'expo-crypto';
import { useAuth } from '../context/AuthContext';
import { getCheckupSubmission, getHealthCheckupAnalysis, getCheckupHistory, correctCheckup, deleteCheckup, changeWeightGoal, saveHealthCheckup } from '../api/healthCheckups';
import { getApiErrorMessage, isAuthError } from '../utils/apiError';
import { readCheckupSubmission, writeCheckupSubmission } from '../utils/checkupSubmission';
import { AppModal, MedicalNotice, Button, Card, IconButton, Input, SectionHeader, Skeleton, Tabs, Toast } from '../components/common';
import CheckupAnalysis from '../components/health/CheckupAnalysis';
import CheckupReport, { dateLabel, HistoryList, Ruler } from '../components/health/CheckupReport';
import { readHistory, matchesAnalysis, duplicateDate, previewCorrection, RULERS } from '../features/health/checkupHistory';
import useResponsive from '../hooks/useResponsive';
import {
  calculateBmi, CHECKUP_FIELDS, parseCheckupNumber, today,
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
  { id: 'analysis', label: '검진 결과' },
  { id: 'history', label: '검진 이력' },
  { id: 'input', label: '새 검진' },
];

/**
 * 건강검진 분석 화면입니다.
 * - 분석 결과 탭: 최신 검진 수치와 서버 분석 결과(CheckupAnalysis)
 * - 입력 탭: 검진 수치 입력 폼. 키/몸무게를 입력하면 BMI를 자동 계산합니다(사용자가 BMI를 직접 입력한 경우는 제외).
 */
export default function HealthCheckupScreen({ onToggleSidebar, onNavigate, registerLeaveGuard, onSaveSettled, webMode = false }) {
  const { token, user, requestGeneration, isCurrentSession } = useAuth();
  const { isTablet } = useResponsive();
  const [view, setView] = useState('analysis');
  const [form, setForm] = useState(createEmptyCheckupForm);
  // undefined는 조회 전 또는 실패, null은 서버가 확인한 기록 없음입니다.
  const [latest, setLatest] = useState(undefined);
  const [records, setRecords] = useState([]);
  const [selectedId, setSelectedId] = useState(null);
  const [editing, setEditing] = useState(null);
  const [goal, setGoal] = useState(null);
  const [goalText, setGoalText] = useState('');
  const [modal, setModal] = useState(null);
  const [operationError, setOperationError] = useState('');
  const [fieldError, setFieldError] = useState(null);
  const [conflict, setConflict] = useState(false);
  const scroll = useRef(null);
  const fieldRefs = useRef({});
  const selected = records.find(r => r.id === selectedId) ?? latest;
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
  // 예시 수치로 채운 폼인지 여부. true인 동안에는 저장하지 않습니다(가짜 수치가 실제 기록·분석·AI 추천에 쓰이지 않도록).
  const [demoMode, setDemoMode] = useState(false);
  // 예시를 채우기 직전의 입력 상태. 예시 체험을 끝내면 이 값으로 되돌립니다(화면을 벗어나면 함께 사라짐).
  const draftBeforeDemo = useRef(null);

  const dirty = useRef(false);
  dirty.current = hasDraft.current || (modal?.kind === 'goal' && goalText !== String(goal ?? ''));
  useEffect(() => {
    registerLeaveGuard?.(() => savePending.current ? 'saving' : dirty.current);
    return () => registerLeaveGuard?.(null);
  }, [registerLeaveGuard]);
  useEffect(() => { if (!saving) onSaveSettled?.(); }, [saving]);
  useEffect(() => {
    if (Platform.OS !== 'web' || typeof window === 'undefined') return;
    const warn = event => {
      if (!dirty.current && !savePending.current) return;
      event.preventDefault();
      event.returnValue = '';
    };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, []);
  useEffect(() => { scroll.current?.scrollTo({ y: 0, animated: false }); }, [view, selectedId]);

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
      getCheckupHistory(token, requestGeneration),
      getHealthCheckupAnalysis(token, requestGeneration),
    ]);
    if (version !== loadVersion.current || !canUpdate()) return;

    const latestResponse = latestResult.status === 'fulfilled' ? latestResult.value : null;
    const history = readHistory(latestResponse?.data, owner);
    const nextLatest = history ? history.records[0] ?? null : undefined;
    const nextAnalysis = analysisResult.status === 'fulfilled' ? analysisResult.value.data : null;
    const analysisMatches = matchesAnalysis(nextLatest, nextAnalysis);
    setRecords(history?.records ?? []);
    setGoal(history?.weightGoal ?? null);
    setLatest(nextLatest);
    setAnalysis(analysisMatches ? nextAnalysis : null);
    if (nextLatest !== undefined && !hasDraft.current && !editing) {
      setForm(createEmptyCheckupForm());
      setBmiManuallyEdited(false);
      setDemoMode(false);
      draftBeforeDemo.current = null;
      if (nextLatest === null) setView('analysis');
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
          setDemoMode(false);
          draftBeforeDemo.current = null;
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
        clearForm();
        setSelectedId(null);
        setView('analysis');
      }
      setToast('이전에 보낸 검진 기록이 저장됐어요.');
      loadCheckup();
    } catch (error) {
      if (error.response?.status === 410 && isCurrentAttempt()) {
        await writeCheckupSubmission(attempt.owner, null, attempt.requestId);
        if (!isCurrentAttempt()) return;
        saveAttempt.current = null;
        setReceipt(null);
        setSaveError('이미 삭제한 기록이에요. 자동으로 다시 저장하지 않아요.');
        setToast('이미 삭제한 검진 기록이에요.');
        loadCheckup();
      } else if (isCurrentAttempt()) setReceipt('unknown');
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
    setFieldError(null);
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
    if (editing) return;
    setFieldError(null);
    if (formLocked || savePending.current || receiptPending.current) return;
    // 예시를 여러 번 채워도 맨 처음 내 입력만 기억합니다.
    if (!demoMode) {
      draftBeforeDemo.current = { form, bmiManuallyEdited, hasDraft: hasDraft.current };
    }
    hasDraft.current = true;
    setSaveError('');
    const demo = createDemoCheckupForm();
    demo.bmi = String(calculateBmi(demo.height, demo.weight));
    setForm(demo);
    setBmiManuallyEdited(false);
    setDemoMode(true);
    setView('input');
  };

  // 예시 체험을 끝내고 예시를 채우기 직전의 내 입력으로 돌아갑니다.
  // 새 등록에서는 기존 검진 수치를 복사하지 않습니다.
  const exitDemo = () => {
    if (formLocked || savePending.current || receiptPending.current) return;
    const saved = draftBeforeDemo.current;
    draftBeforeDemo.current = null;
    setSaveError('');
    // 예시 전에 손댄 입력이 있었을 때만 그 초안을 복원합니다. 없었다면 새 빈 폼에서 시작합니다.
    if (saved?.hasDraft) {
      hasDraft.current = true;
      setForm(saved.form);
      setBmiManuallyEdited(saved.bmiManuallyEdited);
    } else {
      hasDraft.current = false;
      setForm(createEmptyCheckupForm());
      setBmiManuallyEdited(false);
    }
    setDemoMode(false);
  };

  // 정정 중에는 원래 기록, 신규 등록 중에는 빈 폼으로 복원합니다.
  const resetForm = () => {
    if (demoMode) return exitDemo();
    if (formLocked || savePending.current || receiptPending.current) return;
    hasDraft.current = false;
    setSaveError('');
    setFieldError(null);
    setForm(editing ? checkupToForm(editing) : createEmptyCheckupForm());
    setBmiManuallyEdited(editing?.bmi != null && editing.bmi !== calculateBmi(editing.height, editing.weight));
    setDemoMode(false);
    draftBeforeDemo.current = null;
  };

  const clearForm = () => {
    hasDraft.current = false;
    draftBeforeDemo.current = null;
    setForm(createEmptyCheckupForm());
    setBmiManuallyEdited(false);
    setEditing(null);
    setConflict(false);
    setDemoMode(false);
    setFieldError(null);
    setSaveError('');
  };

  const switchView = target => {
    if (target === view || savePending.current || loading) return;
    if (hasDraft.current || editing || demoMode) {
      if (receipt) return;
      setModal({ leave: target });
      return;
    }
    setView(target);
  };

  const beginEdit = () => {
    if (formLocked || receipt || !selected) return;
    clearForm();
    setEditing(selected);
    setForm(checkupToForm(selected));
    setBmiManuallyEdited(selected.bmi != null && selected.bmi !== calculateBmi(selected.height, selected.weight));
    setView('input');
  };

  const openAction = kind => {
    setOperationError('');
    if (kind === 'goal') setGoalText(String(goal ?? ''));
    setModal({ kind, record: selected, expected: goal, records });
  };

  const applyChange = async (kind, weight) => {
    if (savePending.current || loading || receipt || demoMode || submissionUnavailable || !canUpdate()) return;
    if (modal.records !== records) {
      setModal(null);
      setToast('이력을 다시 불러왔어요. 변경 내용을 다시 확인해 주세요.');
      return;
    }
    savePending.current = true;
    setSaving(true);
    setOperationError('');
    ++loadVersion.current;
    try {
      if (kind === 'edit') {
        const { data } = await correctCheckup(editing, checkupToPayload(form), token, requestGeneration);
        if (data?.id !== editing.id || !readHistory({ records: [data], weightGoal: null }, owner) ||
            data.version <= editing.version) throw new Error('Unconfirmed correction');
      } else if (kind === 'delete') {
        const result = await deleteCheckup(modal.record, token, requestGeneration);
        if (result.status !== 204) throw new Error('Unconfirmed deletion');
      } else {
        const result = await changeWeightGoal(modal.expected, weight, token, requestGeneration);
        if (result.status !== 204) throw new Error('Unconfirmed goal change');
      }
      if (!canUpdate()) return;
      setModal(null);
      clearForm();
      setSelectedId(kind === 'delete' ? null : selected?.id);
      setView('analysis');
      setToast(kind === 'edit' ? '검진 기록을 정정했어요.' : kind === 'delete' ? '검진 기록을 삭제했어요.' : '체중 목표를 변경했어요.');
      await loadCheckup();
    } catch (error) {
      if (!canUpdate() || isAuthError(error)) return;
      const stale = [404, 409].includes(error.response?.status);
      if (kind === 'edit') {
        setModal(null);
        setConflict(stale);
        setSaveError(stale ? '다른 곳에서 변경됐거나 같은 검진일이 있어요. 입력은 유지했어요.' :
          '정정 결과를 확인하지 못했어요. 입력한 값은 유지했어요.');
      } else if (stale) {
        setModal(null);
        setToast('기록이 변경됐어요. 최신 정보를 다시 확인해 주세요.');
        await loadCheckup();
      } else {
        setOperationError('처리 결과를 확인하지 못했어요. 다시 시도해 주세요.');
      }
    } finally {
      savePending.current = false;
      if (canUpdate()) setSaving(false);
    }
  };

  const showValidation = message => {
    const field = CHECKUP_FIELDS.find(f => message.startsWith(f.label)) ?? CHECKUP_FIELDS[1];
    setFieldError(field.key);
    setSaveError(message);
    fieldRefs.current[field.key]?.focus?.();
  };

  // 폼을 검증한 뒤 저장하고, 새 분석 결과를 다시 불러와 분석 탭으로 전환합니다.
  const persist = async () => {
    if (loading || savePending.current || receiptPending.current || submissionUnavailable) return;
    if (demoMode) {
      setSaveError('예시 수치는 저장하지 않아요. 내 입력으로 돌아가 실제 검진 수치를 입력해 주세요.');
      return;
    }
    const validationError = validateCheckupForm(form);
    if (validationError) {
      showValidation(validationError);
      return;
    }
    if (!receipt && duplicateDate(records, form, editing)) {
      showValidation('검진일이 겹쳐요. 이력에서 기존 기록을 정정하거나 다른 날짜를 선택해 주세요.');
      return;
    }
    if (editing) {
      const preview = previewCorrection(records, editing, checkupToPayload(form));
      if (!preview.changes.length) { setSaveError('변경된 수치가 없어요.'); return; }
      setModal({ preview, records });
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
      if (!readHistory({ records: [response.data], weightGoal: null }, owner)) throw new Error('저장 결과를 확인하지 못했어요. 다시 확인해 주세요.');
      await writeCheckupSubmission(owner, null, attempt.requestId);
      if (!canUpdate()) return;
      saveAttempt.current = null;
      setReceipt(null);
      clearForm();
      setSelectedId(response.data.id);
      await loadCheckup();
      if (!canUpdate()) return;
      setView('analysis');
      setToast('검진 수치를 저장했어요.');
    } catch (nextError) {
      const code = nextError?.response?.status;
      const firstRejected = attempt && ([409, 410].includes(code) || (attempt !== previous && [400, 403, 422].includes(code)));
      if (firstRejected) await writeCheckupSubmission(owner, null, attempt.requestId);
      if (canUpdate() && !isAuthError(nextError)) {
        if (firstRejected) saveAttempt.current = null;
        if ([409, 410].includes(code)) { setConflict(true); loadCheckup(); }
        setReceipt(!attempt || firstRejected ? null : 'unknown');
        setSaveError(getApiErrorMessage(nextError, '저장 결과를 확인하지 못했어요. 입력 내용은 유지됩니다.'));
      }
    } finally {
      savePending.current = false;
      if (canUpdate()) setSaving(false);
    }
  };


  const afterDelete = modal?.records?.find(item => item !== modal.record);
  const modalTitle = modal?.kind === 'delete' ? '이 기록을 삭제할까요?' : modal?.kind === 'goal' ? '내 체중 목표' :
    modal?.preview ? '변경 내용 확인' : '작성한 내용을 버릴까요?';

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
        <ScrollView ref={scroll} keyboardShouldPersistTaps="handled" showsVerticalScrollIndicator={false} contentContainerStyle={personalPage.content}>
          <View style={styles.pageIntro}>
            <View>
              <Text accessibilityRole="header" aria-level={1} style={personalPage.title}>건강검진 분석</Text>
              <Text style={personalPage.description}>검진 결과를 입력하고 식사에서 고려할 내용을 확인해요.</Text>
            </View>
            <Tabs items={editing ? VIEW_ITEMS.map(item => item.id === 'input' ? { ...item, label: '정정 중' } : item) : VIEW_ITEMS}
              value={view} onChange={switchView} style={styles.tabs} />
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
          ) : view === 'history' ? (
            latest !== undefined && <HistoryList records={records}
              onPick={item => { setSelectedId(item.id); setView('analysis'); }}
              onNew={() => switchView('input')} />
          ) : view === 'analysis' ? (
            selected ? (
              <CheckupReport key={selected.id + ':' + selected.version} records={records} selected={selected} goal={goal}
                locked={formLocked || !!receipt} onEdit={beginEdit} onDelete={() => openAction('delete')} onGoal={() => openAction('goal')}>
                {analysis && <CheckupAnalysis latest={latest} analysis={analysis} onStartInput={() => switchView('input')}
                  onAskAi={() => onNavigate?.('chat')} wide={isTablet} />}
              </CheckupReport>
            ) : latest === null && (
              <View style={styles.formArea}>
                <CheckupAnalysis latest={null} onStartInput={() => switchView('input')} />
                {goal != null && <Button variant="secondary" label={'남아 있는 체중 목표 관리 · ' + goal + ' kg'} onPress={() => openAction('goal')} />}
              </View>
            )
          ) : (
            <View style={styles.formArea}>
              <SectionHeader
                title={editing ? editing.checkupDate + ' 기록 정정' : latest === null ? '첫 검진 결과 등록' : '검진 결과 등록'}
                description="빈 항목은 건너뛰어도 됩니다. 검진일과 확인 가능한 주요 수치만 정확히 입력해 주세요."
              />

              {!editing && <Button variant="secondary" size="sm" label="예시 수치 채우기" icon="flask-outline" onPress={fillDemo} disabled={formLocked} style={styles.demoButton} />}
              <MedicalNotice kind="health" />

              {demoMode && (
                <Card style={styles.inputNotice} accessibilityRole="alert">
                  <Ionicons name="flask-outline" size={19} color={color.brandText} />
                  <View style={styles.inputNoticeCopy}>
                    <Text style={styles.inputNoticeTitle}>예시 체험 중</Text>
                    <Text style={styles.inputNoticeText}>예시값은 저장하거나 분석·AI 추천에 사용하지 않아요.</Text>
                    <Button variant="secondary" size="sm" label="내 입력으로 돌아가기" onPress={exitDemo} disabled={formLocked} style={styles.demoExitButton} />
                  </View>
                </Card>
              )}

              {!demoMode && <Card style={styles.inputNotice}>
                <Ionicons name="lock-closed-outline" size={19} color={color.brandText} />
                <View style={styles.inputNoticeCopy}>
                  <Text style={styles.inputNoticeTitle}>입력한 검진 정보는 내 계정에 저장됩니다</Text>
                  <Text style={styles.inputNoticeText}>수치 자체를 피드에 공개하지 않으며, 개인화된 식단 추천을 만드는 데 사용합니다.</Text>
                </View>
              </Card>}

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
                      {group.fields.map(field => Platform.OS === 'web' && field.type === 'date' ? (
                        <View key={field.key} style={[styles.field, isTablet && styles.fieldWide]}>
                          <Text style={styles.inputNoticeTitle}>검진일</Text>
                          <input type="date" aria-label="검진일" value={form.checkupDate || ''} max={today()}
                            ref={node => { fieldRefs.current.checkupDate = node; }} disabled={formLocked}
                            onChange={event => updateField('checkupDate', event.target.value)}
                            style={{ boxSizing: 'border-box', width: '100%', minWidth: 0, fontSize: 16, marginTop: 6,
                              borderRadius: 12, padding: 12, backgroundColor: color.surface, color: color.text, border: '1px solid ' + color.border }} />
                          {fieldError === field.key && <Text style={styles.saveError}>{saveError}</Text>}
                        </View>
                      ) : (
                        <Input
                          key={field.key}
                          inputRef={node => { fieldRefs.current[field.key] = node; }}
                          error={fieldError === field.key ? saveError : undefined}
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
                {conflict && <Button variant="secondary" label="입력을 버리고 최신 이력 보기" onPress={() => setModal({ leave: 'history', reload: true })} />}
                <View style={styles.saveActions}>
                  {editing && <Button variant="ghost" label="정정 취소" disabled={saving} onPress={() => switchView('analysis')} />}
                  {!demoMode && <Button variant="ghost" label="입력 되돌리기" onPress={resetForm} disabled={formLocked || latest === undefined} />}
                  <Button label={editing ? '변경 내용 확인' : hasSubmittedValues && receipt ? '같은 수치 다시 보내기' : '저장하고 분석 보기'} icon="analytics-outline" onPress={persist}
                    loading={saving} disabled={submissionUnavailable || demoMode} />
                </View>
              </Card>
            </View>
          )}
        </ScrollView>
      </KeyboardAvoidingView>

      {modal && <AppModal visible title={modalTitle} onClose={() => { if (!savePending.current) setModal(null); }}>
        <ScrollView keyboardShouldPersistTaps="handled" style={{ maxHeight: 400 }} contentContainerStyle={styles.formArea}>
          {modal.leave ? (
            <Button label="변경 버리기" onPress={() => {
              clearForm(); setModal(null); setView(modal.leave);
              if (modal.reload) loadCheckup();
            }} />
          ) : modal.preview ? (
            <>
              <Text style={styles.inputNoticeTitle}>저장 후 AI 기준 · {modal.preview.latest.checkupDate}</Text>
              {modal.preview.changes.map(field => (
                <View key={field.key}>
                  {RULERS[field.key] && <Ruler field={field} value={modal.preview.next[field.key]}
                    comparison={editing[field.key]} comparisonLabel="수정 전" pointLabel="수정 후" />}
                  <Text style={styles.saveText}>{field.label}　{editing[field.key] ?? '미입력'} → {modal.preview.next[field.key] ?? '미입력'} {field.unit}</Text>
                </View>
              ))}
              <Button label="정정 저장" loading={saving} onPress={() => applyChange('edit')} />
            </>
          ) : modal?.kind === 'delete' ? (
            <>
              <Text style={styles.inputNoticeTitle}>{dateLabel(modal.records, modal.record)} · 삭제하면 복구할 수 없어요.</Text>
              <Text style={styles.saveText}>{afterDelete ? '삭제 후 분석·AI 기준 · ' + dateLabel(modal.records, afterDelete) : '마지막 기록이에요. 삭제 후 검진 수치는 분석과 AI 추천에서 빠져요.'}</Text>
              <Button label="삭제 확정" loading={saving} onPress={() => applyChange('delete')} />
            </>
          ) : (
            <>
              <Input label="목표 체중 · kg" keyboardType="decimal-pad" value={goalText} editable={!saving}
                onChangeText={text => { setGoalText(text); setOperationError(''); }} />
              <Text style={styles.saveText}>검진 수치와 별도로 저장하며 AI 추천에는 사용하지 않아요.</Text>
              <Button label="목표 저장" loading={saving} onPress={() => {
                const weight = parseCheckupNumber(goalText);
                if (!Number.isFinite(weight) || weight < 10 || weight > 500) return setOperationError('목표 체중을 kg 단위로 확인해 주세요.');
                applyChange('goal', weight);
              }} />
              {goal != null && <Button variant="secondary" label="목표 지우기" disabled={saving} onPress={() => applyChange('goal', null)} />}
            </>
          )}
          {modal.kind && !!operationError && <Text style={styles.saveError} accessibilityRole="alert">{operationError}</Text>}
          <Button variant="ghost" disabled={saving} label={modal.preview ? '다시 수정' : '취소'} onPress={() => setModal(null)} />
        </ScrollView>
      </AppModal>}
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
  demoExitButton: { alignSelf: 'flex-start', marginTop: 10 },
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
