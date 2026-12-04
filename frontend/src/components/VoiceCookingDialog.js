import React, { useEffect, useRef, useState } from 'react';
import { Modal, ScrollView, StyleSheet, Text, View } from 'react-native';
import axios from 'axios';
import * as Crypto from 'expo-crypto';
import config from '../config';
import { useAuth } from '../context/AuthContext';
import { Button } from './common';
import { colors } from '../theme/colors';
import { getApiErrorMessage } from '../utils/apiError';
import { openCookingVoiceCapture } from '../utils/cookingVoiceCapture';

export default function VoiceCookingDialog({ cardId, sendChat, onClose }) {
    const { requestGeneration, isCurrentSession } = useAuth();
    const cooking = Boolean(cardId);
    const sendChatRef = useRef(sendChat);
    sendChatRef.current = sendChat;
    const [recipe, setRecipe] = useState(null);
    const [step, setStep] = useState(0);
    const [message, setMessage] = useState('');
    const [status, setStatus] = useState('ready');
    const [remaining, setRemaining] = useState(null);
    const mic = useRef(null);
    const turn = useRef(null);
    const currentStep = useRef(0);
    const timer = useRef(null);

    const baseUrl = `${config.API_BASE_URL}/voice-cooking`;
    const recipeUrl = cooking ? `${baseUrl}/recipes/${encodeURIComponent(cardId)}` : null;
    const speak = (text, interrupt = true) => {
        if (interrupt) window.speechSynthesis.cancel();
        const utterance = new SpeechSynthesisUtterance(text);
        utterance.lang = 'ko-KR';
        window.speechSynthesis.speak(utterance);
    };

    const cancelTurn = () => {
        const pending = turn.current;
        turn.current = null;
        if (!pending) return;
        pending.controller.abort();
        if (pending.audioPending && isCurrentSession(requestGeneration)) {
            void axios.delete(`${baseUrl}/turns/${pending.id}`, {
                _salusAuthGeneration: requestGeneration, timeout: 3000,
            }).catch(() => {});
        }
    };

    const interrupt = () => {
        cancelTurn();
        window.speechSynthesis.cancel();
    };

    const stop = () => {
        interrupt();
        mic.current?.abort();
        mic.current = null;
        setStatus('ready');
    };

    useEffect(() => {
        const controller = new AbortController();
        if (recipeUrl) axios.get(recipeUrl, { signal: controller.signal, _salusAuthGeneration: requestGeneration, timeout: 10000 })
            .then(({ data }) => {
                if (!controller.signal.aborted && isCurrentSession(requestGeneration)) setRecipe(data);
            })
            .catch(error => {
                if (!controller.signal.aborted) setMessage(getApiErrorMessage(error, '레시피를 불러오지 못했어요.'));
            });
        return () => {
            controller.abort();
            mic.current?.abort();
            cancelTurn();
            window.speechSynthesis.cancel();
            clearInterval(timer.current);
        };
    }, [recipeUrl, requestGeneration]);

    const startTimer = (seconds) => {
        if (timer.current !== null) return false;
        const expiresAt = Date.now() + seconds * 1000;
        setRemaining(seconds);
        timer.current = setInterval(() => {
            const left = Math.max(0, Math.ceil((expiresAt - Date.now()) / 1000));
            setRemaining(left);
            if (left === 0) {
                clearInterval(timer.current);
                timer.current = null;
                setMessage('타이머가 끝났어요.');
                speak('타이머가 끝났어요.', false);
            }
        }, 250);
        return true;
    };

    const send = async (wav, capture) => {
        if (capture.signal.aborted || !isCurrentSession(requestGeneration)) return;
        cancelTurn();
        const request = new AbortController();
        const pending = { id: Crypto.randomUUID(), controller: request, audioPending: true };
        turn.current = pending;
        setStatus('thinking');
        try {
            const { data } = await axios.post(cooking ? `${recipeUrl}/turn` : `${baseUrl}/transcriptions`, wav, {
                params: { requestId: pending.id, ...(cooking ? { step: currentStep.current } : {}) },
                headers: { 'Content-Type': 'audio/wav' }, _salusAuthGeneration: requestGeneration,
                signal: request.signal, timeout: 30000,
            });
            pending.audioPending = false;
            if (request.signal.aborted || capture.signal.aborted || !isCurrentSession(requestGeneration)) return;
            if (!cooking) {
                const text = data?.text?.trim();
                const reply = text ? await sendChatRef.current(text, { voiceSignal: request.signal }) : '잘 듣지 못했어요. 다시 말해 주세요.';
                if (!reply || request.signal.aborted || capture.signal.aborted || !isCurrentSession(requestGeneration)) return;
                setMessage(reply);
                speak(reply);
                return;
            }
            currentStep.current = data.step;
            setStep(data.step);
            let reply = data.speech;
            if (data.timerSeconds != null && !startTimer(data.timerSeconds)) reply = '이미 타이머가 실행 중이에요.';
            if (data.stop) {
                turn.current = null;
                stop();
            }
            setMessage(reply);
            speak(reply);
        } catch (error) {
            if (request.signal.aborted || capture.signal.aborted) return;
            if ([401, 403].includes(error?.response?.status)) stop();
            setMessage(getApiErrorMessage(error, '음성 응답을 받지 못했어요. 다시 말씀해 주세요.'));
        } finally {
            if (turn.current === pending) {
                turn.current = null;
                setStatus('listening');
            }
        }
    };

    const start = async () => {
        if ((cooking && !recipe) || mic.current || !isCurrentSession(requestGeneration)) return;
        const capture = new AbortController();
        mic.current = capture;
        setStatus('starting');
        try {
            await openCookingVoiceCapture(capture.signal, () => {
                interrupt();
                setStatus('listening');
            }, (audio) => { void send(audio, capture); });
            if (capture.signal.aborted) return;
            setStatus('listening');
            if (!cooking) {
                setMessage('말씀해 주세요. 답변 중에도 끼어들 수 있어요.');
                return;
            }
            const instruction = `${currentStep.current + 1}단계예요. ${recipe.steps[currentStep.current]}`;
            const greeting = [...recipe.safetyNotes, instruction].join(' ');
            setMessage(greeting);
            speak(greeting);
        } catch {
            if (capture.signal.aborted) return;
            stop();
            setMessage('마이크를 열지 못했어요. 브라우저 권한과 연결을 확인해 주세요.');
        }
    };

    const statusText = {
        ready: '마이크 꺼짐', starting: '마이크 연결 중', listening: '듣고 있어요', thinking: '답변 준비 중 · 말씀하시면 기다리던 답변을 멈춰요',
    }[status];

    return (
        <Modal visible onRequestClose={onClose} animationType="fade" transparent>
            <View style={styles.backdrop}>
                <ScrollView style={styles.card} contentContainerStyle={styles.content}>
                    <Text accessibilityRole="header" style={styles.title}>{cooking ? '실시간 음성 요리' : '실시간 음성 대화'}</Text>
                    {recipe && <Text style={styles.text}>{recipe.title} · {step + 1}/{recipe.steps.length}단계</Text>}
                    <Text style={styles.text} accessibilityLiveRegion="polite">{statusText}</Text>
                    {!!message && <Text style={styles.text} accessibilityLiveRegion="polite">{message}</Text>}
                    {remaining != null && <Text style={styles.text}>{remaining ? `타이머 ${Math.floor(remaining / 60)}분 ${remaining % 60}초` : '타이머 종료'}</Text>}
                    {status === 'ready' ? <Button label="마이크 켜기" disabled={cooking && !recipe} onPress={start} />
                        : <Button label="마이크 끄기" variant="secondary" onPress={stop} />}
                    <Button label="닫기" variant="ghost" onPress={onClose} />
                </ScrollView>
            </View>
        </Modal>
    );
}

const styles = StyleSheet.create({
    backdrop: { flex: 1, justifyContent: 'center', alignItems: 'center', padding: 16, backgroundColor: 'rgba(0,0,0,0.45)' },
    card: { flexGrow: 0, maxHeight: '90%', width: '100%', maxWidth: 480, borderRadius: 18, backgroundColor: colors.surface },
    content: { padding: 24, gap: 14 },
    title: { fontSize: 22, fontWeight: '700', color: colors.text },
    text: { fontSize: 16, color: colors.text, lineHeight: 24 },
});
