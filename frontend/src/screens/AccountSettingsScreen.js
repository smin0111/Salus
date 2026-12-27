import React, { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, Alert, Platform, SafeAreaView, ScrollView, StyleSheet, Text, TextInput, TouchableOpacity, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import axios from 'axios';
import { passwordIssue, remainingMethods } from '../features/account/access';
import { readSummary } from '../features/account/privacy';
import PrivacyControls from '../components/PrivacyControls';
import { FOCUS_PANEL, FocusKeeper } from '../components/common';
import { CookingMemories, PaymentHistory } from '../components/AccountActivity';
import config from '../config';
import { colors } from '../theme/colors';
import { personalPage } from '../theme/personalPage';
import { spacing, typography } from '../theme/tokens';
import { getThemePreference, isThemeSelectable, setThemePreference, subscribeThemePreference } from '../theme/webTheme';
import { useAuth } from '../context/AuthContext';
import { getApiErrorMessage as getErrorMessage, isAuthError } from '../utils/apiError';
import { logError } from '../utils/logger';

// "저장된 내 데이터" 목록: [서버 응답 필드 이름, 화면에 표시할 이름, 0이면 숨김, 관리 화면]
// 서버 응답 예: { healthProfiles: 1, mealLogs: 12, ... } (GET /api/users/me/data-summary)
// 예전 커뮤니티 항목은 화면과 API를 없앴으므로 남은 기록이 있을 때만 보여 줍니다(탈퇴하면 함께 지워짐).
const SUMMARY_LABELS = [
    ['healthProfiles', '건강정보', false, 'health'],
    ['healthCheckups', '건강검진', false, 'health-checkup'],
    ['mealLogs', '식단 기록', false, 'calendar'],
    ['userRecipes', '내 레시피', false, 'my-recipes'],
    ['recommendations', '추천 기록'],
    ['activityLogs', '이용 기록'],
    ['chatSessions', '대화방', false, 'chat'],
    ['chatMessages', '대화 메시지'],
    ['payments', '결제 기록', true],
    ['communityPosts', '예전 커뮤니티 글', true],
    ['comments', '예전 커뮤니티 댓글', true],
    ['likes', '예전 커뮤니티 좋아요', true],
    ['recipeShares', '예전 공유 레시피', true],
];

/**
 * 계정과 개인정보 화면입니다.
 * 멤버십 등급 안내, 저장된 개인 데이터 개수 요약, 개인정보 처리 원칙/고지 문구, 계정 삭제 기능을 제공합니다.
 */
export default function AccountSettingsScreen({ onToggleSidebar, onNavigate, onOpenDocument = onNavigate, webMode = false }) {
    const { user, token, logout, getLoginMethods, addLoginMethod, reauthenticate, hasRecentIdentityConfirmation,
        acquireDeletionCredential, acquireProviderCredential, requestGeneration, isCurrentSession } = useAuth();
    const [loginMethods, setLoginMethods] = useState([]);
    const [loginMethodsStatus, setLoginMethodsStatus] = useState('loading');
    const [action, setAction] = useState(null);
    const [busy, setBusy] = useState(false);
    const inFlight = useRef(false);
    const [actionError, setActionError] = useState('');
    const [current, setCurrent] = useState('');
    const [replacement, setReplacement] = useState('');
    const [confirmation, setConfirmation] = useState('');
    const summarySeq = useRef(0);
    const [summary, setSummary] = useState(null);
    const [loading, setLoading] = useState(Boolean(token));
    const [deleting, setDeleting] = useState(false);
    const deleteRequestInFlight = useRef(false);
    const [deletionError, setDeletionError] = useState('');
    // 탈퇴 본인 확인: 서버가 알려 준 확인 수단(EMAIL=비밀번호, 소셜 제공자)과 비밀번호 입력 칸 상태
    const [deletionMethods, setDeletionMethods] = useState(null);
    const [deletionPassword, setDeletionPassword] = useState('');

    useEffect(() => {
        if (token) {
            fetchSummary();
        }
    }, [token]);

    // 내 데이터 종류별 개수를 불러옵니다. 로그인 만료 오류는 AuthContext가 처리하므로 조용히 넘어갑니다.
    const fetchSummary = async () => {
        if (!token) return;
        const seq = ++summarySeq.current;
        setLoading(true);
        setSummary(null);
        try {
            const response = await axios.get(`${config.API_BASE_URL}/users/me/data-summary`, {
                _salusAuthGeneration: requestGeneration,
                headers: { Authorization: `Bearer ${token}` }
            });
            if (seq === summarySeq.current && isCurrentSession(requestGeneration)) {
                setSummary(readSummary(response.data, SUMMARY_LABELS));
            }
        } catch (error) {
            if (isAuthError(error)) return;
            logError('데이터 요약 조회 실패:', error);
        } finally {
            if (seq === summarySeq.current) setLoading(false);
        }
    };

    const loadLoginMethods = async () => {
        setLoginMethodsStatus('loading');
        try {
            const methods = await getLoginMethods();
            if (!Array.isArray(methods) || !methods.every(m => typeof m?.provider === 'string')) throw new Error();
            setLoginMethods(methods);
            setLoginMethodsStatus('ready');
        } catch (error) {
            if (!isAuthError(error)) {
                setLoginMethodsStatus('error');
            }
        }
    };

    useEffect(() => {
        if (token) {
            loadLoginMethods();
        }
    }, [token]);

    const resetAction = (next = null) => {
        setAction(next);
        setActionError('');
        setCurrent('');
        setReplacement('');
        setConfirmation('');
    };
    const locked = busy || deleting || !!deletionMethods;
    const proofs = remainingMethods(loginMethods, action?.target, REAUTH_CAPABLE_PROVIDERS);
    const runAction = async (kind, target, method) => {
        const active = () => isCurrentSession(requestGeneration);
        if (!active() || locked || inFlight.current) return;
        if (method === 'EMAIL' && !current) return setActionError('현재 비밀번호를 입력해 주세요.');
        if (kind === 'password') {
            const issue = passwordIssue(replacement, confirmation, user?.email || '');
            if (issue || current === replacement) return setActionError(issue || '현재와 다른 비밀번호를 입력해 주세요.');
        }
        inFlight.current = true;
        setBusy(true);
        setActionError('');
        try {
            if (kind === 'connect') {
                if (method) {
                    const next = await reauthenticate(method.toLowerCase(), requestGeneration, current);
                    if (next != null && isCurrentSession(next)) {
                        resetAction();
                        showMessage('본인 확인 완료', `${PROVIDER_NAMES[target]} 연결하기를 다시 눌러 주세요.`);
                    }
                    return;
                }
                const result = await addLoginMethod(target.toLowerCase(), requestGeneration);
                if (!active()) return;
                if (result.ok) {
                    setLoginMethods(result.methods);
                    resetAction();
                    showMessage('연결 완료', `${PROVIDER_NAMES[target]} 로그인이 연결됐어요.`);
                } else if (result.reauthRequired) resetAction({ kind, target });
                return;
            }
            let path = 'logout-all';
            let body = {};
            if (kind === 'password') {
                path = 'password';
                body = { currentPassword: current, newPassword: replacement };
            } else if (kind === 'disconnect') {
                path = `login-methods/${target}/disconnect`;
                if (method === 'EMAIL') body = { password: current };
                else {
                    const proof = await acquireProviderCredential(method.toLowerCase(), requestGeneration);
                    if (!active()) return;
                    if (!proof) return setActionError('본인 확인을 마치지 못했어요.');
                    body = { ...proof, provider: method };
                }
            } else if (kind !== 'logout') return;
            if (!active()) return;
            const response = await axios.post(`${config.API_BASE_URL}/users/me/${path}`, body,
                { _salusAuthGeneration: requestGeneration });
            if (!active()) return;
            if (response.status !== 204) throw new Error();
            resetAction();
            void logout();
            onNavigate('login', null, { replace: true });
            showMessage('모든 기기에서 로그아웃했어요', '다시 로그인해 주세요.');
        } catch (error) {
            if (active()) setActionError(getErrorMessage(error, '처리 결과를 확인하지 못했어요. 다시 로그인해 확인해 주세요.'));
        } finally {
            setCurrent('');
            setReplacement('');
            setConfirmation('');
            setBusy(false);
            inFlight.current = false;
        }
    };

    const actionButton = (label, handler, key = label) => (
        <TouchableOpacity key={key} accessibilityRole="button" disabled={locked}
            style={[styles.outlineButton, locked && styles.disabledButton]} onPress={handler}>
            <Text style={styles.outlineButtonText}>{label}</Text>
        </TouchableOpacity>
    );
    const passwordField = (label, value, setter, fresh = false) => (
        <TextInput secureTextEntry autoCapitalize="none" autoCorrect={false} editable={!locked}
            autoComplete={fresh ? 'new-password' : 'current-password'} accessibilityLabel={label}
            placeholder={label} placeholderTextColor={colors.textTertiary} value={value}
            style={styles.deletionPasswordInput} onChangeText={text => { setter(text); setActionError(''); }} />
    );

    // 웹에서는 Alert 버튼이 동작하지 않아 askConfirm(웹은 브라우저 확인 창)으로 묻습니다.
    // PLUS 기간이 남아 있으면 탈퇴와 함께 사라지고 환불되지 않는다는 점을 같이 알립니다.
    const confirmDeleteAccount = async () => {
        const plusNotice = user?.grade === 'PLUS'
            ? `\n\nPLUS 이용 기간${user?.plusExpiresAt ? `(${String(user.plusExpiresAt).slice(0, 10)}까지)` : ''}이 남아 있어요. 탈퇴하면 남은 기간도 함께 사라지고 자동으로 환불되지 않아요.`
            : '';
        const confirmed = await askConfirm(
            '계정 삭제',
            `계정과 건강정보, 검진 결과, 식단 기록, 대화 기록, 저장한 레시피가 삭제되며 되돌릴 수 없어요.${plusNotice}\n\n계속할까요?`,
            '삭제'
        );
        if (confirmed && !inFlight.current) await deleteAccount();
    };

    // 서버에서 계정과 개인 데이터를 삭제한 뒤, 앱의 로그인 정보도 지우고 채팅 화면으로 이동합니다.
    // 최근 10분 안에 로그인하지 않았으면 서버가 403 REAUTH_REQUIRED와 확인 수단을 돌려주므로 본인 확인을 받습니다.
    const deleteAccount = async (proof = null) => {
        if (!isCurrentSession(requestGeneration) || deleteRequestInFlight.current) return;
        deleteRequestInFlight.current = true;
        setDeletionError('');
        setDeleting(true);
        try {
            const result = await axios.delete(`${config.API_BASE_URL}/users/me`, {
                _salusAuthGeneration: requestGeneration,
                ...(proof ? { data: proof } : {}),
            });
            if (!isCurrentSession(requestGeneration)) return;
            if (result.status !== 200 || typeof result.data?.message !== 'string') throw new Error();
            setDeletionMethods(null);
            setDeletionPassword('');
            void logout();
            onNavigate('chat', null, { replace: true });
            showMessage('삭제 완료', '계정과 개인 데이터가 삭제되었습니다.');
        } catch (error) {
            if (!isCurrentSession(requestGeneration) || isAuthError(error)) return;
            const data = error?.response?.data;
            if (data?.error === 'REAUTH_REQUIRED') {
                startDeletionReauth(Array.isArray(data.methods) ? data.methods : []);
                return;
            }
            if (data?.error !== 'REAUTH_FAILED') setDeletionMethods(null);
            if (data?.error === 'REAUTH_FAILED' || data?.error === 'PAYMENT_IN_PROGRESS') {
                setDeletionError(getErrorMessage(error, '계정 삭제를 완료하지 못했어요.'));
            } else {
                // 요청 오류 객체에는 본인 확인 정보가 담길 수 있습니다.
                setDeletionError('삭제 결과를 확인하지 못했어요. 잠시 후 다시 시도해 주세요.');
            }
        } finally {
            deleteRequestInFlight.current = false;
            setDeleting(false);
        }
    };

    const startDeletionReauth = methods => {
        const supported = methods.filter(m => m === 'EMAIL' || AVAILABLE_PROVIDERS.includes(m));
        if (supported.length) setDeletionMethods(supported);
        else setDeletionError('이 기기에서 본인 확인이 어려워요. 다시 로그인한 뒤 바로 삭제해 주세요.');
    };

    const deleteWithSocialProof = async provider => {
        if (deleting || inFlight.current || deleteRequestInFlight.current) return;
        inFlight.current = true;
        setDeleting(true);
        setDeletionPassword('');
        setDeletionError('');
        try {
            const confirmed = await askConfirm('본인 확인',
                `보안을 위해 ${PROVIDER_NAMES[provider]}로 다시 로그인하면 바로 삭제돼요.`,
                '확인하고 삭제');
            if (!confirmed || !isCurrentSession(requestGeneration)) return;
            const credential = await acquireDeletionCredential(provider.toLowerCase(), requestGeneration);
            if (!isCurrentSession(requestGeneration)) return;
            if (!credential) return setDeletionError('본인 확인을 마치지 못했어요. 계정 삭제를 요청하지 않았어요.');
            await deleteAccount({ ...credential, provider });
        } catch {
            setDeletionError('본인 확인을 마치지 못했어요.');
        } finally {
            inFlight.current = false;
            setDeleting(false);
        }
    };

    const submitDeletionPassword = async () => {
        if (deleting || inFlight.current || deleteRequestInFlight.current) return;
        if (!deletionPassword) {
            setDeletionError('비밀번호를 입력해 주세요.');
            return;
        }
        setDeletionPassword('');
        await deleteAccount({ password: deletionPassword });
    };

    return (
        <SafeAreaView style={styles.container}>
            {!webMode && <View style={styles.header}>
                <View style={styles.headerLeft}>
                    <TouchableOpacity
                        onPress={onToggleSidebar}
                        style={styles.menuButton}
                        accessibilityRole="button"
                        accessibilityLabel="메뉴 열기"
                        hitSlop={8}
                    >
                        <Ionicons name="menu" size={24} color={colors.action} />
                    </TouchableOpacity>
                    <View>
                        <Text style={styles.headerTitle}>계정과 개인정보</Text>
                        <Text style={styles.headerSubtitle}>{user?.email || user?.name || '개인 데이터 관리'}</Text>
                    </View>
                </View>
            </View>}

            <ScrollView style={styles.content} contentContainerStyle={[personalPage.content, styles.contentContainer]}>
                <View>
                    <Text accessibilityRole="header" aria-level={1} style={personalPage.title}>계정과 개인정보</Text>
                    <Text style={personalPage.description}>로그인 수단, 멤버십, 저장된 데이터를 관리해요.</Text>
                </View>

                <View style={[personalPage.section, styles.nicknameRow]}>
                    <View style={styles.rowCopy}>
                        <Text accessibilityRole="header" aria-level={2} style={personalPage.sectionTitle}>프로필</Text>
                        <Text style={styles.nicknameValue}>{user?.nickname || '닉네임을 아직 정하지 않았어요'}</Text>
                    </View>
                    <TouchableOpacity
                        style={styles.outlineButton}
                        onPress={() => onNavigate('nickname')}
                        accessibilityRole="button"
                        accessibilityLabel={user?.nickname ? '닉네임 바꾸기' : '닉네임 정하기'}
                    >
                        <Text style={styles.outlineButtonText}>{user?.nickname ? '닉네임 바꾸기' : '닉네임 정하기'}</Text>
                    </TouchableOpacity>
                </View>

                <FocusKeeper style={[personalPage.section, styles.section]}>
                    <Text accessibilityRole="header" aria-level={2} style={personalPage.sectionTitle}>로그인 수단</Text>
                    {loginMethodsStatus === 'loading' && (
                        <Text accessibilityLiveRegion="polite" style={styles.paragraph}>로그인 수단을 불러오는 중이에요.</Text>
                    )}
                    {loginMethodsStatus === 'error' && (
                        <View>
                            <Text accessibilityLiveRegion="polite" style={styles.paragraph}>로그인 수단을 불러오지 못했어요.</Text>
                            <TouchableOpacity accessibilityRole="button" onPress={loadLoginMethods} style={styles.outlineButton}>
                                <Text style={styles.outlineButtonText}>로그인 수단 다시 불러오기</Text>
                            </TouchableOpacity>
                        </View>
                    )}
                    {!action && loginMethodsStatus === 'ready' && Array.from(new Set([
                        ...loginMethods.map(m => m.provider), ...AVAILABLE_PROVIDERS,
                    ])).map(provider => {
                        const linked = loginMethods.some(m => m.provider === provider);
                        const removable = provider !== 'EMAIL' && remainingMethods(loginMethods, provider, REAUTH_CAPABLE_PROVIDERS).length > 0;
                        return (
                            <View key={provider} style={styles.loginMethodRow}>
                                <Text style={styles.loginMethodName}>{PROVIDER_NAMES[provider] || provider}{linked ? ' · 연결됨' : ''}</Text>
                                {provider === 'EMAIL'
                                    ? actionButton('비밀번호 변경', () => resetAction({ kind: 'password' }))
                                    : linked
                                        ? removable && actionButton('연결 해제', () => resetAction({ kind: 'disconnect', target: provider }))
                                        : actionButton('연결하기', () => hasRecentIdentityConfirmation()
                                            ? runAction('connect', provider)
                                            : resetAction({ kind: 'connect', target: provider }))}
                            </View>
                        );
                    })}
                    {!action && <>
                        <Text style={styles.loginMethodHint}>다른 로그인 수단으로 본인 확인이 가능할 때만 소셜 연결을 해제할 수 있어요.</Text>
                        {actionButton('모든 기기 로그아웃', () => resetAction({ kind: 'logout' }))}
                    </>}
                    {action && <View dataSet={FOCUS_PANEL} style={styles.deletionReauth}>
                        {action.kind === 'password' ? <>
                            <Text style={styles.paragraph}>비밀번호를 변경하면 모든 기기에서 로그아웃돼요.</Text>
                            {passwordField('현재 비밀번호', current, setCurrent)}
                            {passwordField('새 비밀번호 (8자 이상)', replacement, setReplacement, true)}
                            {passwordField('새 비밀번호 확인', confirmation, setConfirmation, true)}
                            {actionButton('변경하고 로그아웃', () => runAction('password', null, 'EMAIL'))}
                        </> : action.kind === 'logout' ? <>
                            <Text style={styles.paragraph}>지금 사용하는 기기를 포함해 모든 기기에서 로그아웃할까요?</Text>
                            {actionButton('로그아웃 확인', () => runAction('logout'))}
                        </> : <>
                            <Text style={styles.paragraph}>{action.kind === 'connect'
                                ? `${PROVIDER_NAMES[action.target]} 연결 전에 본인을 확인해 주세요.`
                                : `${PROVIDER_NAMES[action.target]}의 Salus 로그인 연결을 해제하면 모든 기기에서 로그아웃돼요. 제공자 앱의 권한은 별도로 관리해 주세요.`}</Text>
                            {!proofs.length && <Text style={styles.paragraph}>현재 기기에서 다시 로그인한 뒤 시도해 주세요.</Text>}
                            {proofs.includes('EMAIL') && passwordField('현재 비밀번호', current, setCurrent)}
                            {proofs.map(method => actionButton(
                                `${method === 'EMAIL' ? '비밀번호' : PROVIDER_NAMES[method]}로 확인${action.kind === 'disconnect' ? '하고 연결 해제' : ''}`,
                                () => runAction(action.kind, action.target, method), method))}
                        </>}
                        {actionButton('취소', () => resetAction())}
                    </View>}
                    {busy && <ActivityIndicator color={colors.action} />}
                    {!!actionError && <Text accessibilityRole="alert" style={styles.paragraph}>{actionError}</Text>}
                </FocusKeeper>

                <View style={[personalPage.section, styles.section]}>
                    <View style={styles.membershipRow}>
                        <Text accessibilityRole="header" aria-level={2} style={personalPage.sectionTitle}>멤버십</Text>
                        <Text style={styles.membershipGrade}>{user?.grade === 'PLUS' ? 'SALUS PLUS' : 'SALUS BASIC'}</Text>
                    </View>
                    {user?.grade === 'PLUS' ? (
                        <Text style={styles.paragraph}>
                            처음 보는 요리를 횟수 제한 없이 찾을 수 있어요.
                            {user?.plusExpiresAt ? ` 이용 기간은 ${String(user.plusExpiresAt).slice(0, 10)}까지예요.` : ''}
                        </Text>
                    ) : (
                        <>
                            <Text style={styles.paragraph}>
                                PLUS를 이용하면 처음 보는 요리를 하루 횟수 제한 없이 찾을 수 있어요.
                            </Text>
                            <TouchableOpacity
                                style={[styles.outlineButton, styles.upgradeButton]}
                                onPress={() => onNavigate('upgrade')}
                                accessibilityRole="button"
                            >
                                <Text style={styles.outlineButtonText}>PLUS 이용권 보기</Text>
                            </TouchableOpacity>
                        </>
                    )}
                    {user?.grade === 'PLUS' && <TouchableOpacity accessibilityRole="button" style={styles.outlineButton} onPress={() => onNavigate('upgrade')}>
                        <Text style={styles.outlineButtonText}>이용권·구독 관리</Text>
                    </TouchableOpacity>}
                </View>

                <PaymentHistory />

                {isThemeSelectable() && <ThemeSelector />}

                <View style={[personalPage.section, styles.section]}>
                    <Text accessibilityRole="header" aria-level={2} style={personalPage.sectionTitle}>저장된 내 데이터</Text>
                    {summary && <Text style={styles.loginMethodHint}>화살표를 눌러 건강정보를 수정하거나 검진·식사·레시피·대화방을 개별 삭제할 수 있어요.</Text>}
                    {loading ? (
                        <View style={styles.loadingRow}>
                            <ActivityIndicator color={colors.action} />
                            <Text style={styles.loadingText}>데이터 요약을 불러오는 중...</Text>
                        </View>
                    ) : summary ? (
                        <View style={styles.summaryList}>
                            {SUMMARY_LABELS.filter(([key, , hideWhenZero]) => !hideWhenZero || summary[key] > 0)
                                .map(([key, label, , screen]) => screen ? (
                                    <TouchableOpacity key={key} accessibilityRole="button"
                                        accessibilityLabel={label + ' ' + summary[key] + '건 관리'}
                                        style={[styles.summaryItem, { minHeight: 44 }]} onPress={() => onNavigate(screen)}>
                                        <Text style={styles.summaryLabel}>{label}</Text>
                                        <Text style={styles.summaryValue}>{summary[key]}</Text>
                                        <Ionicons name="chevron-forward" size={15} color={colors.action} />
                                    </TouchableOpacity>
                                ) : (
                                    <View key={key} style={styles.summaryItem}>
                                        <Text style={styles.summaryLabel}>{label}</Text>
                                        <Text style={styles.summaryValue}>{summary[key]}</Text>
                                    </View>
                                ))}
                        </View>
                    ) : (
                        <View>
                            <Text style={styles.paragraph}>저장된 데이터 요약을 불러오지 못했어요.</Text>
                            <TouchableOpacity accessibilityRole="button" onPress={fetchSummary} style={styles.outlineButton}>
                                <Text style={styles.outlineButtonText}>데이터 요약 다시 불러오기</Text>
                            </TouchableOpacity>
                        </View>
                    )}
                </View>

                <CookingMemories />

                <PrivacyControls onOpenDocument={onOpenDocument} />

                <FocusKeeper style={[personalPage.section, styles.section]}>
                    <Text accessibilityRole="header" aria-level={2} style={personalPage.sectionTitle}>회원탈퇴</Text>
                    <Text style={styles.paragraph}>계정과 개인 데이터를 삭제하면 되돌릴 수 없어요. 결제 기록은 계정과 연결을 끊고 보관해요.</Text>
                    <Text style={styles.loginMethodHint}>공유 댓글은 내용만 지워요. 백업은 14일이 지난 뒤 다음 백업 때 지워요.</Text>
                    {!deletionMethods && <TouchableOpacity
                        style={[styles.deleteButton, (locked || action) && styles.disabledButton]}
                        onPress={confirmDeleteAccount}
                        disabled={locked || !!action}
                        accessibilityRole="button"
                    >
                        <Ionicons name="person-remove-outline" size={18} color={colors.error} />
                        <Text style={styles.deleteButtonText}>{deleting ? '삭제 중...' : '계정 및 개인 데이터 삭제'}</Text>
                    </TouchableOpacity>}
                    {!!deletionError && <Text accessibilityRole="alert" style={styles.paragraph}>{deletionError}</Text>}
                    {deletionMethods && (
                        <View dataSet={FOCUS_PANEL} style={styles.deletionReauth}>
                            <Text style={styles.paragraph}>본인 확인을 마치면 계정이 바로 삭제돼요.</Text>
                            {deletionMethods.includes('EMAIL') && <>
                                <TextInput style={styles.deletionPasswordInput} value={deletionPassword}
                                    onChangeText={value => { setDeletionPassword(value); setDeletionError(''); }}
                                    editable={!deleting} placeholder="비밀번호" placeholderTextColor={colors.textTertiary}
                                    secureTextEntry autoCapitalize="none" autoComplete="current-password"
                                    textContentType="password" accessibilityLabel="탈퇴 확인 비밀번호" />
                                <TouchableOpacity style={[styles.deleteButton, deleting && styles.disabledButton]}
                                    onPress={submitDeletionPassword} disabled={deleting} accessibilityRole="button">
                                    <Text style={styles.deleteButtonText}>비밀번호 확인하고 삭제</Text>
                                </TouchableOpacity>
                            </>}
                            <View style={styles.deletionReauthActions}>
                                <TouchableOpacity
                                    style={styles.deletionCancelButton}
                                    onPress={() => { setDeletionMethods(null); setDeletionPassword(''); setDeletionError(''); }}
                                    disabled={deleting}
                                    accessibilityRole="button"
                                >
                                    <Text style={styles.deletionCancelText}>취소</Text>
                                </TouchableOpacity>
                            </View>
                            {deletionMethods.filter(method => AVAILABLE_PROVIDERS.includes(method)).map((provider) => (
                                <TouchableOpacity
                                    key={provider}
                                    style={styles.policyLink}
                                    onPress={() => deleteWithSocialProof(provider)}
                                    disabled={deleting}
                                    accessibilityRole="button"
                                >
                                    <Text style={styles.policyLinkText}>{PROVIDER_NAMES[provider]}로 확인하고 삭제</Text>
                                </TouchableOpacity>
                            ))}
                        </View>
                    )}
                </FocusKeeper>
            </ScrollView>
        </SafeAreaView>
    );
}

// 계정 설정의 로그인 수단 목록. Apple은 기능 스위치가 켜진 iOS에서만 보여 줍니다.
const PROVIDER_NAMES = { EMAIL: '이메일', GOOGLE: '구글', KAKAO: '카카오', NAVER: '네이버', APPLE: 'Apple' };
const AVAILABLE_PROVIDERS = ['KAKAO', 'NAVER', 'GOOGLE', ...(config.APPLE_LOGIN_ENABLED && Platform.OS === 'ios' ? ['APPLE'] : [])];
// 서버가 이번 요청에서 계정을 확인할 수 있는 수단(재인증에 쓸 수 있음).
// 구글은 앱에서만 서버 nonce가 담긴 ID token을 받을 수 있고, 카카오는 서버 콜백 후 앱 주소로 돌아와야 해서 둘 다 웹에서는 제외합니다.
const REAUTH_CAPABLE_PROVIDERS = [
    'NAVER',
    ...(Platform.OS !== 'web' ? ['GOOGLE', 'KAKAO'] : []),
    ...(config.APPLE_LOGIN_ENABLED && Platform.OS === 'ios' ? ['APPLE'] : []),
];

// 웹(react-native-web)의 Alert는 버튼을 지원하지 않아 브라우저 대화상자를 씁니다.
function showMessage(title, message) {
    if (Platform.OS === 'web') {
        window.alert(`${title}\n\n${message}`);
    } else {
        Alert.alert(title, message);
    }
}

function askConfirm(title, message, confirmText) {
    if (Platform.OS === 'web') {
        return Promise.resolve(window.confirm(`${title}\n\n${message}`));
    }
    return new Promise((resolve) => {
        Alert.alert(title, message, [
            { text: '취소', style: 'cancel', onPress: () => resolve(false) },
            { text: confirmText, onPress: () => resolve(true) },
        ], { cancelable: true, onDismiss: () => resolve(false) });
    });
}

// 화면 테마 선택(웹 전용). 선택은 이 브라우저에만 저장되고, "시스템 설정"이면 기기의 다크모드 설정을 따릅니다.
const THEME_OPTIONS = [
    { value: 'system', label: '시스템 설정', icon: 'phone-portrait-outline' },
    { value: 'light', label: '라이트', icon: 'sunny-outline' },
    { value: 'dark', label: '다크', icon: 'moon-outline' },
];

function ThemeSelector() {
    const [preference, setPreference] = useState(getThemePreference);
    useEffect(() => subscribeThemePreference(setPreference), []);

    return (
        <View style={[personalPage.section, styles.section]}>
            <Text accessibilityRole="header" aria-level={2} style={personalPage.sectionTitle}>화면 테마</Text>
            <View style={styles.themeOptions} accessibilityRole="radiogroup">
                {THEME_OPTIONS.map(option => {
                    const selected = preference === option.value;
                    return (
                        <TouchableOpacity
                            key={option.value}
                            style={[styles.themeOption, selected && styles.themeOptionSelected]}
                            onPress={() => setThemePreference(option.value)}
                            accessibilityRole="radio"
                            accessibilityState={{ checked: selected }}
                            aria-checked={selected}
                        >
                            <Ionicons name={option.icon} size={16} color={selected ? colors.primary : colors.textTertiary} />
                            <Text style={[styles.themeOptionText, selected && styles.themeOptionTextSelected]}>{option.label}</Text>
                        </TouchableOpacity>
                    );
                })}
            </View>
            <Text style={styles.loginMethodHint}>이 브라우저에만 저장돼요. 시스템 설정을 고르면 기기의 다크모드 설정을 따라요.</Text>
        </View>
    );
}

const styles = StyleSheet.create({
    container: { flex: 1, backgroundColor: colors.background },
    header: { flexDirection: 'row', paddingHorizontal: spacing.lg, paddingVertical: spacing.md, paddingTop: Platform.OS === 'android' ? 40 : spacing.md, borderBottomWidth: 1, borderBottomColor: colors.border },
    headerLeft: { flexDirection: 'row', alignItems: 'center', flex: 1 },
    headerTitle: { ...typography.h3, color: colors.text },
    headerSubtitle: { ...typography.bodySmall, color: colors.textSecondary },
    menuButton: { width: 44, height: 44, alignItems: 'center', justifyContent: 'center', marginRight: spacing.sm },
    content: { flex: 1 },
    contentContainer: { gap: spacing.md },
    section: { gap: spacing.sm },
    nicknameRow: { flexDirection: 'row', alignItems: 'center', flexWrap: 'wrap', gap: spacing.md },
    rowCopy: { flex: 1, minWidth: 116 },
    nicknameValue: { ...typography.body, color: colors.textSecondary, marginTop: 4 },
    outlineButton: { minHeight: 44, justifyContent: 'center', paddingHorizontal: spacing.md, borderRadius: 8, borderWidth: 1, borderColor: colors.border },
    outlineButtonText: { ...typography.label, color: colors.action },
    loginMethodRow: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: spacing.sm, minHeight: 52, borderBottomWidth: 1, borderBottomColor: colors.divider },
    loginMethodName: { ...typography.body, color: colors.text },
    loginMethodLinked: { ...typography.label, color: colors.action },
    loginMethodHint: { ...typography.bodySmall, color: colors.textSecondary },
    membershipRow: { flexDirection: 'row', alignItems: 'center', flexWrap: 'wrap', gap: spacing.sm },
    membershipGrade: { ...typography.caption, color: colors.action, backgroundColor: colors.primaryLight, borderRadius: 6, paddingHorizontal: 8, paddingVertical: 4 },
    upgradeButton: { alignSelf: 'flex-start' },
    themeOptions: { flexDirection: 'row', flexWrap: 'wrap', gap: spacing.xs },
    themeOption: { flexGrow: 1, flexBasis: 92, flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 4, minHeight: 44, borderRadius: 8, borderWidth: 1, borderColor: colors.border, paddingHorizontal: 4 },
    themeOptionSelected: { borderColor: colors.primary, backgroundColor: colors.primaryLight },
    themeOptionText: { ...typography.bodySmall, color: colors.textSecondary },
    themeOptionTextSelected: { color: colors.primary, fontWeight: '600' },
    loadingRow: { flexDirection: 'row', alignItems: 'center', gap: spacing.xs },
    loadingText: { ...typography.body, color: colors.textSecondary },
    summaryList: { flexDirection: 'row', flexWrap: 'wrap', justifyContent: 'space-between' },
    summaryItem: { width: '48%', flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: spacing.xs, paddingVertical: spacing.xs, borderBottomWidth: 1, borderBottomColor: colors.divider },
    summaryLabel: { ...typography.bodySmall, flex: 1, color: colors.textSecondary },
    summaryValue: { ...typography.label, color: colors.text },
    policyLink: { minHeight: 44, flexDirection: 'row', alignItems: 'center', gap: 6, alignSelf: 'flex-start' },
    policyLinkText: { ...typography.label, color: colors.action },
    paragraph: { ...typography.body, color: colors.textSecondary },
    deleteButton: { minHeight: 44, flexDirection: 'row', alignItems: 'center', justifyContent: 'center', alignSelf: 'flex-start', gap: 8, paddingHorizontal: spacing.md, borderRadius: 8, borderWidth: 1, borderColor: colors.error },
    deleteButtonText: { ...typography.label, color: colors.error },
    disabledButton: { opacity: 0.7 },
    deletionReauth: { gap: spacing.sm },
    deletionPasswordInput: { minHeight: 44, borderWidth: 1, borderColor: colors.border, borderRadius: 8, paddingHorizontal: spacing.sm, ...typography.body, color: colors.text, backgroundColor: colors.surface },
    deletionReauthActions: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
    deletionReauthButton: { alignSelf: 'stretch' },
    deletionCancelButton: { minHeight: 44, paddingHorizontal: 16, justifyContent: 'center', borderRadius: 8, borderWidth: 1, borderColor: colors.border },
    deletionCancelText: { ...typography.label, color: colors.textSecondary },
});
