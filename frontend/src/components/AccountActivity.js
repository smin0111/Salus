import React, { useEffect, useRef, useState } from 'react';
import { Alert, StyleSheet, Text, View } from 'react-native';
import { useAuth } from '../context/AuthContext';
import { deleteCookingMemory, getCookingMemories, getPaymentOrders } from '../api/account';
import { memoryDetail, paymentSummary, readMemoryPage, readPaymentHistory } from '../features/account/activity';
import { PRIVACY_CONTACT } from '../features/account/privacy';
import { getApiErrorMessage, isAuthError } from '../utils/apiError';
import { Button, FocusKeeper } from './common';
import { personalPage } from '../theme/personalPage';
import { colors } from '../theme/colors';
import { spacing, typography } from '../theme/tokens';

// 처음 불러오기: undefined=확인 중, null=실패, 값=성공. 로그인 세션이 바뀐 뒤 늦게 온 응답은 버립니다.
function useAccountList(load, read) {
  const { token, requestGeneration, isCurrentSession } = useAuth();
  const [attempt, setAttempt] = useState(0);
  const [value, setValue] = useState(undefined);
  useEffect(() => {
    if (!token) return undefined;
    const controller = new AbortController();
    setValue(undefined);
    const finish = next => {
      if (!controller.signal.aborted && isCurrentSession(requestGeneration)) setValue(next);
    };
    load(token, requestGeneration, controller.signal)
      .then(({ data }) => finish(read(data)))
      .catch(error => { if (!isAuthError(error)) finish(null); });
    return () => controller.abort();
  }, [token, requestGeneration, attempt]);
  return { value, setValue, retry: () => setAttempt(n => n + 1) };
}

function Section({ title, children }) {
  return (
    <FocusKeeper style={[personalPage.section, styles.section]}>
      <Text accessibilityRole="header" aria-level={2} style={personalPage.sectionTitle}>{title}</Text>
      {children}
    </FocusKeeper>
  );
}

function LoadFailed({ title, message, retry }) {
  return (
    <Section title={title}>
      <Text accessibilityRole="alert" style={styles.detail}>{message}</Text>
      <Button variant="secondary" size="sm" label="다시 불러오기" accessibilityLabel={title + ' 다시 불러오기'} onPress={retry} />
    </Section>
  );
}

