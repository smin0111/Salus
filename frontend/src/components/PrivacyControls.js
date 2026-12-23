import React, { useEffect, useState } from 'react';
import { Linking, StyleSheet, Text, TouchableOpacity, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import { useAuth } from '../context/AuthContext';
import { getConsentHistory } from '../api/consents';
import { CONSENT_LABELS, PRIVACY_CONTACT, privacyMail, readConsentHistory } from '../features/account/privacy';
import { personalPage } from '../theme/personalPage';
import { colors } from '../theme/colors';
import { spacing, typography } from '../theme/tokens';

function Action({ label, onPress, expanded, icon }) {
  return (
    <TouchableOpacity accessibilityRole="button" accessibilityLabel={label}
      accessibilityState={expanded == null ? undefined : { expanded }}
      style={styles.action} onPress={onPress}>
      <Text style={styles.link}>{label}</Text>
      <Ionicons name={icon || (expanded ? 'chevron-up' : 'chevron-down')} size={16} color={colors.primary} />
    </TouchableOpacity>
  );
}

function Agreement({ row }) {
  return (
    <View style={styles.row}>
      <View style={styles.caption}>
        <Text style={styles.title}>{CONSENT_LABELS[row.type]}</Text>
        <Text style={styles.detail}>버전 {row.version}</Text>
      </View>
      <Text style={styles.detail}>{row.agreedOn ? row.agreedOn + (row.type === 'AGE_OVER_14' ? ' 확인' : ' 동의') : '확인 필요'}</Text>
    </View>
  );
}

function History() {
  const { token, requestGeneration, isCurrentSession } = useAuth();
  const [attempt, setAttempt] = useState(0);
  const [history, setHistory] = useState(undefined);
  const [older, setOlder] = useState(false);
  useEffect(() => {
    const controller = new AbortController();
    setHistory(undefined);
    const finish = value => {
      if (!controller.signal.aborted && isCurrentSession(requestGeneration)) setHistory(value);
    };
    getConsentHistory(token, requestGeneration, controller.signal)
      .then(({ data }) => finish(readConsentHistory(data)))
      .catch(() => finish(null));
    return () => controller.abort();
  }, [token, requestGeneration, attempt]);

  if (history === undefined) return <Text style={styles.detail} accessibilityLiveRegion="polite">동의 내역을 확인하고 있어요.</Text>;
  if (!history) return <>
    <Text style={styles.detail} accessibilityRole="alert">동의 내역을 불러오지 못했어요.</Text>
    <Action label="동의 내역 다시 불러오기" icon="refresh" onPress={() => setAttempt(n => n + 1)} />
  </>;
  return <>
    <Text style={styles.detail}>현재 버전과 처음 동의한 날짜예요.</Text>
    {history.current.map(row => <Agreement key={row.type} row={row} />)}
    {history.previous.length > 0 && <>
      <Action label={`이전 버전 ${history.previous.length}건`} expanded={older} onPress={() => setOlder(v => !v)} />
      {older && history.previous.map(row => <Agreement key={row.type + row.version} row={row} />)}
    </>}
  </>;
}

export default function PrivacyControls({ onOpenDocument }) {
  const [open, setOpen] = useState(false);
  const [requestOpen, setRequestOpen] = useState(false);
  const [mailFailed, setMailFailed] = useState(false);
  const compose = async action => {
    setMailFailed(false);
    try {
      await Linking.openURL(privacyMail(action));
    } catch {
      setMailFailed(true);
    }
  };
  return (
    <View style={[personalPage.section, styles.section]}>
      <Text accessibilityRole="header" aria-level={2} style={personalPage.sectionTitle}>개인정보와 이용 안내</Text>
      <Text style={styles.detail}>건강정보와 검진 수치는 맞춤 식단 추천에 쓰이는 민감정보예요. 추천은 참고용이며 의료 진단이나 치료를 대체하지 않아요.</Text>
      <Action label="내 동의 내역" expanded={open} onPress={() => setOpen(v => !v)} />
      {open && <History />}
      <Action label="내 데이터 내보내기·동의 철회" expanded={requestOpen} onPress={() => setRequestOpen(v => !v)} />
      {requestOpen && <View style={styles.section}>
        <Text style={styles.detail}>필수 동의를 철회하면 건강정보·검진 저장과 맞춤 대화를 이용할 수 없어요. 로그아웃만으로는 철회되지 않아요.</Text>
        <Text style={styles.detail}>메일 앱에서 요청을 직접 보내 주세요. 검진 수치, 대화 내용, 비밀번호, 인증 코드는 보내지 마세요.</Text>
        <Action label="내보내기 요청 메일 작성" icon="mail-outline" onPress={() => compose('export')} />
        <Action label="동의 철회 문의 메일 작성" icon="mail-outline" onPress={() => compose('withdraw')} />
        {mailFailed && <Text accessibilityRole="alert" style={styles.detail}>메일 앱을 열지 못했어요. 아래 주소로 직접 문의해 주세요.</Text>}
        <Text selectable style={styles.detail}>{PRIVACY_CONTACT}</Text>
      </View>}
      <Action label="개인정보 처리방침 보기" icon="document-text-outline" onPress={() => onOpenDocument('privacy')} />
      <Action label="서비스 이용약관 보기" icon="document-text-outline" onPress={() => onOpenDocument('terms')} />
    </View>
  );
}

const styles = StyleSheet.create({
  section: { gap: spacing.sm },
  row: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap',
    paddingVertical: spacing.sm, gap: spacing.xs, borderBottomWidth: 1, borderBottomColor: colors.divider },
  caption: { minWidth: 140 },
  title: { ...typography.label, color: colors.text },
  detail: { ...typography.bodySmall, color: colors.textSecondary },
  action: { flexDirection: 'row', alignItems: 'center', gap: spacing.sm, minHeight: 44 },
  link: { ...typography.label, color: colors.primary, flex: 1 },
});
