import React, { useEffect, useMemo, useRef, useState } from 'react';
import { ActivityIndicator, ScrollView, StyleSheet, Text, TouchableOpacity, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import { useAuth } from '../context/AuthContext';
import { deleteMealSlot, getActivities, getMealLogs, getMonthlyMealAnalysis } from '../api/meals';
import { getApiErrorMessage, isAuthError } from '../utils/apiError';
import {
  Button,
  Card,
  Chip,
  EmptyState,
  ErrorState,
  IconButton,
  OfflineState,
  SectionHeader,
  Skeleton,
  Tabs,
} from '../components/common';
import { personalPage } from '../theme/personalPage';
import { color, radius, spacing, typography } from '../theme/tokens';

// 요일 이름, 보기 방식(오늘/주간/월간), 끼니 칸 정의
const WEEK_DAYS = ['일', '월', '화', '수', '목', '금', '토'];
const VIEW_ITEMS = [{ id: 'today', label: '오늘' }, { id: 'week', label: '주간' }, { id: 'month', label: '월간' }];
const MEAL_SLOTS = [
  { id: 'breakfast', label: '아침', icon: 'sunny-outline' },
  { id: 'lunch', label: '점심', icon: 'restaurant-outline' },
  { id: 'dinner', label: '저녁', icon: 'moon-outline' },
  { id: 'snacks', label: '간식', icon: 'cafe-outline' },
];

// 날짜 도우미 함수들: "YYYY-MM-DD" 문자열, "8월 13일 수요일" 라벨, 같은 날짜 비교, 날짜 더하기, 주의 시작(일요일)
const formatDate = date => `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
const dateLabel = date => `${date.getMonth() + 1}월 ${date.getDate()}일 ${WEEK_DAYS[date.getDay()]}요일`;
const sameDate = (left, right) => formatDate(left) === formatDate(right);
const addDays = (date, days) => { const next = new Date(date); next.setDate(next.getDate() + days); return next; };
const startOfWeek = date => addDays(date, -date.getDay());

// 예전 기록은 상세 정보와 간식 목록이 JSON 문자열로 저장됩니다.
const parseStoredJson = value => {
  try { return typeof value === 'string' ? JSON.parse(value) : value; } catch { return null; }
};

const snackNames = value => {
  const snacks = parseStoredJson(value);
  if (!Array.isArray(snacks)) return [];
  return snacks.map(snack => typeof snack === 'string' ? snack : snack?.name)
    .filter(name => typeof name === 'string' && name.trim())
    .map(name => name.trim());
};

const aiFieldFor = slot => `isAi${slot.charAt(0).toUpperCase()}${slot.slice(1)}`;

/**
 * 식단 기록(캘린더) 화면입니다.
 * 오늘/주간/월간 보기로 끼니별 기록과 칼로리, AI 추천 여부, 저장된 레시피 상세를 보여 주고,
 * 월간 AI 식단 총평을 함께 표시합니다. 식사 추가 버튼은 AI 채팅으로 이동해 추천을 요청합니다.
 */
export default function CalendarScreen({ mealData, mealWriteVersion, onMealsLoaded, onMealChanged, onToggleSidebar, onNavigate, webMode = false }) {
  const { isLoggedIn, token, user, requestGeneration, isCurrentSession } = useAuth();
  const [view, setView] = useState('today');
  const [selectedDate, setSelectedDate] = useState(new Date());
  const [displayMonth, setDisplayMonth] = useState(new Date());
  const [activitySnapshot, setActivitySnapshot] = useState(null);
  const activityData = activitySnapshot?.userId === user?.id ? activitySnapshot?.records || {} : {};
  const [monthlyAnalysis, setMonthlyAnalysis] = useState(null);
  const analysisRequest = useRef(null);
  const [loading, setLoading] = useState(true);
  const [activityLoading, setActivityLoading] = useState(false);
  const mealLoadSeq = useRef(0);
  const activityLoadSeq = useRef(0);
  const [mealError, setMealError] = useState(null);
  const [activityError, setActivityError] = useState(null);
  const [expandedMeal, setExpandedMeal] = useState(null);
  const [mealDeletion, setMealDeletion] = useState(null);
  const deletionRequest = useRef(null);

  // 식단 기록과 활동 기록을 불러와 화면에서 쓰기 쉬운 "날짜 → 기록" 형태로 바꿉니다.
  const loadMeals = () => {
    if (!token) return;
    const seq = ++mealLoadSeq.current;
    setLoading(true);
    setMealError(null);
    const isCurrent = () => seq === mealLoadSeq.current;

    getMealLogs(token).then(({ data }) => {
      if (!isCurrent()) return;
      const records = (data || []).filter(log => typeof log?.recordDate === 'string');
      onMealsLoaded(Object.fromEntries(records.map(log => {
        const details = parseStoredJson(log.mealDetails);
        return [log.recordDate, {
          breakfast: log.breakfast,
          lunch: log.lunch,
          dinner: log.dinner,
          breakfastCalories: log.breakfastCalories,
          lunchCalories: log.lunchCalories,
          dinnerCalories: log.dinnerCalories,
          isAiBreakfast: log.isAiBreakfast,
          isAiLunch: log.isAiLunch,
          isAiDinner: log.isAiDinner,
          snacks: snackNames(log.snacks),
          mealDetails: details && typeof details === 'object' && !Array.isArray(details) ? details : {},
        }];
      })), mealWriteVersion);
    }).catch(error => {
      if (isCurrent() && !isAuthError(error)) setMealError(error);
    }).finally(() => {
      if (isCurrent()) setLoading(false);
    });
  };

  const loadActivities = () => {
    if (!token) return;
    const seq = ++activityLoadSeq.current;
    setActivityLoading(true);
    setActivityError(null);
    const isCurrent = () => seq === activityLoadSeq.current;
    getActivities(token).then(({ data }) => {
      if (!isCurrent()) return;
      const records = (data || []).filter(log => typeof log?.activityDate === 'string');
      setActivitySnapshot({ userId: user?.id, records: Object.fromEntries(records.map(log => [log.activityDate, log])) });
    }).catch(error => {
      if (isCurrent() && !isAuthError(error)) setActivityError(error);
    }).finally(() => {
      if (isCurrent()) setActivityLoading(false);
    });
  };

  useEffect(() => {
    if (isLoggedIn && token) loadMeals();
    else setLoading(false);
    return () => { mealLoadSeq.current += 1; };
  }, [isLoggedIn, token, user?.id, mealWriteVersion]);

  useEffect(() => {
    if (isLoggedIn && token) loadActivities();
    else setActivityLoading(false);
    return () => { activityLoadSeq.current += 1; };
  }, [isLoggedIn, token, user?.id]);

  const loadData = () => { loadMeals(); loadActivities(); };
  const hasMealData = Object.keys(mealData).length > 0;
  const mealLoadFailed = mealError && !hasMealData;
  let partialNotice = '';
  if (mealError && activityError) partialNotice = '식사와 활동 기록을 갱신하지 못했어요.';
  else if (mealError) partialNotice = '식사 기록을 갱신하지 못했어요.';
  else if (activityError) partialNotice = '활동 기록을 불러오지 못했어요.';

  const selectedKey = formatDate(selectedDate);
  const selectedMeal = mealData[selectedKey] || {};
  const weekDates = useMemo(() => Array.from({ length: 7 }, (_, index) => addDays(startOfWeek(selectedDate), index)), [selectedKey]);

  // 월간 달력 칸: 1일 앞의 빈칸(요일 맞춤) + 그 달의 날짜들
  const monthCells = useMemo(() => {
    const year = displayMonth.getFullYear();
    const month = displayMonth.getMonth();
    const first = new Date(year, month, 1);
    const days = new Date(year, month + 1, 0).getDate();
    return [...Array(first.getDay()).fill(null), ...Array.from({ length: days }, (_, index) => new Date(year, month, index + 1))];
  }, [displayMonth]);

  // 선택한 날짜의 총 칼로리와 기록된 끼니 수
  const calorieTotal = ['breakfastCalories', 'lunchCalories', 'dinnerCalories'].reduce((sum, key) => sum + (Number(selectedMeal[key]) || 0), 0);
  const recordedSlots = ['breakfast', 'lunch', 'dinner'].filter(key => selectedMeal[key]).length + (Array.isArray(selectedMeal.snacks) && selectedMeal.snacks.length ? 1 : 0);

  const summaryMonth = view === 'month' ? displayMonth : selectedDate;
  const displayedMonthKey = formatDate(summaryMonth).slice(0, 7);
  const recordedDays = Object.entries(mealData).filter(([date, meal]) =>
    date.startsWith(displayedMonthKey) && (meal.breakfast || meal.lunch || meal.dinner || meal.snacks?.length)
  ).length;
  const analysisKey = isLoggedIn && user?.id != null ? `${user.id}/${displayedMonthKey}/${mealWriteVersion}` : null;
  const visibleAnalysis = monthlyAnalysis?.key === analysisKey ? monthlyAnalysis : null;

  useEffect(() => {
    setMonthlyAnalysis(current => current?.key === analysisKey ? current : null);
    return () => { analysisRequest.current = null; };
  }, [analysisKey]);

  const loadMonthlyAnalysis = async () => {
    if (!analysisKey || !token || !recordedDays || analysisRequest.current) return;
    const request = {};
    analysisRequest.current = request;
    setMonthlyAnalysis({ key: analysisKey, state: 'loading' });
    try {
      const response = await getMonthlyMealAnalysis(summaryMonth.getFullYear(), summaryMonth.getMonth() + 1, token);
      if (analysisRequest.current !== request) return;
      setMonthlyAnalysis({ key: analysisKey, state: 'ready', text: response.data || '' });
    } catch (error) {
      if (analysisRequest.current !== request) return;
      setMonthlyAnalysis(isAuthError(error) ? null : { key: analysisKey, state: 'error' });
    } finally {
      if (analysisRequest.current === request) analysisRequest.current = null;
    }
  };

  const chooseDate = date => {
    setSelectedDate(date);
    setExpandedMeal(null);
    setMealDeletion(current => current?.pending ? current : null);
  };

  const confirmMealDeletion = async selection => {
    if (!token || deletionRequest.current || !isCurrentSession(selection.generation)) return;
    deletionRequest.current = selection;
    setMealDeletion({ ...selection, pending: true, error: null });
    try {
      await deleteMealSlot(selection.date, selection.slot, token, selection.generation);
      if (!isCurrentSession(selection.generation)) return;
      onMealChanged(records => {
        const previous = records[selection.date];
        if (!previous) return records;
        const mealDetails = { ...previous.mealDetails };
        delete mealDetails[selection.slot];
        const cleared = selection.slot === 'snacks' ? { snacks: [] } : {
          [selection.slot]: null,
          [`${selection.slot}Calories`]: null,
          [aiFieldFor(selection.slot)]: false,
        };
        return { ...records, [selection.date]: { ...previous, ...cleared, mealDetails } };
      });
      setMealDeletion(current => current?.date === selection.date && current?.slot === selection.slot ? null : current);
    } catch (error) {
      if (!isCurrentSession(selection.generation)) return;
      setMealDeletion(current => current?.date === selection.date && current?.slot === selection.slot ? {
        ...selection, pending: false, error: getApiErrorMessage(error, '기록을 삭제하지 못했어요. 다시 시도해 주세요.'),
      } : current);
    } finally {
      if (deletionRequest.current === selection) deletionRequest.current = null;
    }
  };

  const navigateMonth = delta => {
    const nextMonth = new Date(displayMonth.getFullYear(), displayMonth.getMonth() + delta, 1);
    setDisplayMonth(nextMonth);
    chooseDate(nextMonth);
  };

  const changeView = mode => {
    if (mode === 'today') chooseDate(new Date());
    if (mode === 'month') setDisplayMonth(selectedDate);
    setView(mode);
  };

  // AI 채팅 화면으로 이동하면서 입력창에 미리 채울 메시지를 넘깁니다.
  const askAi = message => onNavigate?.('chat', { prompt: message });

  // 끼니 카드 하나를 그립니다(메뉴, 칼로리, AI 추천 표시, 레시피 펼치기/식사 추가 버튼).
  const renderMealSlot = slot => {
    const content = slot.id === 'snacks'
      ? selectedMeal.snacks?.join(', ')
      : selectedMeal[slot.id];
    const calorie = selectedMeal[`${slot.id}Calories`];
    const aiField = aiFieldFor(slot.id);
    const details = selectedMeal.mealDetails?.[slot.id];
    const fullText = typeof details?.fullText === 'string' ? details.fullText : '';
    const expanded = !!fullText && expandedMeal === slot.id;
    const deletion = mealDeletion?.date === selectedKey && mealDeletion?.slot === slot.id
      && mealDeletion?.generation === requestGeneration ? mealDeletion : null;
    return (
      <View key={slot.id} style={styles.mealRow}>
        <View style={styles.mealTop}>
          <Ionicons name={slot.icon} size={21} color={color.brandText} style={styles.mealIcon} />
          <View style={styles.mealCopy}>
            <View style={styles.mealTitleRow}>
              <Text style={styles.mealTitle}>{slot.label}</Text>
              {selectedMeal[aiField] && <Chip label="AI 추천" tone="brand" />}
            </View>
            <Text style={styles.mealValue}>{content || '기록 없음'}</Text>
          </View>
          {!!calorie && <Text style={styles.calorie}>{calorie} kcal</Text>}
        </View>
        <View style={styles.mealActions}>
          {!!fullText && (
            <Button variant="ghost" size="sm" label={expanded ? '레시피 접기' : '레시피 보기'}
              onPress={() => setExpandedMeal(expanded ? null : slot.id)} accessibilityState={{ expanded }} />
          )}
          {!content && (
            <Button variant="secondary" size="sm" icon="add" label="식사 추가"
              accessibilityLabel={`${slot.label} 식사 추가`}
              onPress={() => askAi(`${dateLabel(selectedDate)} ${slot.label} 식사를 추천하고 식단에 저장할 수 있게 도와줘`)} />
          )}
          {!!(content || details || calorie != null || selectedMeal[aiField]) && !deletion && (
            <Button variant="ghost" size="sm" label="기록 삭제"
              accessibilityLabel={`${slot.label} 기록 삭제`}
              disabled={mealDeletion?.generation === requestGeneration && mealDeletion?.pending}
              onPress={() => setMealDeletion({ date: selectedKey, slot: slot.id, generation: requestGeneration })} />
          )}
        </View>
        {deletion && (
          <View style={styles.inlineRecipe}>
            <Text style={styles.mealTitle}>{dateLabel(selectedDate)} {slot.label} 기록을 삭제할까요?</Text>
            {slot.id === 'snacks' && <Text style={styles.inlineRecipeText}>이날 저장한 간식을 모두 삭제해요.</Text>}
            {!!deletion.error && <Text accessibilityRole="alert" style={styles.inlineRecipeText}>{deletion.error}</Text>}
            <View style={styles.confirmActions}>
              <Button variant="secondary" size="sm" label="취소" disabled={deletion.pending} onPress={() => setMealDeletion(null)} />
              <Button variant="danger" size="sm" label={deletion.pending ? '삭제 중' : '삭제'}
                disabled={deletion.pending} onPress={() => confirmMealDeletion(deletion)} />
            </View>
          </View>
        )}
        {expanded && (
          <View style={styles.inlineRecipe}>
            <Text style={styles.mealTitle}>저장된 레시피 상세</Text>
            <Text style={styles.inlineRecipeText}>{fullText}</Text>
          </View>
        )}
      </View>
    );
  };

  return (
    <View style={styles.container}>
      {!webMode && (
        <View style={styles.mobileHeader}>
          <IconButton icon="menu" label="보조 메뉴 열기" onPress={onToggleSidebar} />
          <Text style={styles.headerTitle}>식사 기록</Text>
          <IconButton icon="chatbubble-outline" label="AI 식단 상담" onPress={() => askAi('오늘 식단을 상담하고 싶어')} />
        </View>
      )}
      <ScrollView style={styles.scroll} contentContainerStyle={personalPage.content} showsVerticalScrollIndicator={false}>
        <View style={styles.titleRow}>
          <View>
            <Text accessibilityRole="header" aria-level={1} style={personalPage.title}>식사 기록</Text>
            <Text style={personalPage.description}>먹은 음식을 기록하고 날짜별로 확인해요.</Text>
          </View>
          <Tabs items={VIEW_ITEMS} value={view} onChange={changeView} style={styles.viewTabs} />
        </View>

        {!mealLoadFailed && partialNotice ? (
          <View style={styles.partialNotice}>
            <Ionicons name="cloud-offline-outline" size={18} color={color.info} />
            <Text accessibilityLiveRegion="polite" style={styles.partialText}>{partialNotice}</Text>
            <Text accessibilityRole="button" style={styles.retry} onPress={loadData}>재시도</Text>
          </View>
        ) : null}

        {loading && !hasMealData ? <View style={styles.loading}><Skeleton width="42%" height={28} /><Skeleton height={110} style={{ marginTop: spacing.lg }} /><Skeleton height={160} style={{ marginTop: spacing.sm }} /><Skeleton height={160} style={{ marginTop: spacing.sm }} /></View> : mealLoadFailed ? (mealError.response ? <ErrorState description="식사 기록을 불러오지 못했어요." onAction={loadData} /> : <OfflineState onAction={loadData} />) : (
          <>
            {view === 'week' && (
              <Card style={styles.datePicker}>
                <View style={styles.pickerHeading}>
                  <IconButton icon="chevron-back" label="이전 주" onPress={() => chooseDate(addDays(selectedDate, -7))} />
                  <Text style={styles.pickerTitle}>
                    {weekDates[0].getMonth() + 1}월 {weekDates[0].getDate()}일 – {weekDates[6].getMonth() + 1}월 {weekDates[6].getDate()}일
                  </Text>
                  <IconButton icon="chevron-forward" label="다음 주" onPress={() => chooseDate(addDays(selectedDate, 7))} />
                </View>
                <View style={styles.weekStrip}>
                  {weekDates.map(date => {
                    const key = formatDate(date);
                    const meal = mealData[key] || {};
                    const count = ['breakfast', 'lunch', 'dinner'].filter(slot => meal[slot]).length;
                    const selected = sameDate(date, selectedDate);
                    return (
                      <TouchableOpacity key={key} style={[styles.dayPill, selected && styles.dayPillSelected]}
                        onPress={() => chooseDate(date)} accessibilityRole="button" accessibilityState={{ selected }}
                        accessibilityLabel={`${dateLabel(date)}, ${count}끼 기록`}>
                        <Text style={[styles.dayName, selected && styles.dayTextSelected]}>{WEEK_DAYS[date.getDay()]}</Text>
                        <Text style={[styles.dayNumber, selected && styles.dayTextSelected]}>{date.getDate()}</Text>
                        <View style={styles.recordDots}>
                          {[0, 1, 2].map(index => (
                            <View key={index} style={[styles.recordDot, index < count && styles.recordDotOn, selected && index < count && styles.recordDotSelected]} />
                          ))}
                        </View>
                      </TouchableOpacity>
                    );
                  })}
                </View>
              </Card>
            )}

            {view === 'month' && (
              <Card style={styles.datePicker}>
                <View style={styles.pickerHeading}>
                  <IconButton icon="chevron-back" label="이전 달" onPress={() => navigateMonth(-1)} />
                  <Text style={styles.pickerTitle}>{displayMonth.getFullYear()}년 {displayMonth.getMonth() + 1}월</Text>
                  <IconButton icon="chevron-forward" label="다음 달" onPress={() => navigateMonth(1)} />
                </View>
                <View style={styles.weekLabels}>
                  {WEEK_DAYS.map(day => <Text key={day} style={styles.weekLabel}>{day}</Text>)}
                </View>
                <View style={styles.monthGrid}>
                  {monthCells.map((date, index) => {
                    if (!date) return <View key={`blank-${index}`} style={styles.monthCell} />;
                    const key = formatDate(date);
                    const meal = mealData[key];
                    const selected = sameDate(date, selectedDate);
                    const ai = activityData[key]?.hasAiInteraction;
                    return (
                      <TouchableOpacity key={key} style={[styles.monthCell, selected && styles.monthCellSelected, sameDate(date, new Date()) && styles.todayCell]}
                        onPress={() => chooseDate(date)} accessibilityRole="button" accessibilityState={{ selected }}
                        accessibilityLabel={`${dateLabel(date)}${meal ? ', 식사 기록 있음' : ', 기록 없음'}${ai ? ', AI 추천 있음' : ''}`}>
                        <Text style={[styles.monthDay, selected && styles.dayTextSelected]}>{date.getDate()}</Text>
                        <View style={styles.monthMarkers}>
                          {meal && <View style={styles.mealMarker} />}
                          {ai && <View style={styles.aiMarker} />}
                        </View>
                      </TouchableOpacity>
                    );
                  })}
                </View>
                <View style={styles.calendarLegend}>
                  <View style={styles.legendItem}><View style={styles.mealMarker} /><Text style={styles.legendLabel}>식사 기록</Text></View>
                  <View style={styles.legendItem}><View style={styles.aiMarker} /><Text accessibilityLiveRegion="polite" style={styles.legendLabel}>
                    {activityLoading ? 'AI 이용 기록 불러오는 중…' : 'AI 이용'}
                  </Text></View>
                </View>
              </Card>
            )}

            <Card style={styles.dayDetails}>
              <View style={styles.dateHeading}>
                <Text accessibilityRole="header" aria-level={2} style={personalPage.sectionTitle}>{dateLabel(selectedDate)}</Text>
                <Button variant="secondary" size="sm" icon="chatbubble-outline" label="채팅으로 추천받기"
                  onPress={() => askAi(`${dateLabel(selectedDate)} 식단을 내 조건에 맞게 추천해줘`)} />
              </View>
              <View style={styles.daySummary}>
                <View style={styles.metric}>
                  <Text style={styles.metricLabel}>하루 칼로리</Text>
                  <Text style={styles.metricValue}>{calorieTotal ? `${calorieTotal.toLocaleString()} kcal` : '기록 없음'}</Text>
                </View>
                <View style={styles.metric}>
                  <Text style={styles.metricLabel}>아침·점심·저녁·간식</Text>
                  <Text style={styles.metricValue}>{recordedSlots}개 기록</Text>
                </View>
              </View>
              {MEAL_SLOTS.map(renderMealSlot)}
            </Card>

            <View style={styles.analysisSection}>
              <SectionHeader title={`${summaryMonth.getMonth() + 1}월 식사 요약`}
                description={`${recordedDays}일 기록 · 식사 기록을 돌아보는 참고 정보예요. 의료 진단을 대신하지 않아요.`} />
              {visibleAnalysis?.text ? (
                <Card style={styles.monthlyComment}>
                  <Text style={personalPage.sectionTitle}>AI 코멘트</Text>
                  <Text style={styles.monthlyText}>{String(visibleAnalysis.text)}</Text>
                </Card>
              ) : visibleAnalysis?.state === 'loading' ? (
                <Card style={styles.monthlyComment}>
                  <ActivityIndicator size="small" color={color.brand} />
                  <Text style={styles.monthlyText}>월간 AI 코멘트를 만들고 있어요.</Text>
                </Card>
              ) : visibleAnalysis?.state === 'error' ? (
                <ErrorState compact title="월간 AI 코멘트를 불러오지 못했어요"
                  actionLabel="AI 코멘트 다시 불러오기" onAction={loadMonthlyAnalysis} />
              ) : recordedDays > 0 ? (
                <Button variant="secondary" size="sm" label="월간 AI 코멘트 보기" onPress={loadMonthlyAnalysis} />
              ) : (
                <EmptyState compact title="이번 달에 기록한 식사가 없어요" />
              )}
              <Button variant="secondary" size="sm" label="AI에게 식단 상담하기"
                onPress={() => askAi(`최근 식단 기록을 바탕으로 다음 식사를 상담해줘${visibleAnalysis?.text ? `. 월간 코멘트: ${visibleAnalysis.text}` : ''}`)}
                style={styles.analysisButton} />
            </View>
          </>
        )}
      </ScrollView>
    </View>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1, backgroundColor: color.canvas },
  mobileHeader: { minHeight: 64, paddingHorizontal: spacing.xs, flexDirection: 'row', alignItems: 'center', borderBottomWidth: 1, borderBottomColor: color.borderSubtle },
  headerTitle: { ...typography.h3, flex: 1, color: color.text },
  scroll: { flex: 1 },
  titleRow: { gap: spacing.md, marginBottom: spacing.md },
  viewTabs: { width: '100%', maxWidth: 360 },
  partialNotice: { minHeight: 48, marginBottom: spacing.md, paddingHorizontal: spacing.md, borderRadius: radius.md, backgroundColor: color.safety.partialBg, flexDirection: 'row', alignItems: 'center', gap: spacing.xs },
  partialText: { ...typography.bodySmall, color: color.textSecondary, flex: 1 },
  retry: { ...typography.label, color: color.info },
  loading: { marginTop: spacing.md },
  datePicker: { marginBottom: spacing.md, padding: spacing.sm, borderColor: color.border },
  pickerHeading: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
  pickerTitle: { ...typography.label, color: color.text },
  weekStrip: { flexDirection: 'row', gap: spacing.xxs, paddingTop: spacing.xs },
  dayPill: { flex: 1, minWidth: 0, minHeight: 64, borderRadius: radius.sm, alignItems: 'center', justifyContent: 'center', gap: 2 },
  dayPillSelected: { backgroundColor: color.brand },
  dayName: { ...typography.caption, color: color.textSecondary },
  dayNumber: { ...typography.label, color: color.text },
  dayTextSelected: { color: color.inverse },
  recordDots: { flexDirection: 'row', gap: 2 },
  recordDot: { width: 4, height: 4, borderRadius: 2, backgroundColor: color.border },
  recordDotOn: { backgroundColor: color.success },
  recordDotSelected: { backgroundColor: color.inverse },
  weekLabels: { flexDirection: 'row' },
  weekLabel: { width: '14.285%', textAlign: 'center', ...typography.caption, color: color.textSecondary, paddingVertical: spacing.xs },
  monthGrid: { flexDirection: 'row', flexWrap: 'wrap' },
  monthCell: { width: '14.285%', height: 44, borderRadius: radius.sm, alignItems: 'center', justifyContent: 'center' },
  monthCellSelected: { backgroundColor: color.brand },
  todayCell: { borderWidth: 1, borderColor: color.brand },
  monthDay: { ...typography.body, color: color.text },
  monthMarkers: { flexDirection: 'row', gap: 3, marginTop: 3 },
  mealMarker: { width: 5, height: 5, borderRadius: 3, backgroundColor: color.success },
  aiMarker: { width: 5, height: 5, borderRadius: 3, backgroundColor: color.accent },
  calendarLegend: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.sm, marginTop: spacing.sm },
  legendItem: { flexDirection: 'row', alignItems: 'center', gap: 4 },
  legendLabel: { ...typography.bodySmall, color: color.textSecondary },
  dayDetails: { borderColor: color.border, paddingBottom: 0 },
  dateHeading: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', justifyContent: 'space-between', gap: spacing.xs },
  daySummary: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.sm, padding: spacing.sm, borderRadius: radius.sm, backgroundColor: color.canvasMuted, marginTop: spacing.md },
  metric: { flexGrow: 1, flexBasis: 100 },
  metricLabel: { ...typography.bodySmall, color: color.textSecondary },
  metricValue: { ...typography.h3, color: color.text, marginTop: spacing.xxs },
  mealRow: { paddingVertical: spacing.md, borderBottomWidth: 1, borderBottomColor: color.borderSubtle },
  mealTop: { flexDirection: 'row', alignItems: 'flex-start', gap: spacing.xs },
  mealIcon: { marginTop: 2 },
  mealCopy: { flex: 1, minWidth: 0 },
  mealTitleRow: { flexDirection: 'row', alignItems: 'center', flexWrap: 'wrap', gap: spacing.xs },
  mealTitle: { ...typography.label, color: color.text },
  mealValue: { ...typography.body, color: color.textSecondary, marginTop: spacing.xxs },
  calorie: { ...typography.bodySmall, color: color.textSecondary },
  mealActions: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.xs, marginTop: spacing.xs, marginLeft: 28 },
  confirmActions: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.xs, marginTop: spacing.sm },
  inlineRecipe: { marginTop: spacing.sm, padding: spacing.sm, borderRadius: radius.sm, backgroundColor: color.canvasMuted },
  inlineRecipeText: { ...typography.body, color: color.textSecondary, marginTop: spacing.xs },
  analysisSection: { marginTop: spacing.xxl, gap: spacing.sm },
  analysisButton: { alignSelf: 'flex-start' },
  monthlyComment: { alignItems: 'flex-start', gap: spacing.xs, borderColor: color.border },
  monthlyText: { ...typography.body, color: color.textSecondary },
});
