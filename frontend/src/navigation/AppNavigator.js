import React, { useState, useEffect, useMemo, useRef } from 'react';
import { Modal, SafeAreaView, StyleSheet, Text, View, Platform, useWindowDimensions } from 'react-native';
import { StatusBar as ExpoStatusBar } from 'expo-status-bar';
import axios from 'axios';
import config from '../config';
import { debugLog, describeError } from '../utils/logger';

import { createGuestDraft } from '../utils/chatDrafts';
import ChatScreen from '../screens/ChatScreen';
import CalendarScreen from '../screens/CalendarScreen';
import HealthScreen from '../screens/HealthScreen';
import HealthCheckupScreen from '../screens/HealthCheckupScreen';
import LoginScreen from '../screens/LoginScreen';
import LandingPageScreen from '../screens/LandingPageScreen';
import MyRecipesScreen from '../screens/MyRecipesScreen';
import FeedScreen from '../screens/FeedScreen';
import NicknameScreen from '../screens/NicknameScreen';
import UpgradeScreen from '../screens/UpgradeScreen';
import PaymentResultScreen from '../screens/PaymentResultScreen';
import AccountSettingsScreen from '../screens/AccountSettingsScreen';
import PrivacyPolicyScreen from '../screens/PrivacyPolicyScreen';
import TermsScreen from '../screens/TermsScreen';
import ConsentScreen, { APP_DOCUMENT_VERSIONS } from '../screens/ConsentScreen';
import { consentReady } from '../features/account/access';
import { getConsents } from '../api/consents';
import NotFoundScreen from '../screens/NotFoundScreen';

import AppShell from '../components/AppShell';
import { AppModal, Button } from '../components/common';
import { useAuth } from '../context/AuthContext';
import { colors } from '../theme/colors';

/*
 * 앱 전체의 화면 전환을 담당하는 내비게이터입니다.
 * React Navigation 같은 라이브러리 대신 currentScreen 상태 하나로 어떤 화면을 보여 줄지 결정합니다.
 * 웹에서는 브라우저 주소(URL)와 currentScreen을 서로 맞춰 새로고침/뒤로가기도 동작하게 합니다.
 */

// 넓은 웹 화면에서도 왼쪽 사이드바/상단바(WebAppShell) 없이 전체 화면으로 보여 줄 화면들
const WEB_SHELL_EXCLUDED_SCREENS = [
  'login',
  'about',
  'payment-result',
  'upgrade',
  'privacy',
  'terms',
  'not-found',
];
const GUEST_SIGN_IN_SCREENS = ['login', 'privacy', 'terms'];

// 넓은 화면에서 채팅 목록을 접어 두었는지 기억합니다(웹 브라우저 저장소). 읽지 못하면 펼친 상태로 시작합니다.
const HISTORY_OPEN_KEY = 'salus.chatHistoryOpen';
const readHistoryOpen = () => {
  try {
    return Platform.OS !== 'web' || window.localStorage.getItem(HISTORY_OPEN_KEY) !== 'false';
  } catch (e) {
    return true;
  }
};

// 보호 화면 목록은 화면 이동 직전에 한 번 더 확인합니다.
// 라우팅만 숨기는 것으로는 부족하고, 사용자가 URL을 직접 입력하는 web 환경도 고려해야 합니다.
const PROTECTED_SCREENS = ['my-recipes', 'feed', 'nickname', 'calendar', 'health', 'health-checkup', 'account-settings'];

// 웹 상단바에 표시할 화면별 [제목, 부제목]
const WEB_SCREEN_TITLES = {
  about: ['서비스 소개', 'Salus 개인 맞춤형 AI 요리 서비스 플랫폼'],
  chat: ['채팅', '식사와 재료에 대해 물어보세요'],
  'my-recipes': ['내 레시피', '저장하고 내 입맛대로 고친 레시피를 모아 봅니다'],
  feed: ['레시피 피드', '다른 사용자가 공유한 레시피를 봅니다'],
  nickname: ['닉네임', '커뮤니티 활동에 보이는 이름을 정합니다'],
  calendar: ['식사 기록', 'AI가 추천한 식사와 직접 기록한 식단을 관리합니다'],
  health: ['건강 정보', '알레르기, 질환, 식이 제한을 안전하게 반영합니다'],
  'health-checkup': ['건강검진 분석', '검진 수치를 식단 추천으로 연결합니다'],
  'account-settings': ['계정과 개인정보', '계정, 구독, 개인정보 설정을 관리합니다'],
};

// 브라우저 탭 제목. 화면마다 달라야 탭·방문 기록·공유할 때 어느 화면인지 구분됩니다.
const WEB_DOCUMENT_TITLES = {
  about: 'SALUS — 내 건강을 이해하는 나만의 레시피',
  login: '로그인 | SALUS',
  upgrade: 'SALUS Plus | SALUS',
  'payment-result': '결제 결과 | SALUS',
  privacy: '개인정보 처리방침 | SALUS',
  terms: '서비스 이용약관 | SALUS',
  consent: '가입 동의 | SALUS',
  'not-found': '페이지를 찾을 수 없음 | SALUS',
};

const getDocumentTitle = (screen) => {
  if (WEB_DOCUMENT_TITLES[screen]) return WEB_DOCUMENT_TITLES[screen];
  const titles = WEB_SCREEN_TITLES[screen];
  return titles ? `${titles[0]} | SALUS` : 'SALUS';
};

// 웹 URL 경로 → 화면 id. 새로고침하거나 주소를 직접 입력했을 때 어떤 화면을 열지 결정합니다.
const WEB_PATH_TO_SCREEN = {
  '/': 'chat',
  '/chat': 'chat',
  '/my-recipes': 'my-recipes',
  '/feed': 'feed',
  '/nickname': 'nickname',
  '/calendar': 'calendar',
  '/health': 'health',
  '/health-checkup': 'health-checkup',
  '/account': 'account-settings',
  '/login': 'login',
  '/about': 'about',
  '/payment-result': 'payment-result',
  '/upgrade': 'upgrade',
  '/privacy': 'privacy',
  '/terms': 'terms',
};

