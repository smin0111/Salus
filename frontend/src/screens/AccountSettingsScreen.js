import React, { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, Alert, Platform, SafeAreaView, ScrollView, StyleSheet, Text, TextInput, TouchableOpacity, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import axios from 'axios';
import config from '../config';
import { colors } from '../theme/colors';
import { personalPage } from '../theme/personalPage';
import { spacing, typography } from '../theme/tokens';
import { getThemePreference, isThemeSelectable, setThemePreference, subscribeThemePreference } from '../theme/webTheme';
import { useAuth } from '../context/AuthContext';
import { getApiErrorMessage as getErrorMessage, isAuthError } from '../utils/apiError';
import { logError } from '../utils/logger';

// "저장된 내 데이터" 목록: [서버 응답 필드 이름, 화면에 표시할 이름, 0이면 숨김]
// 서버 응답 예: { healthProfiles: 1, mealLogs: 12, ... } (GET /api/users/me/data-summary)
// 예전 커뮤니티 항목은 화면과 API를 없앴으므로 남은 기록이 있을 때만 보여 줍니다(탈퇴하면 함께 지워짐).
const SUMMARY_LABELS = [
    ['healthProfiles', '건강정보'],
    ['healthCheckups', '건강검진'],
    ['mealLogs', '식단 기록'],
    ['userRecipes', '내 레시피'],
    ['recommendations', '추천 기록'],
    ['activityLogs', '이용 기록'],
    ['chatSessions', '대화방'],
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
export default function AccountSettingsScreen({ onToggleSidebar, onNavigate, webMode = false }) {
    const { user, token, logout, getLoginMethods, addLoginMethod, reauthenticate, hasRecentIdentityConfirmation,
        acquireDeletionCredential, requestGeneration, isCurrentSession } = useAuth();
    const [loginMethods, setLoginMethods] = useState([]);
    const [loginMethodsStatus, setLoginMethodsStatus] = useState('loading');
    const [linkingProvider, setLinkingProvider] = useState(null);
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
        setLoading(true);
        try {
            const response = await axios.get(`${config.API_BASE_URL}/users/me/data-summary`, {
                headers: { Authorization: `Bearer ${token}` }
            });
            setSummary(response.data);
        } catch (error) {
            if (isAuthError(error)) return;
            logError('데이터 요약 조회 실패:', error);
        } finally {
            setLoading(false);
        }
    };

    const loadLoginMethods = async () => {
        setLoginMethodsStatus('loading');
        try {
            setLoginMethods(await getLoginMethods());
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

    // 로그인 수단 추가: 보안을 위해 최근 10분 안에 실제로 로그인했어야 합니다. 필요하면 먼저 재인증을 받습니다.
    const connectLoginMethod = async (provider) => {
        if (linkingProvider || !isCurrentSession(requestGeneration)) return;
        let generation = requestGeneration;
        setLinkingProvider(provider);
        try {
            if (!hasRecentIdentityConfirmation()) {
                const reauthProvider = loginMethods.find((method) => REAUTH_CAPABLE_PROVIDERS.includes(method.provider))?.provider;
                if (!reauthProvider) {
                    showMessage('로그인 수단 추가',
                        '보안을 위해 기존 로그인 수단으로 다시 확인해야 합니다. 현재 연결된 로그인 수단으로는 이 기기에서 재확인을 아직 지원하지 않아 추가할 수 없습니다.');
                    return;
                }
                const confirmed = await askConfirm('다시 로그인',
                    `보안을 위해 먼저 ${PROVIDER_NAMES[reauthProvider]}로 다시 로그인해 주세요.`,
                    `${PROVIDER_NAMES[reauthProvider]}로 다시 로그인`);
                if (!confirmed || !isCurrentSession(generation)) return;
                generation = await reauthenticate(reauthProvider.toLowerCase(), generation);
                if (generation == null) return;
            }
            const result = await addLoginMethod(provider.toLowerCase(), generation);
            if (!isCurrentSession(generation)) return;
            if (result.ok) {
                setLoginMethods(result.methods);
                showMessage('로그인 수단 추가', `${PROVIDER_NAMES[provider]} 로그인이 연결되었습니다.`);
            } else if (result.reauthRequired) {
                showMessage('로그인 수단 추가', '보안을 위해 다시 로그인한 뒤 시도해 주세요.');
            }
        } finally {
            setLinkingProvider(null);
        }
    };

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
        if (confirmed) deleteAccount();
    };

    // 서버에서 계정과 개인 데이터를 삭제한 뒤, 앱의 로그인 정보도 지우고 채팅 화면으로 이동합니다.
    // 최근 10분 안에 로그인하지 않았으면 서버가 403 REAUTH_REQUIRED와 확인 수단을 돌려주므로 본인 확인을 받습니다.
    const deleteAccount = async (proof = null) => {
        if (!isCurrentSession(requestGeneration) || deleteRequestInFlight.current) return;
        deleteRequestInFlight.current = true;
        setDeletionError('');
        setDeleting(true);
        try {
            await axios.delete(`${config.API_BASE_URL}/users/me`, {
                _salusAuthGeneration: requestGeneration,
                ...(proof ? { data: proof } : {}),
            });
            if (!isCurrentSession(requestGeneration)) return;
            setDeletionMethods(null);
            setDeletionPassword('');
            void logout();
            onNavigate('chat', null, { replace: true });
            showMessage('삭제 완료', '계정과 개인 데이터가 삭제되었습니다.');
        } catch (error) {
            if (!isCurrentSession(requestGeneration) || isAuthError(error)) return;
            const data = error?.response?.data;
            if (data?.error === 'REAUTH_REQUIRED') {
                // 이어지는 소셜 재인증이 끝나면 인증 정보를 담은 새 요청을 보냅니다.
                deleteRequestInFlight.current = false;
                await startDeletionReauth(Array.isArray(data.methods) ? data.methods : []);
                return;
            }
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

    // 비밀번호가 있으면 입력 칸을 보여 주고, 없으면 연결된 소셜 로그인으로 다시 확인한 값을 그대로 탈퇴 요청에 담습니다.
    const startDeletionReauth = async (methods) => {
        if (methods.includes('EMAIL')) {
            setDeletionMethods(methods);
            return;
        }
        const provider = methods.find((method) => PROVIDER_NAMES[method]);
        if (!provider) {
            showMessage('계정 삭제', '본인 확인에 쓸 수 있는 로그인 수단이 없어요. 다시 로그인한 뒤 바로 삭제해 주세요.');
            return;
        }
        await deleteWithSocialProof(provider);
    };

    const deleteWithSocialProof = async (provider) => {
        const confirmed = await askConfirm('본인 확인',
            `보안을 위해 ${PROVIDER_NAMES[provider]}로 다시 로그인하면 바로 삭제돼요.`,
            `${PROVIDER_NAMES[provider]}로 확인`);
        if (!confirmed || !isCurrentSession(requestGeneration)) return;
        const credential = await acquireDeletionCredential(provider.toLowerCase(), requestGeneration);
        if (!credential) return;
        await deleteAccount({ provider, ...credential });
    };

    const submitDeletionPassword = async () => {
        if (deleting || deleteRequestInFlight.current) return;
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
                        <Ionicons name="menu" size={24} color={colors.primary} />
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

                <View style={[personalPage.section, styles.section]}>
                    <Text accessibilityRole="header" aria-level={2} style={personalPage.sectionTitle}>로그인 수단</Text>
                    {loginMethodsStatus === 'ready' && loginMethods.some(method => method.provider === 'EMAIL') && (
                        <View style={styles.loginMethodRow}>
                            <Text style={styles.loginMethodName}>이메일</Text>
                            <Text style={styles.loginMethodLinked}>연결됨</Text>
                        </View>
                    )}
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
                    {loginMethodsStatus === 'ready' && AVAILABLE_PROVIDERS.map((provider) => {
                        const linked = loginMethods.some((method) => method.provider === provider);
                        return (
                            <View key={provider} style={styles.loginMethodRow}>
                                <Text style={styles.loginMethodName}>{PROVIDER_NAMES[provider]}</Text>
                                {linked ? (
                                    <Text style={styles.loginMethodLinked}>연결됨</Text>
                                ) : (
                                    <TouchableOpacity
                                        style={[styles.outlineButton, linkingProvider && styles.disabledButton]}
                                        onPress={() => connectLoginMethod(provider)}
                                        disabled={Boolean(linkingProvider)}
                                        accessibilityRole="button"
                                        accessibilityLabel={`${PROVIDER_NAMES[provider]} 로그인 연결`}
                                    >
                                        <Text style={styles.outlineButtonText}>
                                            {linkingProvider === provider ? '연결 중...' : '연결하기'}
                                        </Text>
                                    </TouchableOpacity>
                                )}
                            </View>
                        );
                    })}
                    <Text style={styles.loginMethodHint}>
                        연결한 로그인 수단 중 어느 것으로 로그인해도 같은 계정과 알레르기·식단 기록을 사용합니다.
                    </Text>
                </View>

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

                {isThemeSelectable() && <ThemeSelector />}

                <View style={[personalPage.section, styles.section]}>
                    <Text accessibilityRole="header" aria-level={2} style={personalPage.sectionTitle}>저장된 내 데이터</Text>
                    {loading ? (
                        <View style={styles.loadingRow}>
                            <ActivityIndicator color={colors.primary} />
                            <Text style={styles.loadingText}>데이터 요약을 불러오는 중...</Text>
                        </View>
                    ) : summary ? (
                        <View style={styles.summaryList}>
                            {SUMMARY_LABELS.filter(([key, , hideWhenZero]) => !hideWhenZero || (summary?.[key] ?? 0) > 0).map(([key, label]) => (
                                <View key={key} style={styles.summaryItem}>
                                    <Text style={styles.summaryLabel}>{label}</Text>
                                    <Text style={styles.summaryValue}>{summary?.[key] ?? 0}</Text>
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

                <View style={[personalPage.section, styles.section]}>
                    <Text accessibilityRole="header" aria-level={2} style={personalPage.sectionTitle}>개인정보와 이용 안내</Text>
                    <Text style={styles.paragraph}>
                        건강정보와 검진 수치는 맞춤 식단 추천에 쓰이는 민감정보예요. 추천은 참고용이며 의료 진단이나 치료를 대체하지 않아요.
                    </Text>
                    <TouchableOpacity
                        style={styles.policyLink}
                        onPress={() => onNavigate('privacy')}
                        accessibilityRole="link"
                    >
                        <Ionicons name="document-text-outline" size={16} color={colors.primary} />
                        <Text style={styles.policyLinkText}>개인정보 처리방침 보기</Text>
                        <Ionicons name="chevron-forward" size={14} color={colors.primary} />
                    </TouchableOpacity>
                </View>

                <View style={[personalPage.section, styles.section]}>
                    <Text accessibilityRole="header" aria-level={2} style={personalPage.sectionTitle}>회원탈퇴</Text>
                    <Text style={styles.paragraph}>계정과 개인 데이터를 삭제하면 되돌릴 수 없어요.</Text>
                    <TouchableOpacity
                        style={[styles.deleteButton, deleting && styles.disabledButton]}
                        onPress={confirmDeleteAccount}
                        disabled={deleting}
                        accessibilityRole="button"
                    >
                        <Ionicons name="person-remove-outline" size={18} color={colors.error} />
                        <Text style={styles.deleteButtonText}>{deleting ? '삭제 중...' : '계정 및 개인 데이터 삭제'}</Text>
                    </TouchableOpacity>
                    {!!deletionError && <Text accessibilityRole="alert" style={styles.paragraph}>{deletionError}</Text>}
                    {deletionMethods && (
                        <View style={styles.deletionReauth}>
                            <Text style={styles.paragraph}>보안을 위해 비밀번호를 다시 입력하면 바로 삭제돼요.</Text>
                            <TextInput
                                style={styles.deletionPasswordInput}
                                value={deletionPassword}
                                onChangeText={(value) => {
                                    setDeletionPassword(value);
                                    setDeletionError('');
                                }}
                                editable={!deleting}
                                placeholder="비밀번호"
                                placeholderTextColor={colors.textTertiary}
                                secureTextEntry
                                autoCapitalize="none"
                                autoComplete="current-password"
                                textContentType="password"
                                onSubmitEditing={submitDeletionPassword}
                                accessibilityLabel="탈퇴 확인 비밀번호"
                            />
                            <View style={styles.deletionReauthActions}>
                                <TouchableOpacity
                                    style={[styles.deleteButton, styles.deletionReauthButton, deleting && styles.disabledButton]}
                                    onPress={submitDeletionPassword}
                                    disabled={deleting}
                                    accessibilityRole="button"
                                >
                                    <Text style={styles.deleteButtonText}>확인하고 삭제</Text>
                                </TouchableOpacity>
                                <TouchableOpacity
                                    style={styles.deletionCancelButton}
                                    onPress={() => { setDeletionMethods(null); setDeletionPassword(''); setDeletionError(''); }}
                                    disabled={deleting}
                                    accessibilityRole="button"
                                >
                                    <Text style={styles.deletionCancelText}>취소</Text>
                                </TouchableOpacity>
                            </View>
                            {deletionMethods.filter((method) => PROVIDER_NAMES[method]).map((provider) => (
                                <TouchableOpacity
                                    key={provider}
                                    style={styles.policyLink}
                                    onPress={() => deleteWithSocialProof(provider)}
                                    disabled={deleting}
                                    accessibilityRole="button"
                                >
                                    <Text style={styles.policyLinkText}>{PROVIDER_NAMES[provider]}로 대신 확인</Text>
                                </TouchableOpacity>
                            ))}
                        </View>
                    )}
                </View>
            </ScrollView>
        </SafeAreaView>
    );
}

// 계정 설정의 로그인 수단 목록. Apple은 기능 스위치가 켜진 iOS에서만 보여 줍니다.
const PROVIDER_NAMES = { GOOGLE: '구글', KAKAO: '카카오', NAVER: '네이버', APPLE: 'Apple' };
const AVAILABLE_PROVIDERS = ['KAKAO', 'NAVER', 'GOOGLE', ...(config.APPLE_LOGIN_ENABLED && Platform.OS === 'ios' ? ['APPLE'] : [])];
// 서버가 이번 요청에서 계정을 확인할 수 있는 수단(재인증에 쓸 수 있음).
// 구글은 앱에서만 서버 nonce가 담긴 ID token을 받을 수 있고, 카카오는 서버 콜백 후 앱 주소로 돌아와야 해서 둘 다 웹에서는 제외합니다.
const REAUTH_CAPABLE_PROVIDERS = [
    'NAVER',
    ...(Platform.OS !== 'web' ? ['GOOGLE', 'KAKAO'] : []),
    ...(config.APPLE_LOGIN_ENABLED ? ['APPLE'] : []),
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
    outlineButtonText: { ...typography.label, color: colors.primary },
    loginMethodRow: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: spacing.sm, minHeight: 52, borderBottomWidth: 1, borderBottomColor: colors.divider },
    loginMethodName: { ...typography.body, color: colors.text },
    loginMethodLinked: { ...typography.label, color: colors.primary },
    loginMethodHint: { ...typography.bodySmall, color: colors.textSecondary },
    membershipRow: { flexDirection: 'row', alignItems: 'center', flexWrap: 'wrap', gap: spacing.sm },
    membershipGrade: { ...typography.caption, color: colors.primary, backgroundColor: colors.primaryLight, borderRadius: 6, paddingHorizontal: 8, paddingVertical: 4 },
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
    policyLinkText: { ...typography.label, color: colors.primary },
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
