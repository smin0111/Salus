import React, { useEffect, useState } from 'react';
import { ActivityIndicator, Platform, ScrollView, StyleSheet, Text, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import axios from 'axios';
import config from '../config';
import { useAuth } from '../context/AuthContext';
import { Button } from '../components/common';
import { isAuthError } from '../utils/apiError';
import { colors } from '../theme/colors';

export default function PaymentResultScreen({ onNavigate }) {
    const { token, refreshUser, loading: authLoading } = useAuth();
    const [paymentId] = useState(() => Platform.OS === 'web'
        ? new URLSearchParams(window.location.search).get('paymentId')
        : null);
    const [result, setResult] = useState({ state: 'checking' });
    const [attempt, setAttempt] = useState(0);

    useEffect(() => {
        if (authLoading) return;
        if (!paymentId) {
            setResult({ state: 'missing' });
            return;
        }
        if (!token) {
            setResult({ state: 'signed-out' });
            return;
        }

        // 리디렉션의 code/message와 무관하게 실제 주문 상태를 서버가 확인합니다.
        // 재시도에서는 결제창을 열거나 주문을 새로 만들지 않습니다.
        const controller = new AbortController();
        setResult({ state: 'checking' });
        axios.post(`${config.API_BASE_URL}/payments/verify`, { paymentId }, {
            headers: { Authorization: `Bearer ${token}` },
            signal: controller.signal,
        }).then(({ data }) => {
            if (controller.signal.aborted) return;
            if (data?.success && data.plus?.plusActive) {
                setResult({ state: 'success', expiresAt: data.plus.plusExpiresAt });
                refreshUser();
            } else {
                setResult({ state: 'unconfirmed' });
            }
        }).catch(error => {
            if (controller.signal.aborted) return;
            if (isAuthError(error)) setResult({ state: 'signed-out' });
            else if (error.response?.status === 404) setResult({ state: 'not-found' });
            else setResult({ state: 'unconfirmed' });
        });
        return () => controller.abort();
    }, [authLoading, token, paymentId, attempt]);

    const copy = {
        checking: ['결제 확인 중', '서버에서 이 주문의 결제 내역을 확인하고 있어요.'],
        missing: ['결제 번호가 없어요', 'PLUS 이용권 화면에서 이용 상태를 확인할 수 있어요.'],
        'signed-out': ['로그인이 필요해요', '결제한 계정으로 로그인한 뒤 PLUS 이용 상태를 확인해 주세요.'],
        'not-found': ['이 계정에서 주문을 찾지 못했어요', '결제한 계정과 주문 번호를 확인해 주세요.'],
        unconfirmed: ['결제 결과를 아직 확인하지 못했어요', '잠시 후 다시 확인해 주세요. 결제창은 다시 열리지 않아요.'],
        success: ['PLUS 이용권이 적용됐어요', '새로운 요리 웹 검색을 횟수 제한 없이 이용할 수 있어요.'],
    };
    const [title, description] = copy[result.state];

    return (
        <ScrollView contentContainerStyle={styles.container}>
            <View style={styles.card}>
                {result.state === 'checking' && <ActivityIndicator size="large" color={colors.primary} />}
                {result.state === 'success' && <Ionicons name="checkmark-circle-outline" size={44} color={colors.success} />}
                <View accessibilityLiveRegion="polite" style={styles.status}>
                    <Text accessibilityRole="header" aria-level={1} style={styles.title}>{title}</Text>
                    <Text style={styles.subtitle}>{description}</Text>
                    {result.expiresAt && <Text style={styles.subtitle}>이용 종료일 {result.expiresAt.slice(0, 10)}</Text>}
                </View>
                {result.state === 'unconfirmed' && <Button label="결제 다시 확인" onPress={() => {
                    setResult({ state: 'checking' });
                    setAttempt(count => count + 1);
                }} />}
                {result.state === 'signed-out' && <Button label="로그인" onPress={() => onNavigate?.('login', { returnTo: 'payment-result', paymentId })} />}
                {result.state === 'missing' && (
                    <Button label="PLUS 이용 상태 보기" onPress={() => onNavigate?.('upgrade')} />
                )}
                {result.state !== 'checking' && <Button label="채팅으로 돌아가기" variant="ghost" onPress={() => onNavigate?.('chat')} />}
            </View>
        </ScrollView>
    );
}

const styles = StyleSheet.create({
    container: {
        flexGrow: 1,
        backgroundColor: colors.background,
        justifyContent: 'center',
        alignItems: 'center',
        padding: 20,
    },
    card: {
        backgroundColor: colors.surface,
        borderRadius: 12,
        padding: 24,
        alignItems: 'stretch',
        maxWidth: 440,
        width: '100%',
        borderWidth: 1,
        borderColor: colors.border,
        gap: 14,
    },
    status: { gap: 8 },
    title: { fontSize: 24, fontWeight: '700', color: colors.text, textAlign: 'center' },
    subtitle: { fontSize: 15, color: colors.textSecondary, textAlign: 'center', lineHeight: 22 },
});