// 예전 커뮤니티(레시피 허브) 주소는 화면을 없앴으므로 내 레시피 주소로 바꿔 엽니다. 로그인 확인은 내 레시피의 보호 흐름을 그대로 따릅니다.
const LEGACY_WEB_PATH_REDIRECTS = {
  '/community': '/my-recipes',
};

const normalizeFeedPostId = (value) => /^[1-9][0-9]{0,18}$/.test(String(value ?? '')) ? String(value) : null;
const createFeedRoute = (postId) => ({ postId, entryPostId: postId });
const normalizePaymentId = (value) => {
  const id = typeof value === 'string' ? value.trim() : '';
  return id && id.length <= 100 && !/[\s/\\?#%]/.test(id) ? id : null;
};

const normalizeLoginReturn = (route) => {
  const screen = route?.screen;
  if (screen === 'payment-result') {
    const paymentId = normalizePaymentId(route.paymentId);
    return paymentId ? { screen, paymentId } : null;
  }
  if (!PROTECTED_SCREENS.includes(screen)) return null;
  return screen === 'feed' ? { screen, postId: normalizeFeedPostId(route.postId) } : { screen };
};

const readWebRoute = () => {
  const pathname = window.location.pathname.replace(/\/+$/, '') || '/';
  const path = LEGACY_WEB_PATH_REDIRECTS[pathname] || pathname;
  const query = new URLSearchParams(window.location.search);
  const feedPostId = path === '/feed' ? normalizeFeedPostId(query.get('post')) : null;
  const paymentId = path === '/payment-result' ? normalizePaymentId(query.get('paymentId')) : null;
  const loginReturn = path === '/login'
    ? normalizeLoginReturn(window.history.state?.salusLoginReturn
      ?? { screen: 'payment-result', paymentId: window.history.state?.salusPaymentId })
    : null;
  return { path, feedPostId, paymentId, loginReturn, screen: WEB_PATH_TO_SCREEN[path] || 'not-found', redirected: path !== pathname };
};

// 화면 id → 웹 URL 경로(WEB_PATH_TO_SCREEN의 반대 방향). 목록에 없으면 "/화면id"를 사용합니다.
const getWebPathForScreen = (screen) => {
  const map = {
    'account-settings': '/account',
    login: '/login',
    about: '/about',
    'payment-result': '/payment-result',
    upgrade: '/upgrade',
    privacy: '/privacy',
    terms: '/terms',
  };

  return map[screen] || `/${screen}`;
};

// 로그인이 필요한 화면인지 확인합니다.
const isProtectedScreen = (screen) => PROTECTED_SCREENS.includes(screen);

// 비어 있는 건강 프로필 객체를 새로 만듭니다(매번 새 배열을 만들어 이전 사용자 데이터와 공유되지 않게 합니다).
const createEmptyHealthProfile = () => ({
  allergies: [],
  chronicConditions: [],
  dietaryRestrictions: [],
  medications: [],
  goals: [],
});

/**
 * 최상위 화면 컴포넌트입니다.
 * - 여러 화면이 함께 쓰는 상태(채팅 메시지, 건강 프로필, 식단)를 여기서 보관하고 props로 내려 줍니다.
 * - 서비스 화면은 화면 크기에 맞춰 공통 상단 메뉴를 사용합니다.
 */
export default function AppNavigator() {
  const { width } = useWindowDimensions();
  const [currentScreen, setCurrentScreen] = useState(() => (
    Platform.OS === 'web' && typeof window !== 'undefined' ? readWebRoute().screen : 'chat'
  ));
  const [isSidebarOpen, setIsSidebarOpen] = useState(false);
  const [loginReturn, setLoginReturn] = useState(() =>
    Platform.OS === 'web' && typeof window !== 'undefined' ? readWebRoute().loginReturn : null);
  const [feedRoute, setFeedRoute] = useState(() => createFeedRoute(
    Platform.OS === 'web' && typeof window !== 'undefined' ? readWebRoute().feedPostId : null));
  const feedPostId = feedRoute.postId;
  const [paymentId, setPaymentId] = useState(() =>
    Platform.OS === 'web' && typeof window !== 'undefined' ? readWebRoute().paymentId : null);
  const upgradeReturn = useRef('chat');
  const [desktopHistoryOpen, setDesktopHistoryOpen] = useState(readHistoryOpen);
  const [newChatRequested, setNewChatRequested] = useState(false);
  const [chatWasOpened, setChatWasOpened] = useState(false);
  // 다른 화면이 채팅으로 넘긴 질문(예: 식사 기록의 "채팅으로 추천받기"). 채팅 화면이 입력창에 채운 뒤 비웁니다.
  const [chatPrompt, setChatPrompt] = useState(null);
  const dockedHistory = width >= 768;
  // 저장하지 않은 편집이 있는 화면(건강 정보)이 등록하는 확인 함수입니다. true를 돌려주면 떠나기 전에 묻습니다.
  // 초안 자체는 그 화면 안에만 있고 여기에도 브라우저 저장소에도 남기지 않습니다.
  const leaveGuardRef = useRef(null);
  const currentScreenRef = useRef(currentScreen);
  currentScreenRef.current = currentScreen;
  // 앱이 직접 일으킨 뒤로/앞으로 이동이 도착할 곳입니다: { idx: 순번 | 'unknown', dir: 이동 방향 ±1, steps }.
  // 이 순번에 도착한 이동만 확인 없이 통과시킵니다. 그 사이 사용자가 다시 누른 이동은 다시 막고,
  // 중간에 순번 없는 기록(주소창에서 직접 붙인 #해시 등)을 만나면 같은 방향으로 한 칸씩 더 이동합니다.
  const allowPopToRef = useRef(null);
  // 웹 방문 기록마다 순번(salusIdx)을 붙여, 뒤로/앞으로 가기를 막을 때 기록을 지우지 않고 go(±n)로 되돌립니다.
  const historyIdxRef = useRef(0);
  // 마지막으로 머문 기록의 경로(해시 제외)입니다. 막 생긴 해시 이동 기록인지 가릴 때 씁니다.
  const historyPathRef = useRef(null);
  // 지금 머문 기록에 순번이 있는지입니다. 없으면 다른 기록까지의 거리를 계산할 수 없습니다.
  const historyNumberedRef = useRef(true);
  const writeHistory = (mode, state, url) => {
    const idx = mode === 'push' ? historyIdxRef.current + 1 : historyIdxRef.current;
    historyIdxRef.current = idx;
    const next = { ...(state || {}), salusIdx: idx };
    if (mode === 'push') window.history.pushState(next, '', url);
    else window.history.replaceState(next, '', url);
    historyPathRef.current = window.location.pathname;
    historyNumberedRef.current = true;
  };
  const [pendingLeave, setPendingLeave] = useState(null); // { proceed, waiting? } | null
  const pendingLeaveRef = useRef(null);
  pendingLeaveRef.current = pendingLeave;
  const registerLeaveGuard = useMemo(() => guard => { leaveGuardRef.current = guard; }, []);
  // false: 바로 이동, true: 저장하지 않은 변경 있음, 'saving': 저장 요청이 진행 중
  const leaveState = () => leaveGuardRef.current?.() || false;
  const hasUnsavedEdit = () => Boolean(leaveState());
  // 저장 중이면 끝날 때까지 이동을 보류하고, 저장하지 않은 편집이 있으면 묻고, 없으면 바로 이동합니다.
  const guardLeave = proceed => {
    const state = leaveState();
    if (state) {
      setPendingLeave({ proceed, waiting: state === 'saving' });
      return false;
    }
    proceed();
    return true;
  };
  const confirmLeave = () => {
    const leave = pendingLeave;
    setPendingLeave(null);
    leaveGuardRef.current = null;
    leave?.proceed();
  };
  // 건강 화면이 저장 요청을 마치면 알려 줍니다. 성공해 변경이 없어졌으면 보류한 이동을 이어 가고,
  // 실패해 변경이 남아 있으면 그때 "저장하지 않고 나가기"를 묻습니다.
  const handleSaveSettled = () => {
    const leave = pendingLeaveRef.current;
    if (!leave?.waiting) return;
    const state = leaveState();
    if (state === 'saving') return;
    if (state) {
      setPendingLeave({ proceed: leave.proceed });
      return;
    }
    setPendingLeave(null);
    leave.proceed();
  };

  useEffect(() => {
    if (currentScreen === 'chat') setChatWasOpened(true);
  }, [currentScreen]);

  useEffect(() => {
    if (Platform.OS !== 'web') return;
    try {
      window.localStorage.setItem(HISTORY_OPEN_KEY, desktopHistoryOpen ? 'true' : 'false');
    } catch (e) {
      // 저장하지 못해도 이번 화면에서는 그대로 동작합니다.
    }
  }, [desktopHistoryOpen]);

  // 좁은 화면에서 연 채팅 목록 창은 넓은 화면이 되면 닫습니다. 다시 좁아졌을 때 저절로 열리지 않게 합니다.
  useEffect(() => {
    if (dockedHistory) setIsSidebarOpen(false);
  }, [dockedHistory]);
  const { isLoggedIn, user, token, logout, refreshUser, loading: authLoading, requestGeneration } = useAuth();
  // 닉네임 화면을 떠날 곳. 저장하면 screen, 취소하면 cancelScreen(없으면 screen)으로 갑니다. null이면 계정 화면.
  const [nicknameReturn, setNicknameReturn] = useState(null); // { screen, data, cancelScreen, cancelData } | null

  // 가입 동의: 로그인하면 서버에 현재 문서 버전에 동의했는지 묻습니다. 동의 전에는 닉네임보다 먼저 동의 화면을 보여 줍니다.
  // 조회에 실패하면 정책·계정 관리·로그아웃을 계속 제공하고 나머지 화면은 재확인을 기다립니다.
  // 대신 동의 화면이 영영 안 뜨지 않도록 다시 묻습니다: 잠시 뒤 최대 2번, 화면을 옮길 때, 서버가 요청을 403으로 막을 때.
  const sessionKey = JSON.stringify([requestGeneration, user?.id, isLoggedIn]);
  // 약관을 열어도 현재 이메일 인증 단계와 동의 선택을 유지한다.
  const [documentView, setDocumentView] = useState(null);
  const lastDocument = useRef(null);
  const openDocument = screen => {
    if (screen !== 'privacy' && screen !== 'terms') return;
    const view = { screen, owner: sessionKey, origin: currentScreen };
    if (Platform.OS === 'web') {
      writeHistory('push', { ...window.history.state, salusDocument: screen }, window.location.href);
      lastDocument.current = { index: historyIdxRef.current, view };
    }
    setDocumentView(view);
  };
  const closeDocument = () => {
    if (Platform.OS === 'web' && window.history.state?.salusDocument) window.history.back();
    else setDocumentView(null);
  };
  const visibleDocument = documentView?.owner === sessionKey && documentView.origin === currentScreen
    ? documentView.screen : null;
  const [consentSnapshot, setConsentState] = useState(null);
  const consentState = consentSnapshot?.owner === sessionKey ? consentSnapshot : null;
  const [consentFetchSeq, setConsentFetchSeq] = useState(0);
  const [consentFailed, setConsentFailed] = useState(false);
  const consentStateRef = useRef(null);
  const consentRetryCountRef = useRef(0);
  consentStateRef.current = consentState;
  useEffect(() => {
    if (!isLoggedIn || !token) {
      setConsentState(null);
      setConsentFailed(false);
      consentRetryCountRef.current = 0;
      return undefined;
    }
    let cancelled = false;
    let retryTimer = null;
    getConsents(token)
      .then((response) => {
        if (cancelled) return;
        const data = response.data;
        if (typeof data?.required !== 'boolean' || !data.versions ||
            !Object.keys(APP_DOCUMENT_VERSIONS).every(key => typeof data.versions[key] === 'string')) {
          throw new Error('Invalid consent status');
        }
        setConsentState({ owner: sessionKey, versions: data.versions, required: !consentReady(data, APP_DOCUMENT_VERSIONS) });
        setConsentFailed(false);
        consentRetryCountRef.current = 0;
      })
      .catch((e) => {
        if (cancelled) return;
        debugLog('Consent status failed', describeError(e));
        setConsentFailed(true);
        if (consentRetryCountRef.current < 2) {
          consentRetryCountRef.current += 1;
          retryTimer = setTimeout(() => setConsentFetchSeq(seq => seq + 1), 5000 * consentRetryCountRef.current);
        }
      });
    return () => {
      cancelled = true;
      if (retryTimer) clearTimeout(retryTimer);
    };
  }, [isLoggedIn, token, sessionKey, consentFetchSeq]);

  // 동의 여부를 모르는 동안 서버가 403으로 막으면(동의 필요 등) 동의 상태를 다시 묻습니다.
  useEffect(() => {
    const interceptor = axios.interceptors.response.use(
      response => response,
      error => {
        // 동의 조회 자체의 403은 제외합니다(다시 물어도 같은 응답이라 계속 반복됨).
        const url = String(error?.config?.url || '');
        const needsConsent = error?.response?.data?.message?.includes?.('동의가 필요해요');
        if (error?.response?.status === 403 && (consentStateRef.current === null || needsConsent)
            && !url.includes('/consents')) {
          if (needsConsent) setConsentState(null);
          setConsentFetchSeq(seq => seq + 1);
        }
        return Promise.reject(error);
      }
    );
    return () => axios.interceptors.response.eject(interceptor);
  }, []);

  // 묻지 못한 채로 화면을 옮기면 다시 묻습니다.
  useEffect(() => {
    if (consentFailed && consentStateRef.current === null) setConsentFetchSeq(seq => seq + 1);
  }, [currentScreen]);

  useEffect(() => {
    if (isLoggedIn && token) refreshUser();
  }, [isLoggedIn, token]);
  const hasSession = isLoggedIn && Boolean(token);

  // 공용 상태 관리 (게스트 또는 API 동기화 기반)
  const accountScope = useMemo(() => ({ requestGeneration }), [isLoggedIn, user?.id, requestGeneration]);
  // 편집 중인 레시피는 현재 로그인 세션의 메모리에만 보관한다.
  const guestDraft = useMemo(() => isLoggedIn ? null : createGuestDraft(requestGeneration),
    [isLoggedIn, requestGeneration]);
  const recipeDrafts = useMemo(() => new Map(), [accountScope]);
  const currentAccountScope = useRef(accountScope);
  currentAccountScope.current = accountScope;
  // 렌더 단계부터 이전 계정의 메시지를 숨기고, 이전 요청이 늦게 끝나도 새 계정에는 쓰지 않는다.
  const [chatCache, setChatCache] = useState(() => ({ owner: accountScope, data: [] }));
  const messages = chatCache.owner === accountScope ? chatCache.data : [];
  const setMessages = useMemo(() => update => setChatCache(previous => {
    if (currentAccountScope.current !== accountScope) return previous;
    const before = previous.owner === accountScope ? previous.data : [];
    return { owner: accountScope, data: typeof update === 'function' ? update(before) : update };
  }), [accountScope]);
  const [healthCache, setHealthCache] = useState(() => ({ owner: accountScope, data: createEmptyHealthProfile() }));
  const healthProfile = healthCache.owner === accountScope ? healthCache.data : createEmptyHealthProfile();
  const setHealthProfile = data => {
    // 편집 화면에서 떠난 뒤 응답이 와도 다른 로그인 세션의 채팅에는 반영하지 않습니다.
    setHealthCache(previous => currentAccountScope.current === accountScope ? { owner: accountScope, data } : previous);
  };
  const [mealCache, setMealCache] = useState(() => ({ owner: accountScope, data: {}, writeVersion: 0 }));
  const mealData = mealCache.owner === accountScope ? mealCache.data : {};
  const mealWriteVersion = mealCache.owner === accountScope ? mealCache.writeVersion : 0;
  // 저장 확인 전에 시작된 캘린더 조회가 최신 기록을 덮어쓰지 않게 합니다.
  const onMealSaved = (update = data => data) => {
    setMealCache(previous => {
      if (currentAccountScope.current !== accountScope) return previous;
      const sameOwner = previous.owner === accountScope;
      return { owner: accountScope, data: update(sameOwner ? previous.data : {}),
        writeVersion: (sameOwner ? previous.writeVersion : 0) + 1 };
    });
  };
  const onMealsLoaded = (data, requestedVersion) => {
    setMealCache(previous => {
      const writeVersion = previous.owner === accountScope ? previous.writeVersion : 0;
      if (currentAccountScope.current !== accountScope || writeVersion !== requestedVersion) return previous;
      return { owner: accountScope, data, writeVersion };
    });
  };

  // 웹: 처음 열릴 때와 브라우저 뒤로/앞으로 가기(popstate) 때 URL에 맞는 화면으로 전환합니다.
  useEffect(() => {
    if (Platform.OS === 'web') {
      const initialIdx = window.history.state?.salusIdx;
      if (Number.isInteger(initialIdx)) historyIdxRef.current = initialIdx;
      else window.history.replaceState({ ...(window.history.state || {}), salusIdx: 0 }, '', window.location.href);
      historyPathRef.current = window.location.pathname;

      const syncPath = event => {
        if (event) {
          const last = lastDocument.current;
          setDocumentView(last && last.index === event.state?.salusIdx &&
            last.view.screen === event.state?.salusDocument ? last.view : null);
        }
        // 브라우저 뒤로/앞으로 가기로 편집 중인 화면을 떠나려 하면, 같은 거리만큼 되돌아가 두고 먼저 묻습니다.
        // "나가기"를 고르면 원래 가려던 기록으로 다시 이동합니다. 방문 기록은 지우지 않습니다.
        let nextIdx = event?.state?.salusIdx;
        const expected = allowPopToRef.current;
        // 저장된 상태가 없고 경로는 그대로인 채 해시만 바뀐 기록은 해시(#) 이동으로 방금 생긴 기록입니다.
        // 되돌리는 중이 아니면 그 자리에서 현재+1 순번을 붙여, 이후 거리 계산이 실제 이동 칸 수와 맞게 합니다.
        // 그 밖의 순번 없는 기록(예전 버전에서 생긴 기록 등)은 방향을 알 수 없으므로 순번을 붙이지 않고,
        // 편집 중이면 아래의 안전한 방식(현재 화면을 다시 넣고 묻기)으로 처리합니다.
        if (event && !Number.isInteger(nextIdx) && expected === null
          && event.state == null && window.location.pathname === historyPathRef.current) {
          nextIdx = historyIdxRef.current + 1;
          window.history.replaceState({ ...(window.history.state || {}), salusIdx: nextIdx }, '', window.location.href);
        }
        if (event && expected !== null) {
          const arrived = expected.idx === 'unknown' ? !Number.isInteger(nextIdx) : nextIdx === expected.idx;
          if (arrived) {
            allowPopToRef.current = null;
          } else if (hasUnsavedEdit()) {
            // 되돌리는 도중 사용자가 또 이동했거나 순번 없는 기록을 만났습니다. 편집 중인 화면 기록까지 계속 돌아갑니다.
            expected.steps += 1;
            if (expected.steps > 20) {
              allowPopToRef.current = null;
              writeHistory('push', {}, getWebPathForScreen(currentScreenRef.current));
            } else if (Number.isInteger(nextIdx)) {
              expected.dir = Math.sign(historyIdxRef.current - nextIdx) || expected.dir;
              window.history.go(historyIdxRef.current - nextIdx);
            } else {
              window.history.go(expected.dir);
            }
            return;
          } else if (!Number.isInteger(nextIdx) && expected.idx !== 'unknown' && expected.steps < 20) {
            // "나가기"로 이동하는 중 순번 없는 기록을 만나면 같은 방향으로 계속 가 원래 고른 기록에 도착합니다.
            expected.steps += 1;
            window.history.go(expected.dir);
            return;
          } else {
            allowPopToRef.current = null;
          }
        } else if (event && hasUnsavedEdit() && readWebRoute().screen !== currentScreenRef.current) {
          const waiting = leaveState() === 'saving';
          if (historyNumberedRef.current && Number.isInteger(nextIdx) && nextIdx !== historyIdxRef.current) {
            allowPopToRef.current = { idx: historyIdxRef.current, dir: Math.sign(historyIdxRef.current - nextIdx), steps: 0 };
            window.history.go(historyIdxRef.current - nextIdx);
            const leave = () => {
              allowPopToRef.current = { idx: nextIdx, dir: Math.sign(nextIdx - historyIdxRef.current), steps: 0 };
              window.history.go(nextIdx - historyIdxRef.current);
            };
            setPendingLeave({ proceed: leave, waiting });
            return;
          }
          // 거리를 계산할 수 없는 경우(도착한 기록이나 지금 기록에 순번이 없음): 도착한 기록 바로 뒤에 편집 화면을 다시 넣고 묻습니다.
          // "나가기"는 한 칸 뒤, 즉 원래 도착했던 기록으로 돌아갑니다. 이 기록 뒤의 앞으로 가기 기록은 사라집니다.
          const arrival = Number.isInteger(nextIdx) ? nextIdx : 'unknown';
          if (Number.isInteger(nextIdx)) historyIdxRef.current = nextIdx;
          writeHistory('push', {}, getWebPathForScreen(currentScreenRef.current));
          setPendingLeave({ proceed: () => { allowPopToRef.current = { idx: arrival, dir: -1, steps: 0 }; window.history.back(); }, waiting });
          return;
        }
        if (Number.isInteger(nextIdx)) historyIdxRef.current = nextIdx;
        historyPathRef.current = window.location.pathname;
        historyNumberedRef.current = Number.isInteger(nextIdx);
        const { path, screen, feedPostId: linkedPostId, paymentId: linkedPaymentId, loginReturn: resume, redirected } = readWebRoute();
        if (redirected) writeHistory('replace', {}, path);
        setFeedRoute(createFeedRoute(linkedPostId));
        setPaymentId(linkedPaymentId);
        setLoginReturn(resume);
        setCurrentScreen(screen);
      };

      syncPath();
      window.addEventListener('popstate', syncPath);
      return () => window.removeEventListener('popstate', syncPath);
    }
  }, []);

  // 웹: 화면이 바뀔 때마다 브라우저 탭 제목을 맞춥니다.
  useEffect(() => {
    if (Platform.OS !== 'web' || typeof document === 'undefined') return;
    document.title = getDocumentTitle(currentScreen);
  }, [currentScreen]);

  // 로그인이 필요한 화면에 세션 없이 들어온 경우 로그인 화면으로 보냅니다.
  useEffect(() => {
    if (authLoading || hasSession || !isProtectedScreen(currentScreen)) {
      return;
    }

    // 저장소 복원 중에는 기다리고, 복원이 끝났는데 세션이 없으면 로그인 화면으로 보냅니다.
    const resume = normalizeLoginReturn({ screen: currentScreen, postId: feedPostId });
    setLoginReturn(resume);
    setPaymentId(null);
    setCurrentScreen('login');
    if (Platform.OS === 'web') {
      writeHistory('replace', { salusLoginReturn: resume }, '/login');
    }
  }, [authLoading, currentScreen, feedPostId, hasSession]);

  // 로그인 사용자가 앱을 열면 활동 기록(관리자 대시보드 DAU 집계용)을 남깁니다. 실패해도 화면에는 영향이 없습니다.
  useEffect(() => {
    if (isLoggedIn && token) {
      const logActivity = async () => {
        try {
          await axios.post(`${config.API_BASE_URL}/activities/log`, { isAi: false }, {
            headers: { Authorization: `Bearer ${token}` }
          });
        } catch (e) {
          debugLog("Activity log failed", describeError(e));
        }
      };
      logActivity();
    }
  }, [isLoggedIn, token]);

  // 로그인 상태가 변동될 때(로그인 완료 또는 로그아웃 실행) 대화방 세션과 건강 정보를 상호 분리합니다.
  // 알레르기 정보가 이전 사용자나 게스트 채팅으로 섞이면 추천 결과와 개인정보 보호가 동시에 깨질 수 있습니다.
  // 토큰은 조건에 넣지 않습니다. 같은 사용자의 토큰 자동 갱신만으로 보던 대화 화면이 비워지면 채팅 화면이 기억하는 대화방과 어긋납니다(ChatScreen과 같은 기준).
  useEffect(() => {
    setChatCache(previous => previous.owner === accountScope ? previous : { owner: accountScope, data: [] });
    setHealthCache(previous => previous.owner === accountScope ? previous : { owner: accountScope, data: createEmptyHealthProfile() });
    setMealCache(previous => previous.owner === accountScope ? previous : { owner: accountScope, data: {}, writeVersion: 0 });
    setChatPrompt(previous => previous?.owner === accountScope ? previous : null);
    // 계정이 바뀌면(로그아웃·세션 만료 포함) 이전 계정의 이탈 확인창도 닫습니다.
    setPendingLeave(null);
  }, [accountScope]);

  /**
   * 화면 이동 함수입니다. 모든 화면에 onNavigate로 전달됩니다.
   * data: 이동할 화면에 넘길 값(닉네임 화면이면 돌아갈 곳 { returnTo, returnData, cancelTo, cancelData })
   * 웹에서는 history.pushState로 URL도 함께 바꿔 브라우저 뒤로가기가 동작하게 합니다.
   */
  const handleNavigate = (screen, data = null, { replace = false, force = false } = {}) => {
    if (!force && screen !== currentScreen && hasUnsavedEdit()) {
      setPendingLeave({ proceed: () => handleNavigate(screen, data, { replace, force: true }), waiting: leaveState() === 'saving' });
      return false;
    }
    const linkedPostId = screen === 'feed' ? normalizeFeedPostId(data?.postId) : null;
    const linkedPaymentId = screen === 'payment-result' ? normalizePaymentId(data?.paymentId) : null;
    if (!authLoading && isProtectedScreen(screen) && !hasSession) {
      // 클라이언트 보호는 사용자 경험을 위한 1차 방어입니다.
      // 실제 데이터 보호는 백엔드 JWT 인증이 담당하지만, 화면에서도 불필요한 API 호출을 줄입니다.
      const resume = normalizeLoginReturn({ screen, postId: linkedPostId });
      setLoginReturn(resume);
      setPaymentId(null);
      if (Platform.OS === 'web') {
        document.activeElement?.blur?.();
      }
      setCurrentScreen('login');
      if (Platform.OS === 'web') {
        writeHistory('push', { salusLoginReturn: resume }, '/login');
      }
      return;
    }

    if (screen === 'upgrade' && currentScreen !== 'upgrade') {
      upgradeReturn.current = currentScreen;
    }
    const resume = screen === 'login' ? normalizeLoginReturn({ screen: data?.returnTo, paymentId: data?.paymentId }) : null;
    if (screen === 'nickname') {
      // 다른 화면에서 닉네임이 필요해 넘어온 경우, 정한 뒤(또는 취소하면) 원래 화면으로 돌아갑니다.
      setNicknameReturn(data?.returnTo ? {
        screen: data.returnTo,
        data: data.returnData,
        cancelScreen: data.cancelTo || data.returnTo,
        cancelData: data.cancelTo ? data.cancelData : data.returnData,
      } : null);
    }
    // 숨겨 두는 화면(채팅)의 버튼이 포커스를 쥔 채 가려지면 포커스 테두리가 남으므로 이동 전에 포커스를 놓습니다.
    if (Platform.OS === 'web' && screen !== currentScreen) {
      document.activeElement?.blur?.();
    }
    if (screen === 'chat' && typeof data?.prompt === 'string' && data.prompt.trim()) {
      setChatPrompt({ owner: accountScope, text: data.prompt });
    }
    setFeedRoute(createFeedRoute(linkedPostId));
    setPaymentId(linkedPaymentId);
    setLoginReturn(resume);
    setCurrentScreen(screen);
    if (Platform.OS === 'web') {
      const path = getWebPathForScreen(screen);
      const query = screen === 'payment-result' && linkedPaymentId
        ? `?paymentId=${encodeURIComponent(linkedPaymentId)}`
        : linkedPostId ? `?post=${encodeURIComponent(linkedPostId)}` : '';
      const historyState = resume ? { salusLoginReturn: resume } : {};
      if (replace) {
        writeHistory('replace', historyState, path + query);
      } else {
        writeHistory('push', historyState, path + query);
      }
    }
    return true;
  };

  const handleLogout = () => {
    // 기기의 세션은 즉시 비워집니다. 서버 토큰 폐기 뒤에 화면을 다시 바꾸지 않습니다.
    // 로그아웃은 묻지 않습니다. 편집 중이던 건강 정보 초안은 화면과 함께 바로 버려집니다.
    leaveGuardRef.current = null;
    setPendingLeave(null);
    void logout();
    handleNavigate('chat', null, { replace: true, force: true });
  };

  // 동의 화면은 건너뛸 수 없습니다. 약관·처리방침을 읽는 화면과 소개·결제 결과 화면에서만 잠시 비켜 줍니다.
  // 계정과 개인정보 화면도 비켜 줍니다: 동의하지 않는 기존 회원도 저장된 데이터를 보고 탈퇴할 수 있어야 합니다.
  const CONSENT_PROMPT_EXCLUDED = ['login', 'payment-result', 'about', 'privacy', 'terms', 'not-found', 'account-settings'];
  const shouldPromptConsent = isLoggedIn && consentState?.required !== false && !CONSENT_PROMPT_EXCLUDED.includes(currentScreen);


  // 채팅 화면. 공통 상단 메뉴 안에서는 다른 탭을 보는 동안에도 숨겨 둔 채 유지해 대화·입력·기다리는 답을 잃지 않습니다.
  const renderChat = (active) => (
    <ChatScreen key={sessionKey}
      messages={messages}
      setMessages={setMessages}
      healthProfile={healthProfile}
      onMealSaved={onMealSaved}
      isSidebarOpen={isSidebarOpen}
      desktopHistoryOpen={desktopHistoryOpen}
      onCollapseDesktopHistory={() => setDesktopHistoryOpen(false)}
      onToggleSidebar={() => setIsSidebarOpen(true)}
      onLoginPress={() => handleNavigate('login')}
      onNavigate={handleNavigate}
      onCloseSidebar={() => setIsSidebarOpen(false)}
      newChatRequested={newChatRequested}
      onNewChatHandled={() => setNewChatRequested(false)}
      guestDraft={guestDraft}
      pendingPrompt={chatPrompt?.owner === accountScope ? chatPrompt.text : null}
      onPromptHandled={() => setChatPrompt(previous => previous === chatPrompt ? null : previous)}
      active={active}
      webMode={true}
    />
  );

  // currentScreen 값에 맞는 화면 컴포넌트를 반환합니다.
  const renderScreen = () => {
    if (shouldPromptConsent) {
      return (
        <ConsentScreen
          key={sessionKey}
          versions={consentState?.versions}
          failed={!consentState && consentFailed}
          onRetry={() => { setConsentFailed(false); setConsentFetchSeq(n => n + 1); }}
          onAgreed={() => setConsentState(previous => previous?.owner === sessionKey ? { ...previous, required: false } : previous)}
          onOpenDocument={openDocument}
          onOpenAccount={() => handleNavigate('account-settings')}
          onLogout={handleLogout}
        />
      );
    }
    switch (currentScreen) {
      case 'nickname':
        {
          const afterSave = () => (nicknameReturn
            ? handleNavigate(nicknameReturn.screen, nicknameReturn.data)
            : handleNavigate('account-settings'));
          const afterCancel = () => (nicknameReturn
            ? handleNavigate(nicknameReturn.cancelScreen, nicknameReturn.cancelData)
            : handleNavigate('account-settings'));
          return <NicknameScreen mode="edit" onDone={afterSave} onSkip={afterCancel} />;
        }
      case 'payment-result':
        return <PaymentResultScreen key={sessionKey + (paymentId || '')} paymentId={paymentId} onNavigate={handleNavigate} />;
      case 'about':
        return <LandingPageScreen onNavigate={handleNavigate} />;
      case 'privacy':
        return <PrivacyPolicyScreen onNavigate={handleNavigate} />;
      case 'terms':
        return <TermsScreen onNavigate={handleNavigate} />;
      case 'not-found':
        return <NotFoundScreen onNavigate={handleNavigate} />;
      case 'chat':
        return renderChat(true);
      case 'my-recipes':
        return <MyRecipesScreen key={sessionKey} drafts={recipeDrafts} onToggleSidebar={() => setIsSidebarOpen(true)} onNavigate={handleNavigate} webMode={true} />;
      case 'feed':
        return <FeedScreen key={sessionKey + (feedRoute.entryPostId || 'feed-list')} initialPostId={feedPostId}
          onBack={() => handleNavigate('my-recipes')}
          onCloseLinkedPost={() => {
            // 상세를 닫아도 피드를 다시 마운트하지 않아 완료 메시지와 목록 상태가 이어집니다.
            setFeedRoute(previous => ({ ...previous, postId: null }));
            if (Platform.OS === 'web') writeHistory('replace', {}, '/feed');
          }}
          webMode={true} />;
      case 'calendar':
        return <CalendarScreen key={sessionKey} mealData={mealData} mealWriteVersion={mealWriteVersion} onMealsLoaded={onMealsLoaded} onMealChanged={onMealSaved}
          isSidebarOpen={isSidebarOpen} onToggleSidebar={() => setIsSidebarOpen(true)} onNavigate={handleNavigate} webMode={true} />;
      case 'health':
        return <HealthScreen key={sessionKey} healthProfile={healthProfile} setHealthProfile={setHealthProfile} isSidebarOpen={isSidebarOpen} onToggleSidebar={() => setIsSidebarOpen(true)} onNavigate={handleNavigate} registerLeaveGuard={registerLeaveGuard} onSaveSettled={handleSaveSettled} webMode={true} />;
      case 'health-checkup':
        return <HealthCheckupScreen key={sessionKey} onToggleSidebar={() => setIsSidebarOpen(true)} onNavigate={handleNavigate} registerLeaveGuard={registerLeaveGuard} onSaveSettled={handleSaveSettled} webMode={true} />;
      case 'account-settings':
        return <AccountSettingsScreen key={sessionKey} onOpenDocument={openDocument} onToggleSidebar={() => setIsSidebarOpen(true)} onNavigate={handleNavigate} webMode={true} />;
      case 'login':
        return <LoginScreen guestDraft={guestDraft}
          destinationLabel={loginReturn?.screen === 'payment-result' ? '결제 결과' : WEB_SCREEN_TITLES[loginReturn?.screen]?.[0]}
          onLogin={text => {
            if (text) setChatPrompt({ owner: accountScope, text });
            handleNavigate(loginReturn?.screen || 'chat', loginReturn, { replace: true });
          }}
          onGuest={() => handleNavigate('chat', null, { replace: true })}
          onOpenPrivacy={() => openDocument('privacy')}
          onOpenTerms={() => openDocument('terms')} />;
      case 'upgrade':
        return (
          <UpgradeScreen
            onNavigate={handleNavigate}
            onBack={() => handleNavigate(upgradeReturn.current)}
            onSuccess={() => handleNavigate('chat')}
          />
        );
      default:
        return null;
    }
  };

  // 저장된 세션을 확인하는 동안 로그인이 필요한 화면은 마운트하지 않습니다.
  const canRenderScreen = hasSession || !isProtectedScreen(currentScreen);
  // 넓은 웹 화면이고 제외 목록에 없는 화면이면 WebAppShell로 감쌉니다.
  const shouldUseWebShell = !WEB_SHELL_EXCLUDED_SCREENS.includes(currentScreen);
  // 게스트가 로그인이나 약관을 확인하고 돌아올 때 입력과 대화를 그대로 이어갑니다.
  // 로그인 성공이나 계정 변경 시에는 위 인증 상태 효과에서 기존 채팅을 초기화합니다.
  const keepGuestChat = chatWasOpened && !isLoggedIn && GUEST_SIGN_IN_SCREENS.includes(currentScreen);
  const keepChatMounted = canRenderScreen && (!isLoggedIn || consentState?.required === false) && (shouldUseWebShell || keepGuestChat);
  const chatVisible = keepChatMounted && shouldUseWebShell && currentScreen === 'chat';
  const screenContent = canRenderScreen && !chatVisible ? renderScreen() : null;

  return (
    <View style={styles.container}>
      <ExpoStatusBar style="auto" />

      {(shouldUseWebShell || keepChatMounted) && (
        <View style={[styles.screenLayer, !shouldUseWebShell && styles.hiddenLayer]} aria-hidden={!shouldUseWebShell}>
          <AppShell
            currentScreen={currentScreen}
            onNavigate={handleNavigate}
            isLoggedIn={isLoggedIn}
            user={user}
            onLogout={handleLogout}
            historyExpanded={dockedHistory ? desktopHistoryOpen : isSidebarOpen}
            onOpenHistory={() => guardLeave(() => {
              handleNavigate('chat', null, { force: true });
              if (dockedHistory) setDesktopHistoryOpen(open => currentScreen === 'chat' ? !open : true);
              else setIsSidebarOpen(true);
            })}
            onNewChat={() => guardLeave(() => {
              handleNavigate('chat', null, { force: true }); setIsSidebarOpen(false); setNewChatRequested(true);
            })}
          >
            {/* 동의 재조회가 끝나도 계정 화면은 같은 위치에 유지해 입력과 조회 상태를 보존한다. */}
            <View style={styles.screens}>
              {keepChatMounted && (
                <View style={[styles.screenLayer, !chatVisible && styles.hiddenLayer]} aria-hidden={!chatVisible}>
                  {renderChat(chatVisible)}
                </View>
              )}
              {shouldUseWebShell && !chatVisible && <View style={styles.screenLayer}>{screenContent}</View>}
            </View>
          </AppShell>
        </View>
      )}
      {!shouldUseWebShell && screenContent}

      {!!visibleDocument && (
        <Modal visible onRequestClose={closeDocument} animationType="slide">
          <SafeAreaView style={styles.container}>
            {visibleDocument === 'privacy'
              ? <PrivacyPolicyScreen onBack={closeDocument} />
              : <TermsScreen onBack={closeDocument} />}
          </SafeAreaView>
        </Modal>
      )}

      <AppModal visible={Boolean(pendingLeave)} onClose={() => setPendingLeave(null)}
        title={pendingLeave?.waiting ? '건강 정보를 저장하는 중이에요' : '저장하지 않은 건강 정보가 있어요'}
        footer={pendingLeave?.waiting ? (
          <View style={styles.leaveActions}>
            <Button variant="secondary" label="이동 취소" onPress={() => setPendingLeave(null)} />
          </View>
        ) : (
          <View style={styles.leaveActions}>
            <Button variant="secondary" label="계속 편집" onPress={() => setPendingLeave(null)} />
            <Button variant="danger" label="저장하지 않고 나가기" onPress={confirmLeave} />
          </View>
        )}>
        <Text style={styles.leaveText}>{pendingLeave?.waiting
          ? '저장이 끝나면 바로 이동해요. 저장하지 못하면 다시 물어볼게요.'
          : '지금 나가면 추가하거나 삭제한 항목이 반영되지 않아요.'}</Text>
      </AppModal>


    </View>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1, width: '100%', backgroundColor: colors.background },
  screens: { flex: 1, minHeight: 0 },
  screenLayer: { flex: 1, minHeight: 0 },
  hiddenLayer: { display: 'none' },
  leaveActions: { flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'flex-end', gap: 8 },
  leaveText: { fontSize: 15, lineHeight: 22, color: colors.textSecondary },
});
