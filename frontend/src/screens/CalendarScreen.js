import React, { useEffect, useMemo, useRef, useState } from 'react';
import { ActivityIndicator, ScrollView, StyleSheet, Text, TouchableOpacity, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import { useAuth } from '../context/AuthContext';
import { addSnackItem, deleteMealSlot, deleteSnackItem, getActivities, getMealLogs, getMonthlyMealAnalysis, saveMealLog, updateSnackItem } from '../api/meals';
import { getMyRecipes } from '../api/myRecipes';
import { getApiErrorMessage, isAuthError } from '../utils/apiError';
import {
  Button,
  Card,
  Chip,
  EmptyState,
  ErrorState,
  IconButton,
  Input,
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

// 간식 항목: 서버 배열의 위치(index)·id(새 형식만)·이름. raw는 받은 목록 전체(JSON)로, id 없는 예전 항목을
// 고치거나 지울 때 서버가 그사이 목록이 바뀌지 않았는지 확인하는 데 씁니다.
const snackItemsOf = value => {
  const snacks = parseStoredJson(value);
  if (!Array.isArray(snacks)) return { items: [], raw: null };
  const items = snacks.map((snack, index) => ({
    index,
    id: snack && typeof snack === 'object' && typeof snack.id === 'string' ? snack.id : null,
    name: typeof snack === 'string' ? snack : typeof snack?.name === 'string' ? snack.name : null,
  })).filter(item => typeof item.name === 'string' && item.name.trim());
  // 서버가 문자열로 준 원본은 그대로 둡니다. 다시 직렬화하면 50.0→50처럼 표기가 바뀌어 서버 비교가 어긋납니다.
  return { items, raw: typeof value === 'string' ? value : JSON.stringify(snacks) };
};

// 간식 값이 있는데 읽을 수 없으면(JSON 파싱 실패·배열 아님·이름 없는 항목) '간식 없음'이 아니라 '확인 불가'입니다.
// 값이 없음(null·빈 문자열)과 빈 배열만 간식 없음입니다.
const snacksUnreadable = value => {
  if (value == null || (typeof value === 'string' && !value.trim())) return false;
  const snacks = parseStoredJson(value);
  if (!Array.isArray(snacks)) return true;
  return snacks.some(snack => !(typeof snack === 'string' ? snack.trim() : typeof snack?.name === 'string' && snack.name.trim()));
};

// 저장할 음식 이름과 같은 규칙(연속 공백 하나로, 앞뒤 공백 제거)으로 비교합니다.
const normalizeFoodName = value => String(value ?? '').replace(/\s+/g, ' ').trim();

const makeRequestId = () => `snk-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;

const snackNames = value => {
  const snacks = parseStoredJson(value);
  if (!Array.isArray(snacks)) return [];
  return snacks.map(snack => typeof snack === 'string' ? snack : snack?.name)
    .filter(name => typeof name === 'string' && name.trim())
    .map(name => name.trim());
};

// null·빈 값·숫자가 아닌 값은 "모름"입니다. 0은 기록된 값으로 봅니다.
// 숫자이거나 숫자만 적힌 글자일 때만 기록값입니다("  "·true처럼 Number()로 0·1이 되는 값은 모름).
const knownCalorie = value => (typeof value === 'number' && Number.isFinite(value) && value >= 0)
  || (typeof value === 'string' && /^\d+(\.\d+)?$/.test(value.trim()));

const aiFieldFor = slot => `isAi${slot.charAt(0).toUpperCase()}${slot.slice(1)}`;

// 형식뿐 아니라 실제 달력 날짜인지(2026-02-31 같은 값 제외)도 확인합니다.
const validDate = value => {
  if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const [year, month, day] = value.split('-').map(Number);
  const date = new Date(year, month - 1, day);
  return date.getFullYear() === year && date.getMonth() === month - 1 && date.getDate() === day;
};
// 목록 응답 전체를 읽을 수 있을 때만(배열이고 모든 항목이 객체·유효 날짜·날짜 중복 없음) 그 목록을 믿습니다.
// 읽을 수 없는 응답을 빈 목록(기록 없음·AI 활동 0일)으로 바꾸지 않기 위해서입니다.
const readableDatedList = (data, field) => Array.isArray(data)
  && data.every(item => item && typeof item === 'object' && validDate(item[field]))
  && new Set(data.map(item => item[field])).size === data.length;
// AI 활동 여부는 true/false만 값으로 봅니다(null은 '모름', 그 밖의 형식은 응답 전체를 읽을 수 없음으로 처리).
const readableActivityList = data => readableDatedList(data, 'activityDate')
  && data.every(item => item.hasAiInteraction == null || typeof item.hasAiInteraction === 'boolean');
const UNREADABLE_RESPONSE = { response: { status: 'unreadable' } };

// 일·주·월 집계를 같은 기준으로 셉니다.
// 끼니: 아침·점심·저녁 중 이름이 있는 칸. 간식: 항목 수(열량을 저장하지 않아 열량 합계에서는 뺌).
// 열량: 값을 아는 끼니만 더하고(0kcal도 아는 값), 모르는 끼니는 0으로 더하지 않고 따로 셉니다.
// AI 추천 저장: 실제 기록이 있는 끼니 중 isAi* 가 true인 것(카드의 'AI 추천' 표시와 같은 기준).
// 끼니 이름이 문자열이 아니거나(unreadableSlots) AI 여부가 true/false/없음이 아니면 '확인 불가'로 따로 셉니다.
const MAIN_MEAL_SLOTS = ['breakfast', 'lunch', 'dinner'];
const aiFlagOf = (record, slot) => {
  const value = record?.[aiFieldFor(slot)];
  return value === true ? 'ai' : value == null || value === false ? 'direct' : 'unknown';
};
const mealCountsOf = meal => {
  const record = meal || {};
  const meals = MAIN_MEAL_SLOTS.filter(slot => typeof record[slot] === 'string' && record[slot].trim());
  const known = meals.filter(slot => knownCalorie(record[`${slot}Calories`]));
  const snacks = Array.isArray(record.snackItems) ? record.snackItems.length : Array.isArray(record.snacks) ? record.snacks.length : 0;
  return {
    meals: meals.length,
    mealUnknown: Array.isArray(record.unreadableSlots) ? record.unreadableSlots.length : 0,
    aiUnknown: meals.filter(slot => aiFlagOf(record, slot) === 'unknown').length,
    snacks,
    snackUnknown: record.snackUnreadable ? 1 : 0,
    knownCount: known.length,
    kcal: known.reduce((sum, slot) => sum + Number(record[`${slot}Calories`]), 0),
    unknown: meals.length - known.length,
    ai: meals.filter(slot => aiFlagOf(record, slot) === 'ai').length,
  };
};
const summarizeMeals = (records, dateKeys) => dateKeys.reduce((total, key) => {
  const counts = mealCountsOf(records[key]);
  return {
    days: total.days + (counts.meals || counts.mealUnknown || counts.snacks || counts.snackUnknown ? 1 : 0),
    meals: total.meals + counts.meals,
    mealUnknown: total.mealUnknown + counts.mealUnknown,
    aiUnknown: total.aiUnknown + counts.aiUnknown,
    snacks: total.snacks + counts.snacks,
    snackUnknown: total.snackUnknown + counts.snackUnknown,
    knownCount: total.knownCount + counts.knownCount,
    kcal: total.kcal + counts.kcal,
    unknown: total.unknown + counts.unknown,
    ai: total.ai + counts.ai,
  };
}, { days: 0, meals: 0, mealUnknown: 0, aiUnknown: 0, snacks: 0, snackUnknown: 0, knownCount: 0, kcal: 0, unknown: 0, ai: 0 });
const calorieTextOf = summary => (summary.knownCount
  ? `${summary.kcal.toLocaleString()} kcal`
  : summary.meals ? '열량 미상' : summary.mealUnknown ? '확인 불가' : summary.snacks || summary.snackUnknown ? '간식만 기록 · 열량 미상' : '기록 없음');
// 읽지 못한 간식이 있으면 간식 수는 확정하지 않습니다(읽은 항목 수만 따로 보여 줌).
const snackTextOf = summary => (summary.snackUnknown
  ? `확인 불가${summary.snacks ? `(읽은 항목 ${summary.snacks}개)` : ''}`
  : `${summary.snacks}개`);
const mealTextOf = summary => (summary.mealUnknown
  ? `확인 불가${summary.meals ? `(읽은 끼니 ${summary.meals}개)` : ''}`
  : `${summary.meals}개`);
// AI 추천·직접 기록 구분은 읽지 못한 끼니나 AI 여부가 있으면 확정하지 않습니다.
const aiTextOf = summary => (summary.mealUnknown || summary.aiUnknown
  ? `AI 추천·직접 기록 구분 확인 불가(확인된 AI 추천 ${summary.ai}개)`
  : `AI 추천으로 저장한 끼니 ${summary.ai}개 · 직접 기록한 끼니 ${summary.meals - summary.ai}개`);
const calorieNoteOf = summary => [
  summary.mealUnknown ? `읽지 못한 끼니 ${summary.mealUnknown}개는 합계에 없어요` : '',
  summary.knownCount && summary.unknown ? `열량을 모르는 끼니 ${summary.unknown}개는 빼고 더했어요` : '',
  summary.snacks && (summary.meals || summary.knownCount) ? `간식 ${summary.snacks}개는 열량을 저장하지 않아 합계에 없어요` : '',
  summary.snackUnknown ? `간식 기록을 읽지 못한 날이 ${summary.snackUnknown}일 있어 간식 수를 확정하지 않았어요` : '',
].filter(Boolean).join(' · ');

// 서버 제한과 같습니다(MealLogService: 끼니 이름 255자, 열량 0~5000kcal).
const MEAL_NAME_MAX = 255;
const MEAL_CALORIE_MAX = 5000;

// 서버 기록 한 건을 화면에서 쓰는 형태로 바꿉니다.
// 끼니 이름은 공백이 아닌 문자열만 값으로 씁니다(카드와 집계가 같은 기준). 다른 형식은 화면에 그대로 그리지 않습니다.
// 이름이 문자열이 아니거나, 이름은 비었는데 열량·AI 추천 값이 남아 있으면 그 칸만 '확인 불가'로 둡니다.
const mealNameOf = value => (typeof value === 'string' && value.trim() ? value : null);
const unreadableMealSlot = (log, slot) => (log[slot] != null && typeof log[slot] !== 'string')
  || (!mealNameOf(log[slot]) && (log[`${slot}Calories`] != null || log[aiFieldFor(slot)] === true));
const toMealRecord = log => {
  const details = parseStoredJson(log.mealDetails);
  return {
    breakfast: mealNameOf(log.breakfast),
    lunch: mealNameOf(log.lunch),
    dinner: mealNameOf(log.dinner),
    unreadableSlots: MAIN_MEAL_SLOTS.filter(slot => unreadableMealSlot(log, slot)),
    breakfastCalories: log.breakfastCalories,
    lunchCalories: log.lunchCalories,
    dinnerCalories: log.dinnerCalories,
    isAiBreakfast: log.isAiBreakfast,
    isAiLunch: log.isAiLunch,
    isAiDinner: log.isAiDinner,
    snacks: snackNames(log.snacks),
    snackItems: snackItemsOf(log.snacks).items,
    snackRaw: snackItemsOf(log.snacks).raw,
    snackUnreadable: snacksUnreadable(log.snacks),
    mealDetails: details && typeof details === 'object' && !Array.isArray(details) ? details : {},
  };
};

// 직접 입력한 열량: 비우면 모름(null), 0~5000 정수만 받습니다. 잘못된 값은 undefined.
const parseCalorieInput = text => {
  const value = String(text ?? '').trim();
  if (!value) return null;
  if (!/^\d+$/.test(value)) return undefined;
  const number = Number(value);
  return number <= MEAL_CALORIE_MAX ? number : undefined;
};

/**
 * 식단 기록(캘린더) 화면입니다.
 * 오늘/주간/월간 보기로 끼니별 기록과 칼로리, AI 추천 여부, 저장된 레시피 상세를 보여 주고,
 * 월간 AI 식단 총평을 함께 표시합니다. 빈 끼니의 식사 추가는 직접 입력·내 레시피·채팅 추천 중에서 고릅니다.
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
  // 빈 끼니 기록하기: { date, slot, generation, mode: 'choose'|'direct'|'recipe', name, calories, pending, error, conflict, recipes }
  // 날짜별로 하나씩 보관해 다른 날짜를 보고 돌아와도 입력이 남습니다.
  const [mealEntries, setMealEntries] = useState({});
  // 저장 중인 패널 키들입니다. 패널마다 따로 막아, 한 끼니를 저장하는 동안 다른 끼니 저장이 조용히 무시되지 않게 합니다.
  const entryRequest = useRef(new Set());
  const recipeRequest = useRef({});
  // 계정이 바뀌면 이전 계정에서 입력하던 내용을 메모리에서도 지웁니다.
  // 간식 한 항목 수정·삭제: { date, index, id, name, raw, generation, mode: 'edit'|'delete', value, pending, error, stale }
  const [snackAction, setSnackAction] = useState(null);
  const snackActionRequest = useRef(null); // 진행 중인 간식 고치기·삭제의 날짜
  const SNACK_BUSY_MESSAGE = '같은 날 다른 간식 작업이 끝난 뒤 다시 시도해 주세요.';
  // 날짜별 재조회 순번: 저장이 끝날 때마다 그날 기록을 다시 읽고, 가장 늦게 시작한 조회만 화면에 반영합니다.
  const dateSyncSeq = useRef({});
  // 화면이 사라진 뒤 도착한 응답은 반영하지 않습니다. 다시 들어온 새 화면은 자기 조회 결과로 기록을 보여 줍니다.
  const screenMounted = useRef(true);
  useEffect(() => {
    screenMounted.current = true;
    return () => { screenMounted.current = false; };
  }, []);
  // 같은 날짜의 간식 작업(추가·고치기·삭제·모두 삭제)은 하나씩만 보냅니다. 응답 순서가 뒤바뀌면 옛 간식 목록이
  // 최신 변경을 되돌릴 수 있기 때문입니다. except: 지금 시작하려는 작업 종류는 빼고 봅니다.
  const snackBusy = (date, except) => (except !== 'add' && entryRequest.current.has(`${date}|snacks`))
    || (except !== 'item' && snackActionRequest.current === date)
    || (except !== 'clear' && deletionRequest.current?.date === date && deletionRequest.current?.slot === 'snacks');
  useEffect(() => { setMealEntries({}); recipeRequest.current = {}; setSnackAction(null); dateSyncSeq.current = {}; }, [requestGeneration]);

  // 저장·삭제가 성공하면 바꾼 칸(localUpdate)만 바로 화면에 반영하고, 그 순간 그날의 순번을 올린 뒤 서버에서 다시 읽어 맞춥니다.
  // 저장 응답으로 그날 기록 전체를 덮으면, 같은 날 다른 끼니를 동시에 바꿀 때 늦게 도착한 옛 응답이 최신 기록을 되돌리기 때문입니다.
  // 순번이 올라가 있으면 앞서 시작한 조회 결과는 버립니다. 다시 읽기가 실패해도 성공한 변경은 이미 칸 단위로 반영돼 있습니다.
  const syncMealDate = async (date, generation, localUpdate) => {
    const seq = (dateSyncSeq.current[date] || 0) + 1;
    dateSyncSeq.current[date] = seq;
    if (!screenMounted.current) return;
    if (localUpdate) onMealChanged(localUpdate);
    let fresh = null;
    try {
      const { data } = await getMealLogs(token);
      // 목록 전체를 읽을 수 있을 때만 그 날짜를 서버 기준으로 바꿉니다. 아니면 방금 반영한 로컬 결과를 유지합니다.
      if (readableDatedList(data, 'recordDate')) {
        const record = data.find(log => log.recordDate === date);
        fresh = { record: record || null };
      }
    } catch {
      fresh = null;
    }
    if (!fresh || !screenMounted.current || !isCurrentSession(generation) || seq !== dateSyncSeq.current[date]) return;
    onMealChanged(records => {
      const next = { ...records };
      if (fresh.record) next[date] = toMealRecord(fresh.record); else delete next[date];
      return next;
    });
  };

  // 저장 응답에서 이번에 바꾼 칸(끼니 또는 간식)만 현재 기록에 합칩니다. 다른 칸은 건드리지 않습니다.
  const mergeSavedSlot = (date, slot, saved) => records => {
    if (!saved || saved.recordDate !== date) return records;
    const savedRecord = toMealRecord(saved);
    const previous = records[date] || {};
    const changed = slot === 'snacks'
      ? { snacks: savedRecord.snacks, snackItems: savedRecord.snackItems, snackRaw: savedRecord.snackRaw, snackUnreadable: savedRecord.snackUnreadable }
      : {
        [slot]: savedRecord[slot], [`${slot}Calories`]: savedRecord[`${slot}Calories`], [aiFieldFor(slot)]: savedRecord[aiFieldFor(slot)],
        unreadableSlots: [...(previous.unreadableSlots || []).filter(item => item !== slot), ...savedRecord.unreadableSlots.filter(item => item === slot)],
      };
    const mealDetails = { ...(previous.mealDetails || {}) };
    if (savedRecord.mealDetails?.[slot] != null) mealDetails[slot] = savedRecord.mealDetails[slot]; else delete mealDetails[slot];
    return { ...records, [date]: { ...previous, ...changed, mealDetails } };
  };

  // 식단 기록과 활동 기록을 불러와 화면에서 쓰기 쉬운 "날짜 → 기록" 형태로 바꿉니다.
  const loadMeals = () => {
    if (!token) return;
    const seq = ++mealLoadSeq.current;
    setLoading(true);
    setMealError(null);
    const isCurrent = () => seq === mealLoadSeq.current;

    getMealLogs(token).then(({ data }) => {
      if (!isCurrent()) return;
      // 읽을 수 없는 응답은 기존 기록을 지우지 않고 갱신 실패로 안내합니다. 정상적인 빈 배열만 '기록 없음'입니다.
      if (!readableDatedList(data, 'recordDate')) { setMealError(UNREADABLE_RESPONSE); return; }
      const records = data;
      onMealsLoaded(Object.fromEntries(records.map(log => [log.recordDate, toMealRecord(log)])), mealWriteVersion);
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
      // 읽을 수 없는 활동 응답은 'AI 활동 0일'이 아니라 '확인 불가'로 둡니다.
      if (!readableActivityList(data)) { setActivityError(UNREADABLE_RESPONSE); return; }
      const records = data;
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

  // 일·주·월 요약은 같은 집계 함수(summarizeMeals)로 셉니다. 그래서 하루 합계를 더하면 주·월 합계와 같습니다.
  const daySummary = summarizeMeals(mealData, [selectedKey]);
  const weekKeys = weekDates.map(formatDate);
  const weekSummary = summarizeMeals(mealData, weekKeys);

  const summaryMonth = view === 'month' ? displayMonth : selectedDate;
  const displayedMonthKey = formatDate(summaryMonth).slice(0, 7);
  const monthKeys = Array.from({ length: new Date(summaryMonth.getFullYear(), summaryMonth.getMonth() + 1, 0).getDate() },
    (_, index) => formatDate(new Date(summaryMonth.getFullYear(), summaryMonth.getMonth(), index + 1)));
  const monthSummary = summarizeMeals(mealData, monthKeys);
  const recordedDays = monthSummary.days;
  // AI 활동은 날짜별 여부만 있어(채팅을 쓴 날) 횟수가 아니라 일수로 셉니다. 불러오는 중·실패면 숫자를 확정하지 않습니다.
  const aiActivityText = keys => {
    if (activityError) return 'AI 활동 기록 확인 불가';
    if (activityLoading) return 'AI 활동 기록 불러오는 중…';
    if (keys.some(key => activityData[key] && activityData[key].hasAiInteraction == null)) return 'AI 활동 기록 확인 불가';
    return `AI 활동 기록 ${keys.filter(key => activityData[key]?.hasAiInteraction === true).length}일`;
  };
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
    if (selection.slot === 'snacks' && snackBusy(selection.date, 'clear')) {
      setMealDeletion({ ...selection, pending: false, error: SNACK_BUSY_MESSAGE });
      return;
    }
    deletionRequest.current = selection;
    setMealDeletion({ ...selection, pending: true, error: null });
    try {
      await deleteMealSlot(selection.date, selection.slot, token, selection.generation);
      if (!isCurrentSession(selection.generation)) return;
      syncMealDate(selection.date, selection.generation, records => {
        const previous = records[selection.date];
        if (!previous) return records;
        const mealDetails = { ...previous.mealDetails };
        delete mealDetails[selection.slot];
        const cleared = selection.slot === 'snacks' ? { snacks: [], snackItems: [], snackRaw: null, snackUnreadable: false } : {
          [selection.slot]: null,
          [`${selection.slot}Calories`]: null,
          [aiFieldFor(selection.slot)]: false,
          unreadableSlots: (previous.unreadableSlots || []).filter(item => item !== selection.slot),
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

  const entryKey = (date, slot) => `${date}|${slot}`;
  const patchEntry = (key, patch) => setMealEntries(current => current[key]
    ? { ...current, [key]: { ...current[key], ...(typeof patch === 'function' ? patch(current[key]) : patch) } }
    : current);
  const closeEntry = key => setMealEntries(current => {
    if (!current[key] || current[key].pending) return current;
    const next = { ...current };
    delete next[key];
    return next;
  });
  const openEntry = slot => {
    const key = entryKey(selectedKey, slot);
    setMealEntries(current => current[key]?.generation === requestGeneration ? current : {
      ...current,
      [key]: { date: selectedKey, slot, generation: requestGeneration, mode: 'choose', name: '', calories: '', pending: false, error: null, conflict: null, recipes: null, requestId: makeRequestId() },
    });
  };

  // 내 레시피 목록(최근 수정순)을 불러와 고를 수 있게 합니다. 고르면 제목이 음식 이름 칸에 채워집니다.
  const loadEntryRecipes = async (key, entry, cursor) => {
    if (!token || !isCurrentSession(entry.generation)) return;
    // 패널(날짜|끼니)마다 순번을 따로 둬, 다른 패널의 요청이 이 패널의 응답을 무시하게 만들지 않습니다.
    const seq = (recipeRequest.current[key] || 0) + 1;
    recipeRequest.current[key] = seq;
    patchEntry(key, current => ({ mode: 'recipe', recipes: { items: cursor ? current.recipes?.items || [] : [], nextCursor: null, loading: true, error: null } }));
    try {
      const { data } = await getMyRecipes(token, cursor);
      if (seq !== recipeRequest.current[key] || !isCurrentSession(entry.generation)) return;
      patchEntry(key, current => ({ recipes: {
        items: [...(current.recipes?.items || []), ...(Array.isArray(data?.items) ? data.items : [])],
        nextCursor: typeof data?.nextCursor === 'string' ? data.nextCursor : null, loading: false, error: null,
      } }));
    } catch (error) {
      if (seq !== recipeRequest.current[key] || !isCurrentSession(entry.generation) || isAuthError(error)) return;
      patchEntry(key, current => ({ recipes: { ...(current.recipes || { items: [] }), loading: false,
        error: getApiErrorMessage(error, '내 레시피를 불러오지 못했어요. 다시 시도해 주세요.') } }));
    }
  };

  // 직접 입력한 식사를 저장합니다. AI를 호출하지 않으며, 저장 직전에 최신 기록을 다시 읽어
  // 다른 창에서 이미 채운 끼니는 바꾸기 전에 묻습니다. 실패하면 입력값을 그대로 둡니다.
  // replace: 사용자가 확인한 기존 기록의 내용(signature). 다시 읽은 내용과 같을 때만 바꿉니다.
  const submitEntry = async (key, entry, { replace = null } = {}) => {
    if (!token || entryRequest.current.has(key) || entry.pending || !isCurrentSession(entry.generation)) return;
    const name = normalizeFoodName(entry.name);
    const isSnack = entry.slot === 'snacks';
    const calories = isSnack ? null : parseCalorieInput(entry.calories);
    if (!name) { patchEntry(key, { error: '먹은 음식을 입력해 주세요.', conflict: null }); return; }
    if (name.length > MEAL_NAME_MAX) { patchEntry(key, { error: `음식 이름은 ${MEAL_NAME_MAX}자 이하로 입력해 주세요.`, conflict: null }); return; }
    if (calories === undefined) { patchEntry(key, { error: `열량은 0부터 ${MEAL_CALORIE_MAX} 사이 숫자로 입력하거나 비워 두세요.`, conflict: null }); return; }
    if (isSnack && snackBusy(entry.date, 'add')) { patchEntry(key, { error: SNACK_BUSY_MESSAGE, conflict: null }); return; }
    entryRequest.current.add(key);
    patchEntry(key, { pending: true, error: null, conflict: null });
    let sentBody = null;
    const finish = record => {
      syncMealDate(entry.date, entry.generation, mergeSavedSlot(entry.date, entry.slot, record));
      setMealEntries(current => {
        const next = { ...current };
        delete next[key];
        return next;
      });
    };
    try {
      if (isSnack) {
        // 간식은 서버가 그날 목록 끝에 하나만 덧붙입니다. 같은 요청 번호로 다시 보내면(응답 유실 후 재시도) 한 번만 추가됩니다.
        const { data: saved } = await addSnackItem(entry.date, { name, requestId: entry.requestId }, token, entry.generation);
        if (!isCurrentSession(entry.generation)) return;
        finish(saved?.recordDate === entry.date ? saved : null);
        return;
      }
      const { data } = await getMealLogs(token);
      if (!isCurrentSession(entry.generation)) return;
      // 최신 기록을 읽지 못했으면(형식이 다름) 빈 기록으로 보지 않고 저장을 멈춥니다. 덮어쓰기를 막기 위해서입니다.
      const unreadable = () => patchEntry(key, { pending: false, error: '최신 기록을 확인하지 못해 저장하지 않았어요. 입력한 내용은 그대로 있어요. 다시 시도해 주세요.' });
      if (!Array.isArray(data) || data.some(log => !log || typeof log !== 'object' || !validDate(log.recordDate))) { unreadable(); return; }
      const sameDay = data.filter(log => log.recordDate === entry.date);
      if (sameDay.length > 1) { unreadable(); return; }
      const fresh = sameDay[0];
      if (fresh) {
        // 바꿀 끼니의 이름·열량·상세를 읽을 수 없으면 비어 있다고 보지 않습니다.
        const storedName = fresh[entry.slot];
        const storedCalorie = fresh[`${entry.slot}Calories`];
        const rawDetails = fresh.mealDetails;
        const parsedDetails = rawDetails == null || rawDetails === '' ? {} : parseStoredJson(rawDetails);
        if ((storedName != null && typeof storedName !== 'string')
          || (storedCalorie != null && !(typeof storedCalorie === 'number' && Number.isFinite(storedCalorie)))
          || !parsedDetails || typeof parsedDetails !== 'object' || Array.isArray(parsedDetails)) { unreadable(); return; }
      }
      // 지난번 저장이 응답 없이 끊겼다면, 그때 보낸 내용이 이미 반영됐는지 먼저 봅니다. 반영됐으면 한 번 더 저장하지 않습니다.
      if (entry.sent && entry.sent.name === name && entry.sent.calories === calories
        && fresh?.[entry.slot] === name && (fresh?.[`${entry.slot}Calories`] ?? null) === calories) {
        finish(fresh);
        return;
      }
      const body = { recordDate: entry.date };
      { // 끼니(아침·점심·저녁)
        const details = parseStoredJson(fresh?.mealDetails);
        const hasDetail = !!details && typeof details === 'object' && details[entry.slot] != null;
        const existing = typeof fresh?.[entry.slot] === 'string' ? fresh[entry.slot].trim() : '';
        const occupied = !!(existing || hasDetail || fresh?.[`${entry.slot}Calories`] != null);
        // 확인받은 내용(이름·열량·상세)이 다시 읽은 내용과 같을 때만 바꿉니다. 그사이 또 바뀌었으면 최신 내용으로 다시 묻습니다.
        const signature = JSON.stringify([fresh?.[entry.slot] ?? null, fresh?.[`${entry.slot}Calories`] ?? null, hasDetail ? details[entry.slot] : null]);
        if (occupied && (!replace || replace !== signature)) {
          patchEntry(key, { pending: false, conflict: { existing, signature } });
          return;
        }
        body[entry.slot] = name;
        body[`${entry.slot}Calories`] = calories;
        body[aiFieldFor(entry.slot)] = false;
        // 바꾸는 끼니에 예전 레시피 상세가 남아 있으면 지웁니다(다른 끼니의 상세는 그대로).
        if (hasDetail) body.mealDetails = JSON.stringify({ [entry.slot]: null });
      }
      sentBody = body;
      const { data: saved } = await saveMealLog(body, token, entry.generation);
      if (!isCurrentSession(entry.generation)) return;
      finish(saved?.recordDate === entry.date ? saved : null);
    } catch (error) {
      if (!isCurrentSession(entry.generation)) return;
      if (isSnack && error?.response?.status === 409) {
        // 지난 추가가 이미 반영된 뒤 다른 창에서 그 간식을 고친 경우 등: 같은 요청을 다시 보내도 계속 거절되므로
        // 최신 목록을 불러와 보여 주고, 입력은 남긴 채 다음 저장은 새 추가로 보냅니다(사용자가 목록을 보고 결정).
        patchEntry(key, { pending: false, requestId: makeRequestId(),
          error: '간식이 변경되거나 삭제됐어요. 목록을 확인해 주세요. 다시 저장하면 새 간식으로 추가돼요.' });
        loadMeals();
        return;
      }
      // 서버 응답이 없으면(시간 초과·연결 끊김) 저장이 반영됐을 수 있으므로 보낸 내용을 기억해 다음 저장 때 확인합니다.
      // 이번에 저장 요청까지 가지 못했으면(조회 단계 실패) 지난번에 기억한 내용을 그대로 둡니다.
      let sent = entry.sent || null;
      if (sentBody) sent = !error?.response ? { name, calories } : null;
      patchEntry(key, { pending: false, sent, error: getApiErrorMessage(error, '저장하지 못했어요. 입력한 내용은 그대로 있어요. 다시 시도해 주세요.') });
    } finally {
      entryRequest.current.delete(key);
    }
  };

  const startSnackAction = (item, mode) => {
    if (snackAction?.pending) return;
    setSnackAction({
      date: selectedKey, index: item.index, id: item.id, name: item.name, raw: selectedMeal.snackRaw ?? null,
      generation: requestGeneration, mode, value: item.name, pending: false, error: null, stale: false,
    });
  };

  // 간식 한 항목만 고치거나 지웁니다. 서버가 그사이 목록이 바뀌었는지 확인하고(409), 바뀌었으면 최신 목록을 다시 불러와
  // 입력한 이름을 남긴 채 다시 고르게 합니다. 다른 간식과 끼니는 건드리지 않습니다.
  const submitSnackAction = async action => {
    if (!token || snackActionRequest.current || action.pending || action.stale || !isCurrentSession(action.generation)) return;
    if (snackBusy(action.date, 'item')) { setSnackAction(current => current && { ...current, error: SNACK_BUSY_MESSAGE }); return; }
    const body = { expectedId: action.id, expectedName: action.name, expectedSnacks: action.id ? null : action.raw };
    if (action.mode === 'edit') {
      const name = normalizeFoodName(action.value);
      if (!name) { setSnackAction(current => current && { ...current, error: '간식 이름을 입력해 주세요.' }); return; }
      if (name.length > MEAL_NAME_MAX) { setSnackAction(current => current && { ...current, error: `간식 이름은 ${MEAL_NAME_MAX}자 이하로 입력해 주세요.` }); return; }
      if (name === action.name) { setSnackAction(null); return; }
      body.name = name;
    }
    snackActionRequest.current = action.date;
    setSnackAction(current => current && { ...current, pending: true, error: null });
    try {
      if (action.mode === 'edit') {
        const { data } = await updateSnackItem(action.date, action.index, body, token, action.generation);
        if (!isCurrentSession(action.generation)) return;
        syncMealDate(action.date, action.generation, mergeSavedSlot(action.date, 'snacks', data));
      } else {
        await deleteSnackItem(action.date, action.index, body, token, action.generation);
        if (!isCurrentSession(action.generation)) return;
        // 삭제 확인을 연 뒤 목록이 새로 불러와져 위치가 바뀌었을 수 있습니다(서버는 이미 없는 id도 성공으로 답함).
        // 그래서 화면의 위치만 보고 빼지 않고, 서버 목록을 다시 읽어 그날 기록을 통째로 맞춥니다.
        syncMealDate(action.date, action.generation, records => {
          // 바로 반영은 지금 화면의 그 위치에 같은 항목이 그대로 있을 때만 합니다(아니면 그대로 두고 다시 읽은 결과로 맞춤).
          const previous = records[action.date];
          if (!previous) return records;
          const target = (previous.snackItems || []).find(item => item.index === action.index);
          const same = action.id
            ? target?.id === action.id && target?.name === action.name
            : !target?.id && target?.name === action.name
              && previous.snackRaw === action.raw;
          if (!same) return records;
          // 원본을 다시 만들 수 없으므로 비워 둡니다. 예전 항목을 또 고치면 서버가 409로 막고 최신 목록을 불러옵니다.
          const snackRaw = null;
          const snackItems = (previous.snackItems || []).filter(item => item.index !== action.index)
            .map(item => (item.index > action.index ? { ...item, index: item.index - 1 } : item));
          return { ...records, [action.date]: { ...previous, snackRaw, snackItems, snacks: snackItems.map(item => item.name) } };
        });
      }
      setSnackAction(current => (current?.date === action.date && current?.index === action.index ? null : current));
    } catch (error) {
      if (!isCurrentSession(action.generation)) return;
      const conflict = error?.response?.status === 409;
      setSnackAction(current => (current?.date === action.date && current?.index === action.index ? {
        ...current, pending: false, stale: conflict,
        error: conflict
          ? `그사이 간식 목록이 바뀌어 ${action.mode === 'edit' ? '고치지' : '지우지'} 않았어요. 최신 목록을 불러왔으니 다시 골라 주세요.`
          : getApiErrorMessage(error, action.mode === 'edit' ? '간식을 고치지 못했어요. 다시 시도해 주세요.' : '간식을 지우지 못했어요. 다시 시도해 주세요.'),
      } : current));
      if (conflict) loadMeals();
    } finally {
      snackActionRequest.current = null;
    }
  };

  const renderSnackAction = () => {
    const action = snackAction?.date === selectedKey && snackAction?.generation === requestGeneration ? snackAction : null;
    if (!action) return null;
    const isEdit = action.mode === 'edit';
    return (
      <View style={styles.inlineRecipe} accessibilityLabel={isEdit ? '간식 고치기' : '간식 삭제 확인'}>
        <Text style={styles.mealTitle}>{isEdit ? `‘${action.name}’ 고치기` : `‘${action.name}’을(를) 삭제할까요?`}</Text>
        {!isEdit && !action.stale && <Text style={styles.inlineRecipeText}>다른 간식은 그대로 있어요.</Text>}
        {isEdit && (
          <Input label="간식 이름" value={action.value} maxLength={MEAL_NAME_MAX} editable={!action.pending && !action.stale}
            returnKeyType="done" onSubmitEditing={() => submitSnackAction(action)}
            onChangeText={text => setSnackAction(current => current && { ...current, value: text, error: null })} />
        )}
        {isEdit && action.stale && <Text style={styles.inlineRecipeText}>입력한 이름: ‘{action.value.trim()}’</Text>}
        {!!action.error && <Text accessibilityRole="alert" style={styles.entryError}>{action.error}</Text>}
        <View style={styles.confirmActions}>
          {!action.stale && (
            <Button variant={isEdit ? 'primary' : 'danger'} size="sm" disabled={action.pending}
              label={action.pending ? (isEdit ? '저장 중' : '삭제 중') : (isEdit ? '저장' : '삭제')}
              onPress={() => submitSnackAction(action)} />
          )}
          <Button variant="secondary" size="sm" label={action.stale ? '닫기' : '취소'} disabled={action.pending}
            onPress={() => setSnackAction(null)} />
        </View>
      </View>
    );
  };

  // 주간·월간 요약: 기록일·끼니·간식, 기록된 열량, AI 추천 저장과 직접 기록, AI 활동 일수를 따로 보여 줍니다.
  const renderPeriodSummary = (title, summary, keys) => (
    <View style={styles.periodSummary} accessibilityLabel={`${title} 요약`}>
      <Text style={styles.periodTitle}>{title}</Text>
      <Text style={styles.periodLine}>기록한 날 {summary.days}일 · 끼니 {mealTextOf(summary)} · 간식 {snackTextOf(summary)}</Text>
      <Text style={styles.periodLine}>기록된 열량: {calorieTextOf(summary)}</Text>
      {!!calorieNoteOf(summary) && <Text style={styles.metricNote}>{calorieNoteOf(summary)}</Text>}
      <Text style={styles.periodLine}>{aiTextOf(summary)}</Text>
      <Text style={styles.metricNote}>{aiActivityText(keys)} (채팅 등 AI를 쓴 날 수예요)</Text>
      {!!mealError && <Text style={styles.metricNote}>식사 기록을 갱신하지 못해 마지막으로 불러온 기록 기준이에요.</Text>}
    </View>
  );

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

  // 최근 식사: 이미 불러온 기록에서 최근 날짜순으로 메뉴를 모읍니다(같은 이름·열량은 한 번만, 기록하려는 칸 자신은 제외).
  // 고르면 이름(끼니는 알려진 열량까지)을 글자 그대로 복사하므로, 나중에 원본 기록을 고쳐도 새 기록은 바뀌지 않습니다.
  const RECENT_MEAL_LIMIT = 12;
  const recentMealsFor = entry => {
    const seen = new Set();
    const items = [];
    const dates = Object.keys(mealData).filter(date => /^\d{4}-\d{2}-\d{2}$/.test(date)).sort().reverse();
    for (const date of dates) {
      const meal = mealData[date] || {};
      const candidates = [
        ...['breakfast', 'lunch', 'dinner'].map(slot => ({ slot, name: meal[slot], calories: meal[`${slot}Calories`] })),
        ...(Array.isArray(meal.snackItems) ? meal.snackItems : []).map(item => ({ slot: 'snacks', name: item.name, calories: null })),
      ];
      for (const candidate of candidates) {
        if (date === entry.date && candidate.slot === entry.slot) continue;
        const name = normalizeFoodName(candidate.name);
        if (!name || name.length > MEAL_NAME_MAX) continue;
        const calories = knownCalorie(candidate.calories) ? Number(candidate.calories) : null;
        const id = `${name}|${calories ?? ''}`;
        if (seen.has(id)) continue;
        seen.add(id);
        items.push({ id, date, slot: candidate.slot, name, calories });
        if (items.length >= RECENT_MEAL_LIMIT) return items;
      }
    }
    return items;
  };

  // 빈 끼니 기록하기 패널: 고르기 → 직접 입력 / 내 레시피에서 고르기 / 채팅으로 추천받기
  const renderEntry = (slot, key, entry) => {
    const title = `${dateLabel(selectedDate)} ${slot.label} 기록하기`;
    const recipes = entry.recipes;
    return (
      <View style={styles.inlineRecipe} accessibilityLabel={title}>
        <Text style={styles.mealTitle}>{title}</Text>
        {entry.mode === 'choose' && (
          <View style={styles.confirmActions}>
            <Button size="sm" icon="create-outline" label="직접 입력" onPress={() => patchEntry(key, { mode: 'direct' })} />
            <Button variant="secondary" size="sm" icon="book-outline" label="내 레시피에서" onPress={() => loadEntryRecipes(key, entry)} />
            <Button variant="secondary" size="sm" icon="time-outline" label="최근 식사에서" onPress={() => patchEntry(key, { mode: 'recent' })} />
            <Button variant="secondary" size="sm" icon="chatbubble-outline" label="추천받기"
              onPress={() => askAi(`${dateLabel(selectedDate)} ${slot.label} 식사를 추천하고 식단에 저장할 수 있게 도와줘`)} />
            <Button variant="ghost" size="sm" label="닫기" onPress={() => closeEntry(key)} />
          </View>
        )}
        {entry.mode === 'recent' && (() => {
          const recent = recentMealsFor(entry);
          const isSnack = entry.slot === 'snacks';
          return (
            <View>
              <Text style={styles.inlineRecipeText}>
                {isSnack ? '고른 메뉴 이름이 채워져요.' : '고른 메뉴의 이름과 열량이 채워져요.'} 저장 전에 고칠 수 있고, 원래 기록은 그대로예요.
              </Text>
              {recent.length > 0 ? (
                <View style={styles.entryList}>
                  {recent.map(item => {
                    const sourceSlot = MEAL_SLOTS.find(option => option.id === item.slot)?.label || '';
                    const [, month, day] = item.date.split('-').map(Number);
                    const detail = `${month}/${day} ${sourceSlot}${!isSnack && item.calories != null ? ` · ${item.calories.toLocaleString()} kcal` : ''}`;
                    return (
                      <Button key={item.id} variant="secondary" size="sm" label={`${item.name} (${detail})`}
                        accessibilityLabel={`${item.name}, ${detail} 기록, 고르기`}
                        onPress={() => patchEntry(key, current => ({
                          mode: 'direct', name: item.name, error: null, conflict: null,
                          calories: isSnack ? current.calories : (item.calories != null ? String(item.calories) : ''),
                          // 간식은 이름이 바뀌면 새 추가이므로 요청 번호를 새로 만듭니다.
                          requestId: isSnack && normalizeFoodName(current.name) !== item.name ? makeRequestId() : current.requestId,
                        }))} />
                    );
                  })}
                </View>
              ) : (
                <Text style={styles.inlineRecipeText}>불러온 식사 기록이 아직 없어요. 직접 입력하거나 내 레시피에서 고를 수 있어요.</Text>
              )}
              <View style={styles.confirmActions}>
                <Button variant="ghost" size="sm" label="직접 입력" onPress={() => patchEntry(key, { mode: 'direct' })} />
                <Button variant="ghost" size="sm" label="뒤로" onPress={() => patchEntry(key, { mode: 'choose' })} />
              </View>
            </View>
          );
        })()}
        {entry.mode === 'recipe' && (
          <View>
            <Text style={styles.inlineRecipeText}>고른 레시피의 제목이 음식 이름으로 채워져요. 저장 전에 고칠 수 있어요.</Text>
            {recipes?.items?.length > 0 && (
              <View style={styles.entryList}>
                {recipes.items.map(recipe => (
                  <Button key={recipe.id} variant="secondary" size="sm" label={recipe.title || '제목 없는 레시피'}
                    accessibilityLabel={`${recipe.title || '제목 없는 레시피'} 고르기`}
                    onPress={() => patchEntry(key, current => {
                      const name = String(recipe.title || '').slice(0, MEAL_NAME_MAX);
                      return { mode: 'direct', name, error: null,
                        requestId: entry.slot === 'snacks' && normalizeFoodName(current.name) !== normalizeFoodName(name) ? makeRequestId() : current.requestId };
                    })} />
                ))}
              </View>
            )}
            {recipes && !recipes.loading && !recipes.error && recipes.items.length === 0 && (
              <Text style={styles.inlineRecipeText}>아직 저장한 레시피가 없어요. 직접 입력하거나 추천받을 수 있어요.</Text>
            )}
            {recipes?.loading && <Text style={styles.inlineRecipeText}>불러오는 중…</Text>}
            {!!recipes?.error && <Text accessibilityRole="alert" style={styles.inlineRecipeText}>{recipes.error}</Text>}
            <View style={styles.confirmActions}>
              {!!recipes?.error && <Button variant="secondary" size="sm" label="다시 불러오기" onPress={() => loadEntryRecipes(key, entry)} />}
              {!!recipes?.nextCursor && !recipes.loading && (
                <Button variant="secondary" size="sm" label="더 보기" onPress={() => loadEntryRecipes(key, entry, recipes.nextCursor)} />
              )}
              <Button variant="ghost" size="sm" label="직접 입력" onPress={() => patchEntry(key, { mode: 'direct' })} />
              <Button variant="ghost" size="sm" label="뒤로" onPress={() => patchEntry(key, { mode: 'choose' })} />
            </View>
          </View>
        )}
        {entry.mode === 'direct' && (
          <View>
            <Input label="먹은 음식" value={entry.name} maxLength={MEAL_NAME_MAX} placeholder="예: 김치찌개와 밥"
              editable={!entry.pending} returnKeyType="done"
              onChangeText={text => patchEntry(key, current => ({ name: text, error: null, conflict: null,
                // 간식 이름을 바꾸면 새 간식이므로 요청 번호도 새로 만듭니다(같은 번호에 다른 이름은 서버가 거절).
                requestId: entry.slot === 'snacks' && normalizeFoodName(text) !== normalizeFoodName(current.name) ? makeRequestId() : current.requestId }))}
              onSubmitEditing={() => submitEntry(key, entry)} />
            {slot.id !== 'snacks' && (
              <Input label="열량 (kcal, 선택)" value={entry.calories} maxLength={4} placeholder="모르면 비워 두세요"
                keyboardType="number-pad" inputMode="numeric" editable={!entry.pending}
                help="비워 두면 ‘열량 미상’으로 저장되고, 0을 적으면 0kcal로 저장돼요."
                onChangeText={text => patchEntry(key, { calories: text, error: null, conflict: null })} />
            )}
            <Text style={styles.inlineRecipeText}>AI를 쓰지 않고 바로 저장해요.</Text>
            {!!entry.conflict && (
              <View style={styles.entryConflict}>
                <Text accessibilityRole="alert" style={styles.inlineRecipeText}>
                  {entry.conflict.existing
                    ? `그사이 이 끼니에 ‘${entry.conflict.existing}’이(가) 기록됐어요. 입력한 음식으로 바꿀까요?`
                    : '그사이 이 끼니에 다른 기록이 생겼어요. 입력한 음식으로 바꿀까요?'}
                </Text>
                <View style={styles.confirmActions}>
                  <Button variant="danger" size="sm" label="바꾸기" disabled={entry.pending}
                    onPress={() => submitEntry(key, entry, { replace: entry.conflict.signature })} />
                  <Button variant="secondary" size="sm" label="바꾸지 않기" disabled={entry.pending}
                    onPress={() => { patchEntry(key, { conflict: null }); closeEntry(key); loadMeals(); }} />
                </View>
              </View>
            )}
            {!!entry.error && <Text accessibilityRole="alert" style={styles.entryError}>{entry.error}</Text>}
            {!entry.conflict && (
              <View style={styles.confirmActions}>
                <Button size="sm" label={entry.pending ? '저장 중' : '저장'} disabled={entry.pending}
                  onPress={() => submitEntry(key, entry)} />
                <Button variant="ghost" size="sm" label="취소" disabled={entry.pending} onPress={() => closeEntry(key)} />
              </View>
            )}
          </View>
        )}
      </View>
    );
  };

  // 끼니 카드 하나를 그립니다(메뉴, 칼로리, AI 추천 표시, 레시피 펼치기/식사 추가 버튼).
  const renderMealSlot = slot => {
    const content = slot.id === 'snacks'
      ? selectedMeal.snacks?.join(', ')
      : selectedMeal[slot.id];
    const unreadableMeal = slot.id !== 'snacks' && !!selectedMeal.unreadableSlots?.includes(slot.id);
    const calorie = selectedMeal[`${slot.id}Calories`];
    const aiField = aiFieldFor(slot.id);
    const details = selectedMeal.mealDetails?.[slot.id];
    const fullText = typeof details?.fullText === 'string' ? details.fullText : '';
    const expanded = !!fullText && expandedMeal === slot.id;
    const deletion = mealDeletion?.date === selectedKey && mealDeletion?.slot === slot.id
      && mealDeletion?.generation === requestGeneration ? mealDeletion : null;
    const key = entryKey(selectedKey, slot.id);
    const entry = mealEntries[key]?.generation === requestGeneration ? mealEntries[key] : null;
    return (
      <View key={slot.id} style={styles.mealRow}>
        <View style={styles.mealTop}>
          <Ionicons name={slot.icon} size={21} color={color.brandText} style={styles.mealIcon} />
          <View style={styles.mealCopy}>
            <View style={styles.mealTitleRow}>
              <Text style={styles.mealTitle}>{slot.label}</Text>
              {!!content && slot.id !== 'snacks' && aiFlagOf(selectedMeal, slot.id) === 'ai' && <Chip label="AI 추천" tone="brand" />}
            </View>
            {slot.id === 'snacks' && selectedMeal.snackItems?.length ? (
              <View style={styles.snackList}>
                {selectedMeal.snackItems.map((item, order) => (
                  <View key={`${item.index}-${item.id || item.name}`} style={styles.snackRow}>
                    <Text style={[styles.mealValue, styles.snackName]}>{item.name}</Text>
                    <Button variant="ghost" size="sm" label="고치기" accessibilityLabel={`${order + 1}번째 간식 ${item.name} 고치기`}
                      disabled={!!snackAction?.pending} onPress={() => startSnackAction(item, 'edit')} />
                    <Button variant="ghost" size="sm" label="삭제" accessibilityLabel={`${order + 1}번째 간식 ${item.name} 삭제`}
                      disabled={!!snackAction?.pending} onPress={() => startSnackAction(item, 'delete')} />
                  </View>
                ))}
              </View>
            ) : (
              <Text style={styles.mealValue}>{content || (slot.id === 'snacks' && selectedMeal.snackUnreadable ? '간식 기록을 읽지 못했어요' : unreadableMeal ? '끼니 기록을 읽지 못했어요' : '기록 없음')}</Text>
            )}
            {slot.id === 'snacks' && selectedMeal.snackUnreadable && !!selectedMeal.snackItems?.length && (
              <Text style={styles.metricNote}>읽지 못한 간식 항목이 있어요. 보이는 항목만 고치거나 지울 수 있어요.</Text>
            )}
          </View>
          {!!content && slot.id !== 'snacks' && (knownCalorie(calorie)
            ? <Text style={styles.calorie}>{Number(calorie).toLocaleString()} kcal</Text>
            : <Text style={styles.calorieUnknown}>열량 미상</Text>)}
        </View>
        <View style={styles.mealActions}>
          {!!fullText && (
            <Button variant="ghost" size="sm" label={expanded ? '레시피 접기' : '레시피 보기'}
              onPress={() => setExpandedMeal(expanded ? null : slot.id)} accessibilityState={{ expanded }} />
          )}
          {((!content && !unreadableMeal) || slot.id === 'snacks') && !entry && (
            <Button variant="secondary" size="sm" icon="add" label={slot.id === 'snacks' && content ? '간식 추가' : '식사 추가'}
              accessibilityLabel={`${slot.label} 식사 추가`}
              onPress={() => openEntry(slot.id)} />
          )}
          {!!(content || details || calorie != null || selectedMeal[aiField] || unreadableMeal || (slot.id === 'snacks' && selectedMeal.snackUnreadable)) && !deletion && (
            <Button variant="ghost" size="sm" label={slot.id === 'snacks' ? '간식 모두 삭제' : '기록 삭제'}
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
        {slot.id === 'snacks' && renderSnackAction()}
        {entry && renderEntry(slot, key, entry)}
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
                    const counts = mealCountsOf(mealData[key]);
                    const count = counts.meals;
                    const selected = sameDate(date, selectedDate);
                    return (
                      <TouchableOpacity key={key} style={[styles.dayPill, selected && styles.dayPillSelected]}
                        onPress={() => chooseDate(date)} accessibilityRole="button" accessibilityState={{ selected }}
                        accessibilityLabel={`${dateLabel(date)}, ${count || counts.mealUnknown || counts.snacks || counts.snackUnknown ? `끼니 ${counts.mealUnknown ? '확인 불가' : `${count}개`}, 간식 ${counts.snackUnknown ? '확인 불가' : `${counts.snacks}개`} 기록` : '기록 없음'}`}>
                        <Text style={[styles.dayName, selected && styles.dayTextSelected]}>{WEEK_DAYS[date.getDay()]}</Text>
                        <Text style={[styles.dayNumber, selected && styles.dayTextSelected]}>{date.getDate()}</Text>
                        <View style={styles.recordDots}>
                          {[0, 1, 2].map(index => (
                            <View key={index} style={[styles.recordDot, index < count && styles.recordDotOn, selected && index < count && styles.recordDotSelected]} />
                          ))}
                          {(counts.snacks > 0 || counts.snackUnknown > 0) && <View style={[styles.recordDot, styles.snackDot]} />}
                        </View>
                      </TouchableOpacity>
                    );
                  })}
                </View>
                {renderPeriodSummary(`${weekDates[0].getMonth() + 1}/${weekDates[0].getDate()}–${weekDates[6].getMonth() + 1}/${weekDates[6].getDate()} 주간`, weekSummary, weekKeys)}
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
                    const cellCounts = mealCountsOf(mealData[key]);
                    const meal = cellCounts.meals > 0 || cellCounts.mealUnknown > 0 || cellCounts.snacks > 0 || cellCounts.snackUnknown > 0;
                    const selected = sameDate(date, selectedDate);
                    const ai = activityData[key]?.hasAiInteraction === true;
                    return (
                      <TouchableOpacity key={key} style={[styles.monthCell, selected && styles.monthCellSelected, sameDate(date, new Date()) && styles.todayCell]}
                        onPress={() => chooseDate(date)} accessibilityRole="button" accessibilityState={{ selected }}
                        accessibilityLabel={`${dateLabel(date)}${meal ? ', 식사 기록 있음' : ', 기록 없음'}${ai ? ', AI 활동 기록 있음' : ''}`}>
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
                    {activityLoading ? 'AI 활동 기록 불러오는 중…' : activityError ? 'AI 활동 기록(확인 불가)' : 'AI 활동 기록'}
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
                  <Text style={styles.metricLabel}>기록된 열량</Text>
                  <Text style={styles.metricValue}>{calorieTextOf(daySummary)}</Text>
                  {!!calorieNoteOf(daySummary) && <Text style={styles.metricNote}>{calorieNoteOf(daySummary)}</Text>}
                </View>
                <View style={styles.metric}>
                  <Text style={styles.metricLabel}>끼니·간식</Text>
                  <Text style={styles.metricValue}>끼니 {mealTextOf(daySummary)} · 간식 {snackTextOf(daySummary)}</Text>
                </View>
              </View>
              {MEAL_SLOTS.map(renderMealSlot)}
            </Card>

            <View style={styles.analysisSection}>
              <SectionHeader title={`${summaryMonth.getMonth() + 1}월 식사 요약`}
                description="식사 기록을 돌아보는 참고 정보예요. 의료 진단을 대신하지 않아요." />
              {renderPeriodSummary(`${summaryMonth.getFullYear()}년 ${summaryMonth.getMonth() + 1}월`, monthSummary, monthKeys)}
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
  snackDot: { backgroundColor: color.accent, marginLeft: 2 },
  periodSummary: { marginTop: spacing.sm, paddingTop: spacing.sm, borderTopWidth: 1, borderTopColor: color.borderSubtle, gap: spacing.xxs },
  periodTitle: { ...typography.label, color: color.text },
  periodLine: { ...typography.bodySmall, color: color.text },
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
  metricNote: { ...typography.bodySmall, color: color.textSecondary, marginTop: spacing.xxs },
  mealRow: { paddingVertical: spacing.md, borderBottomWidth: 1, borderBottomColor: color.borderSubtle },
  mealTop: { flexDirection: 'row', alignItems: 'flex-start', gap: spacing.xs },
  mealIcon: { marginTop: 2 },
  mealCopy: { flex: 1, minWidth: 0 },
  mealTitleRow: { flexDirection: 'row', alignItems: 'center', flexWrap: 'wrap', gap: spacing.xs },
  mealTitle: { ...typography.label, color: color.text },
  mealValue: { ...typography.body, color: color.textSecondary, marginTop: spacing.xxs },
  calorie: { ...typography.bodySmall, color: color.textSecondary },
  calorieUnknown: { ...typography.bodySmall, color: color.textSecondary, fontStyle: 'italic' },
  mealActions: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.xs, marginTop: spacing.xs, marginLeft: 28 },
  confirmActions: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.xs, marginTop: spacing.sm },
  inlineRecipe: { marginTop: spacing.sm, padding: spacing.sm, borderRadius: radius.sm, backgroundColor: color.canvasMuted },
  inlineRecipeText: { ...typography.body, color: color.textSecondary, marginTop: spacing.xs },
  snackList: { marginTop: spacing.xxs, gap: spacing.xxs },
  snackRow: { flexDirection: 'row', alignItems: 'center', flexWrap: 'wrap', gap: spacing.xs },
  snackName: { flexShrink: 1 },
  entryList: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.xs, marginTop: spacing.sm },
  entryConflict: { marginTop: spacing.sm },
  entryError: { ...typography.body, color: color.error, marginTop: spacing.xs },
  analysisSection: { marginTop: spacing.xxl, gap: spacing.sm },
  analysisButton: { alignSelf: 'flex-start' },
  monthlyComment: { alignItems: 'flex-start', gap: spacing.xs, borderColor: color.border },
  monthlyText: { ...typography.body, color: color.textSecondary },
});