/** 대화에서 저장한 조리 기억을 보고 지웁니다. 저장한 기억이 없으면 아무것도 보이지 않습니다. */
export function CookingMemories() {
  const { token, requestGeneration, isCurrentSession } = useAuth();
  const { value: page, setValue: setPage, retry } = useAccountList(getCookingMemories, readMemoryPage);
  const [busy, setBusy] = useState(null); // 지우는 중인 기억 ID 또는 'more'
  const [error, setError] = useState('');
  const [deleted, setDeleted] = useState(false);
  const inFlight = useRef(false);
  const title = '조리 기억';

  const run = async (key, action, failure) => {
    if (inFlight.current || !isCurrentSession(requestGeneration)) return;
    inFlight.current = true;
    setBusy(key);
    setError('');
    try {
      await action();
    } catch (e) {
      if (isCurrentSession(requestGeneration) && !isAuthError(e)) setError(getApiErrorMessage(e, failure));
    } finally {
      inFlight.current = false;
      setBusy(null);
    }
  };
  const loadMore = () => run('more', async () => {
    const { data } = await getCookingMemories(token, requestGeneration, undefined, page.nextBefore);
    const next = readMemoryPage(data);
    if (!next) throw new Error('더 오래된 기억을 확인하지 못했어요. 다시 시도해 주세요.');
    if (isCurrentSession(requestGeneration)) {
      setPage(current => ({ items: [...current.items, ...next.items], nextBefore: next.nextBefore }));
    }
  }, '더 오래된 기억을 불러오지 못했어요. 다시 시도해 주세요.');
  const remove = item => run(item.id, async () => {
    try {
      await deleteCookingMemory(item.id, token, requestGeneration);
    } catch (e) {
      // 다른 화면에서 이미 지운 기억이면 지워진 것으로 봅니다.
      if (e?.response?.status !== 404) throw e;
    }
    if (!isCurrentSession(requestGeneration)) return;
    setDeleted(true);
    setPage(current => ({ ...current, items: current.items.filter(row => row.id !== item.id) }));
  }, '조리 기억을 지우지 못했어요. 다시 시도해 주세요.');
  const confirmRemove = item => Alert.alert('조리 기억 삭제',
    `‘${item.change}’ 기억을 지울까요? 대화와 레시피는 그대로 남아요.`, [
      { text: '취소', style: 'cancel' },
      { text: '삭제', style: 'destructive', onPress: () => remove(item) },
    ]);

  if (page === undefined) return null;
  if (page === null) return <LoadFailed title={title} message="저장한 조리 기억을 확인하지 못했어요." retry={retry} />;
  if (!page.items.length && !page.nextBefore && !deleted) return null;
  return (
    <Section title={title}>
      <Text style={styles.detail}>대화에서 저장한 조리 기록과 선호예요. 지우면 다음 답변부터 쓰지 않아요. 대화방을 지우면 함께 지워져요.</Text>
      {page.items.map(item => (
        <View key={item.id} style={styles.row}>
          <View style={styles.copy}>
            <Text style={styles.title}>{item.dish || '요리 이름 확인 안 됨'}</Text>
            <Text style={styles.body}>{item.change}</Text>
            {!!memoryDetail(item) && <Text style={styles.detail}>{memoryDetail(item)}</Text>}
          </View>
          <Button variant="secondary" size="sm" label="삭제" accessibilityLabel={`${item.dish || '조리 기억'} ${item.change} 삭제`}
            loading={busy === item.id} disabled={busy !== null} onPress={() => confirmRemove(item)} />
        </View>
      ))}
      {!page.items.length && !page.nextBefore && <Text accessibilityLiveRegion="polite" style={styles.detail}>저장한 조리 기억을 모두 지웠어요.</Text>}
      {!!page.nextBefore && <Button variant="secondary" size="sm" label="더 보기" accessibilityLabel="조리 기억 더 보기"
        loading={busy === 'more'} disabled={busy !== null} onPress={loadMore} />}
      {!!error && <Text accessibilityRole="alert" style={styles.detail}>{error}</Text>}
    </Section>
  );
}

/** 이 계정의 결제 내역입니다. 주문이 없으면 아무것도 보이지 않습니다. */
export function PaymentHistory() {
  const { value: history, retry } = useAccountList(getPaymentOrders, readPaymentHistory);
  const title = '결제 내역';
  if (history === undefined) return null;
  if (history === null) return <LoadFailed title={title} message="결제 내역을 확인하지 못했어요." retry={retry} />;
  if (!history.orders.length) return null;
  return (
    <Section title={title}>
      {history.orders.map(order => {
        const row = paymentSummary(order);
        return (
          <View key={order.paymentId} style={styles.row}>
            <View style={styles.copy}>
              <Text style={styles.title}>{row.title}</Text>
              <Text style={styles.detail}>{row.detail}</Text>
              <Text selectable style={styles.detail}>주문번호 {order.paymentId}</Text>
            </View>
            <View style={styles.amount}>
              <Text style={styles.title}>{row.amount}</Text>
              <Text style={styles.detail}>{row.status}</Text>
            </View>
          </View>
        );
      })}
      {history.orders.some(order => order.status === 'PENDING')
        && <Text style={styles.detail}>‘결제 확인 안 됨’은 결제창을 닫았거나 결과를 아직 확인하지 못한 주문이에요. 돈이 빠져나갔다면 새로 결제하지 말고 문의해 주세요.</Text>}
      {history.truncated && <Text style={styles.detail}>최근 내역만 보여 드려요. 더 오래된 내역은 문의해 주세요.</Text>}
      <Text selectable style={styles.detail}>영수증·환불 문의는 주문번호와 함께 {PRIVACY_CONTACT}로 보내 주세요.</Text>
    </Section>
  );
}

const styles = StyleSheet.create({
  section: { gap: spacing.sm, alignItems: 'stretch' },
  row: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: spacing.sm,
    paddingVertical: spacing.sm, borderBottomWidth: 1, borderBottomColor: colors.divider },
  copy: { flex: 1, minWidth: 0 },
  amount: { alignItems: 'flex-end' },
  title: { ...typography.label, color: colors.text },
  body: { ...typography.body, color: colors.text },
  detail: { ...typography.bodySmall, color: colors.textSecondary },
});
