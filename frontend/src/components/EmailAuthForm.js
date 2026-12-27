import React, { useEffect, useRef, useState } from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import { emailKey, secondsLeft, passwordIssue } from '../features/account/access';
import { colors } from '../theme/colors';
import { useAuth } from '../context/AuthContext';
import { getApiErrorMessage } from '../utils/apiError';
import { Button, Input } from './common';

/*
 * 살루스 자체 이메일 로그인·가입·비밀번호 찾기 폼입니다(로그인 화면 안).
 * - 가입: 이메일로 받은 6자리 코드를 확인해야 가입됩니다. 이미 가입된 이메일이어도 화면은 같은 "보냈어요"이고,
 *   메일로만 안내합니다(서버가 가입 여부를 드러내지 않음).
 * - 비밀번호를 재설정하면 세션 버전이 올라가 기존 로그인 및 갱신 토큰으로 인증할 수 없습니다.
 * - 오류 문구는 서버가 보낸 것을 그대로 보여 줍니다.
 */

export default function EmailAuthForm({ disabled = false, onBusy }) {
    const { requestEmailCode, emailSignup, emailLogin, resetPassword } = useAuth();
    const [mode, setMode] = useState('login'); // 'login' | 'signup' | 'reset'
    const [codeSent, setCodeSent] = useState(false);
    const [email, setEmail] = useState('');
    const [password, setPassword] = useState('');
    const [passwordConfirm, setPasswordConfirm] = useState('');
    const [code, setCode] = useState('');
    const [name, setName] = useState('');
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    const [notice, setNotice] = useState('');

    const sending = useRef(false);
    const deadlines = useRef(new Map());
    const [now, setNow] = useState(Date.now);
    const deadline = deadlines.current.get(emailKey(email));
    const wait = secondsLeft(deadline?.resend, now);
    const expires = secondsLeft(deadline?.expires, now);
    useEffect(() => {
        if (!deadline || (!wait && !expires)) return;
        const timer = setInterval(() => setNow(Date.now()), 1000);
        return () => clearInterval(timer);
    }, [deadline, !!wait, !!expires]);

    const switchMode = (next) => {
        setNow(Date.now());
        setMode(next);
        setCodeSent(false);
        setPassword('');
        setPasswordConfirm('');
        setCode('');
        setError('');
        setNotice('');
    };

    const run = async (action) => {
        if (sending.current || busy || disabled) return;
        sending.current = true;
        onBusy?.(true);
        setBusy(true);
        setError('');
        try {
            await action();
        } catch (e) {
            setError(getApiErrorMessage(e, '잠시 후 다시 시도해 주세요.', { networkMessage: '서버에 연결하지 못했어요. 잠시 후 다시 시도해 주세요.' }));
        } finally {
            sending.current = false;
            onBusy?.(false);
            setBusy(false);
        }
    };

    const checkNewPassword = () => {
        const issue = !secondsLeft(deadline?.expires, Date.now()) ? '인증 시간이 지났어요. 새 코드를 받아 주세요.'
            : !/^[0-9]{6}$/.test(code) ? '인증 코드 6자리를 입력해 주세요.'
            : passwordIssue(password, passwordConfirm, email);
        if (issue) setError(issue);
        return !issue;
    };

    const sendCode = (purpose) => run(async () => {
        if (!email.trim()) {
            setError('이메일을 입력해 주세요.');
            return;
        }
        if (secondsLeft(deadline?.resend, Date.now())) return;
        const started = Date.now();
        const response = await requestEmailCode(email.trim(), purpose);
        if (response?.status !== 202 || typeof response.data?.message !== 'string') {
            setError('메일 요청 결과를 확인하지 못했어요. 잠시 후 다시 시도해 주세요.');
            return;
        }
        deadlines.current.set(emailKey(email), { mode, resend: started + 60000, expires: started + 600000 });
        setNow(Date.now());
        setCode('');
        setCodeSent(true);
        setNotice(response?.data?.message || '메일을 보냈어요. 받은 편지함과 스팸함을 확인해 주세요.');
    });

    const submitLogin = () => run(async () => {
        if (!email.trim() || !password) {
            setError('이메일과 비밀번호를 입력해 주세요.');
            return;
        }
        await emailLogin(email.trim(), password);
    });

    const submitSignup = () => run(async () => {
        if (!checkNewPassword()) return;
        await emailSignup({ email: email.trim(), code: code.trim(), password, name: name.trim() });
    });

    const submitReset = () => run(async () => {
        if (!checkNewPassword()) return;
        const response = await resetPassword({ email: email.trim(), code: code.trim(), newPassword: password });
        if (response?.status !== 204) {
            setError('변경 결과를 확인하지 못했어요. 다시 로그인해 확인해 주세요.');
            return;
        }
        deadlines.current.set(emailKey(email), { resend: deadline?.resend });
        switchMode('login');
        setNotice('비밀번호를 바꿨어요. 모든 기기에서 새 비밀번호로 다시 로그인해 주세요.');
    });

    // 입력칸에서 엔터(완료)를 누르면 지금 보이는 주 버튼과 같은 일을 합니다.
    const submit = () => {
        if (mode === 'login') return submitLogin();
        if (!codeSent) return sendCode(mode === 'signup' ? 'SIGNUP' : 'PASSWORD_RESET');
        return mode === 'signup' ? submitSignup() : submitReset();
    };

    const emailInput = (
        <Input
            label="이메일"
            value={email}
            onChangeText={value => { setEmail(value); setNow(Date.now()); }}
            autoCapitalize="none"
            autoCorrect={false}
            keyboardType="email-address"
            autoComplete="email"
            textContentType="emailAddress"
            maxLength={254}
            onSubmitEditing={submit}
            editable={!busy && !disabled && (!codeSent || mode === 'login')}
        />
    );
    const newPasswordInputs = (
        <>
            <Input label={mode === 'reset' ? '새 비밀번호' : '비밀번호'} value={password} onChangeText={setPassword} editable={!busy && !disabled} secureTextEntry
                autoComplete="new-password" textContentType="newPassword" help="8자 이상, 서로 다른 문자 4개 이상으로 이메일과 다르게 정해 주세요." maxLength={72} onSubmitEditing={submit} />
            <Input label="비밀번호 확인" value={passwordConfirm} onChangeText={setPasswordConfirm} editable={!busy && !disabled} secureTextEntry
                autoComplete="new-password" textContentType="newPassword" maxLength={72} onSubmitEditing={submit} />
        </>
    );
    const codeInput = (
        <Input label="인증 코드" value={code} onChangeText={value => setCode(value.replace(/[^0-9]/g, ''))}
            keyboardType="number-pad" autoComplete="one-time-code" textContentType="oneTimeCode" maxLength={6}
            editable={!busy && !disabled}
            onSubmitEditing={submit}
            help={expires ? `최근 메일의 6자리 숫자 · 남은 시간 ${Math.floor(expires / 60)}:${String(expires % 60).padStart(2, '0')}`
                : '인증 시간이 지났어요. 새 코드를 받아 주세요.'} />
    );

    return (
        <View style={styles.container} accessibilityLabel="이메일 로그인">
            {mode === 'login' && <>
                {emailInput}
                <Input label="비밀번호" value={password} onChangeText={setPassword} editable={!busy && !disabled} secureTextEntry autoComplete="current-password"
                    textContentType="password" maxLength={72} onSubmitEditing={submit} />
                <Button label="이메일로 로그인" onPress={submitLogin} loading={busy} disabled={disabled} />
                <View style={styles.links}>
                    <Link disabled={busy || disabled} label="이메일로 가입하기" onPress={() => switchMode('signup')} />
                    <Link disabled={busy || disabled} label="비밀번호 찾기" onPress={() => switchMode('reset')} />
                </View>
            </>}

            {mode !== 'login' && <>
                <Text style={styles.title} accessibilityRole="header">{mode === 'signup' ? '이메일로 가입하기' : '비밀번호 찾기'}</Text>
                {emailInput}
                {!codeSent && deadline?.mode === mode && expires > 0 && (
                    <Link disabled={busy || disabled} label="이미 받은 코드 입력" onPress={() => setCodeSent(true)} />
                )}
                {!codeSent ? (
                    <Button label={wait ? `${wait}초 후 코드 요청 가능` : '인증 코드 받기'} onPress={() => sendCode(mode === 'signup' ? 'SIGNUP' : 'PASSWORD_RESET')}
                        loading={busy} disabled={disabled || wait > 0} />
                ) : <>
                    <Link disabled={busy || disabled} label="이메일 수정" onPress={() => switchMode(mode)} />
                    {codeInput}
                    {mode === 'reset' && <Text style={styles.notice}>비밀번호를 바꾸면 모든 기기에서 다시 로그인해야 해요.</Text>}
                    {newPasswordInputs}
                    {mode === 'signup' && <Input label="이름 (선택)" value={name} onChangeText={setName} editable={!busy && !disabled} maxLength={50} onSubmitEditing={submit}
                        help="공개되지 않아요. 비워 두면 이메일 앞부분을 써요." />}
                    <Button label={mode === 'signup' ? '가입하기' : '비밀번호 바꾸기'} onPress={mode === 'signup' ? submitSignup : submitReset}
                        loading={busy} disabled={disabled || !expires} />
                    <Link disabled={busy || disabled || wait > 0} label={wait ? `${wait}초 후 코드 다시 받기` : '코드 다시 받기'} onPress={() => sendCode(mode === 'signup' ? 'SIGNUP' : 'PASSWORD_RESET')} />
                </>}
                <Link disabled={busy || disabled} label="로그인으로 돌아가기" onPress={() => switchMode('login')} />
            </>}

            {!!notice && <Text style={styles.notice} accessibilityLiveRegion="polite">{notice}</Text>}
            {!!error && <Text style={styles.error} accessibilityRole="alert">{error}</Text>}
        </View>
    );
}

const Link = ({ label, onPress, disabled }) => (
    <Pressable disabled={disabled} onPress={onPress} accessibilityRole="button" style={({ focused }) => [styles.link, focused && styles.linkFocused]}>
        <Text style={[styles.linkText, disabled && { color: colors.textSecondary }]}>{label}</Text>
    </Pressable>
);

const styles = StyleSheet.create({
    container: { gap: 12 },
    title: { fontSize: 18, fontWeight: '600', color: colors.text },
    links: { flexDirection: 'row', justifyContent: 'space-between', flexWrap: 'wrap' },
    link: { minHeight: 44, justifyContent: 'center', alignSelf: 'flex-start' },
    linkFocused: { opacity: 0.7 },
    linkText: { fontSize: 14, color: colors.action, textDecorationLine: 'underline' },
    notice: { fontSize: 13, lineHeight: 20, color: colors.textSecondary },
    error: { fontSize: 13, lineHeight: 20, color: colors.error },
});
