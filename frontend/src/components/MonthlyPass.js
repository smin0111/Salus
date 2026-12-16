import React, { useEffect, useRef, useState } from 'react';
import { Text, View, Platform } from 'react-native';
import axios from 'axios';
import config from '../config';
import { Button } from './common';
import { useAuth } from '../context/AuthContext';
import { getApiErrorMessage } from '../utils/apiError';

const url = config.API_BASE_URL + '/payments/monthly';

export default function MonthlyPass({ status, setStatus, refresh, sdkReady, plusActive, confirmationPending, onRecheck, result, onResultHandled, styles }) {
    const { token, requestGeneration, isCurrentSession } = useAuth();
    const [setup, setSetup] = useState(null);
    const handling = useRef(false);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState('');
    const options = { _salusAuthGeneration: requestGeneration };
    const run = async action => {
        if (handling.current || !isCurrentSession(requestGeneration)) return;
        handling.current = true;
        setBusy(true);
        setError('');
        try { await action(); }
        catch (e) {
            if (isCurrentSession(requestGeneration)) setError(getApiErrorMessage(e, '구독 상태를 확인할 수 없어요. 다시 시도해 주세요.'));
        }
        finally { handling.current = false; setBusy(false); }
    };
    const activate = async (issueId, billingKey) => {
        if (!isCurrentSession(requestGeneration)) return;
        const response = await axios.post(url + '/activate', { issueId, billingKey }, options);
        if (!isCurrentSession(requestGeneration)) return;
        setStatus(response.data);
        await refresh();
    };

    useEffect(() => {
        if (!result || !token) return;
        if (result.billingKey && !result.code) run(async () => {
            try { await activate(result.issue, result.billingKey); }
            finally { onResultHandled(); }
        });
        else {
            setError('결제수단 등록을 완료하지 않았어요.');
            onResultHandled();
        }
    }, [result, token, requestGeneration]);

    useEffect(() => {
        if (status?.state !== 'PROCESSING' || busy) return;
        const controller = new AbortController();
        let timer;
        const poll = async () => {
            try {
                const response = await axios.get(url, { ...options, signal: controller.signal, timeout: 10000 });
                if (controller.signal.aborted || handling.current || !isCurrentSession(requestGeneration)) return;
                setStatus(response.data);
                if (response.data.state !== 'PROCESSING') {
                    await refresh();
                    return;
                }
            } catch { /* 다음 조회에서 다시 확인합니다. */ }
            if (!controller.signal.aborted && !handling.current && isCurrentSession(requestGeneration)) {
                timer = setTimeout(poll, 5000);
            }
        };
        timer = setTimeout(poll, 5000);
        return () => { controller.abort(); clearTimeout(timer); };
    }, [status?.state, token, requestGeneration, busy]);

    const subscribe = async () => {
        const response = await window.PortOne.requestIssueBillingKey({
            storeId: setup.storeId, channelKey: setup.channelKey, issueId: setup.issueId,
            issueName: 'SALUS PLUS 월 구독', billingKeyMethod: 'EASY_PAY',
            customer: { customerId: setup.issueId },
            redirectUrl: window.location.origin + '/upgrade?monthlyIssue=' + encodeURIComponent(setup.issueId),
        });
        if (!response || !isCurrentSession(requestGeneration)) return;
        if (response.code || !response.billingKey) throw new Error('결제수단 등록을 완료하지 않았어요.');
        await activate(setup.issueId, response.billingKey);
        setSetup(null);
    };
    const cancel = async () => {
        const response = await axios.post(url + '/cancel', null, options);
        if (isCurrentSession(requestGeneration)) setStatus(response.data);
    };
    const prepare = async () => {
        const response = await axios.post(url + '/setup', null, options);
        if (isCurrentSession(requestGeneration)) setSetup(response.data);
    };
    const managing = status?.state === 'ACTIVE' || status?.state === 'PROCESSING';
    const monthlyPrice = Number.isInteger(status?.amount) ? `월 ${status.amount.toLocaleString('ko-KR')}원` : null;
    return <View style={{ gap: 12 }}>
        <Text style={styles.title}>PLUS 월 구독</Text>
        {monthlyPrice && <Text style={styles.priceValue}>{monthlyPrice}</Text>}
        <Text style={styles.benefitDesc}>가입 시 첫 결제 후 매달 가입한 날짜에 자동 결제돼요. 해당 날짜가 없는 달에는 말일에 결제해요. 해지 후에도 결제한 기간까지 이용할 수 있어요.</Text>
        {status?.state === 'ACTIVE' && <Text style={styles.activeText}>다음 결제일 · {status.nextChargeAt?.slice(0, 10)}</Text>}
        {status?.state === 'PROCESSING' && <Text style={styles.benefitDesc}>{status.stopping ? '진행 중인 결제 확인 후 자동 갱신이 종료돼요.' : '결제 결과를 확인하고 있어요.'}</Text>}
        {status?.state === 'CANCELLED' && <Text style={styles.benefitDesc}>자동결제가 해지됐어요.</Text>}
        {status?.state === 'FAILED' && <Text style={styles.benefitDesc}>구독 갱신이 중단됐어요. 계속 이용하려면 다시 신청해 주세요.</Text>}
        {managing && !status.stopping && <Button variant="secondary" label="자동결제 해지" disabled={busy} onPress={() => run(cancel)} />}
        {!managing && plusActive && <Text style={styles.benefitDesc}>현재 이용권이 만료되면 구독할 수 있어요.</Text>}
        {!managing && confirmationPending &&
            <Button variant="secondary" label="이전 결제 다시 확인" disabled={busy} onPress={() => run(onRecheck)} />}
        {!managing && !plusActive && !confirmationPending && monthlyPrice && status?.available && Platform.OS === 'web' &&
            <Button disabled={busy || !sdkReady} label={setup ? `${monthlyPrice} 자동결제에 동의하고 구독하기` : '월 구독 조건 확인'}
                onPress={() => run(setup ? subscribe : prepare)} />}
        {!!error && <Text accessibilityRole="alert" style={styles.noticeText}>{error}</Text>}
    </View>;
}
