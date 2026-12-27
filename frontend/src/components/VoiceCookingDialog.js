import React, { useEffect, useRef, useState } from 'react';
import { Modal, ScrollView, StyleSheet, Text, TouchableOpacity, View } from 'react-native';
import { Ionicons } from '@expo/vector-icons';
import axios from 'axios';
import * as Crypto from 'expo-crypto';
import config from '../config';
import { useAuth } from '../context/AuthContext';
import { Button } from './common';
import { colors } from '../theme/colors';
import { getApiErrorMessage } from '../utils/apiError';
import { openCookingVoiceCapture } from '../utils/cookingVoiceCapture';
import { createVoiceCaptionQueue, playVoiceCaptions, voiceCaptionSegments } from '../utils/voiceCaptionPlayback';
import { createVoiceEchoTranscript } from '../utils/voiceEchoTranscript';

const micSetupMessages = {
    NotAllowedError: '브라우저에서 이 사이트의 마이크를 허용한 뒤 다시 켜 주세요.',
    NotFoundError: '사용할 수 있는 마이크가 없어요. 기기를 연결한 뒤 다시 켜 주세요.',
    NotReadableError: '마이크를 사용할 수 없어요. 다른 앱에서 사용 중인지 확인한 뒤 다시 켜 주세요.',
    TimeoutError: '마이크 연결이 오래 걸려 중단했어요. 다시 켜 주세요.',
};

export default function VoiceCookingDialog({
    cardId, sendChat, onClose, inline = false, inlineOpen = false, onOpen, launcherStyle,
    onChatDraft,
}) {
    const { requestGeneration, isCurrentSession } = useAuth();
    const cooking = Boolean(cardId);
    const sendChatRef = useRef(sendChat);
    sendChatRef.current = sendChat;
    const [recipe, setRecipe] = useState(null);
    const [step, setStep] = useState(0);
    const [message, setMessage] = useState('');
    const [draftCaption, setDraftCaption] = useState('');
    const [activeCaption, setActiveCaption] = useState('');
    const [captions, setCaptions] = useState([]);
    const [status, setStatus] = useState('ready');
    const [remaining, setRemaining] = useState(null);
    const mic = useRef(null);
    const turn = useRef(null);
    const preview = useRef(null);
    const previewRetryAt = useRef(0);
    const playback = useRef(null);
    const echoPaused = useRef(false);
    const echoTranscript = useRef(null);
    const transcript = useRef(null);
    const currentStep = useRef(0);
    const timer = useRef(null);
    const primaryVoiceControl = useRef(null);
    const moveVoiceFocus = useRef(false);

    useEffect(() => {
        if (!moveVoiceFocus.current) return;
        moveVoiceFocus.current = false;
        primaryVoiceControl.current?.focus?.();
    }, [inlineOpen]);

    const baseUrl = `${config.API_BASE_URL}/voice-cooking`;
    const recipeUrl = cooking ? `${baseUrl}/recipes/${encodeURIComponent(cardId)}` : null;
    const setDraft = text => {
        if (inline) onChatDraft(text);
        else setDraftCaption(text);
    };
    const addCaption = (id, text, speaker) => {
        setCaptions(previous => {
            const existing = previous.findIndex(caption => caption.id === id);
            if (existing < 0) return [...previous, { id, text, speaker }].slice(-20);
            return previous.map(caption => caption.id === id ? { ...caption, text } : caption);
        });
    };

    const createUtterance = text => {
        const utterance = new SpeechSynthesisUtterance(text);
        utterance.lang = 'ko-KR';
        const voice = window.speechSynthesis.getVoices().find(candidate =>
            candidate.localService && /^ko(?:[-_]|$)/i.test(candidate.lang));
        if (voice) utterance.voice = voice;
        let started = false;
        const mark = () => {
            if (started) echoTranscript.current?.mark(text, performance.now());
        };
        utterance.addEventListener('start', () => {
            started = true;
            mark();
        });
        for (const event of ['boundary', 'end', 'error']) utterance.addEventListener(event, mark);
        return utterance;
    };

    const pauseForInterruptionCheck = () => {
        echoPaused.current = true;
        window.speechSynthesis.pause();
    };

    const resumeAfterInterruptionCheck = () => {
        if (!echoPaused.current) return;
        echoPaused.current = false;
        window.speechSynthesis.resume();
    };

    const speak = (id, text) => {
        const controller = new AbortController();
        const playing = { controller };
        playback.current = playing;
        if (mic.current) setStatus('speaking');
        playVoiceCaptions(text, {
            speech: window.speechSynthesis,
            signal: controller.signal,
            createUtterance,
            onCaption: caption => {
                if (!inline) addCaption(id, caption, 'Salus');
                else setActiveCaption(voiceCaptionSegments(caption).at(-1)?.trim() || '');
            },
            onComplete: () => {
                if (playback.current !== playing) return;
                playback.current = null;
                if (inline) setActiveCaption('');
                if (mic.current) setStatus('listening');
            },
        });
    };

    const queueChatReply = () => {
        const controller = new AbortController();
        const playing = { controller };
        const queue = createVoiceCaptionQueue({
            signal: controller.signal,
            play: (text, callbacks) => {
                if (mic.current) setStatus('speaking');
                playVoiceCaptions(text, {
                    speech: window.speechSynthesis, signal: controller.signal, createUtterance, ...callbacks,
                });
            },
            onCaption: caption => setActiveCaption(voiceCaptionSegments(caption).at(-1)?.trim() || ''),
            onComplete: () => {
                if (playback.current !== playing) return;
                playback.current = null;
                setActiveCaption('');
                if (mic.current) setStatus('listening');
            },
        });
        playback.current = playing;
        return queue;
    };

    const stopPreview = () => {
        const pending = preview.current;
        preview.current = null;
        if (!pending) return;
        pending.controller.abort();
        if (isCurrentSession(requestGeneration)) {
            return axios.delete(`${baseUrl}/turns/${pending.id}`, {
                _salusAuthGeneration: requestGeneration, timeout: 900,
            }).catch(() => {});
        }
    };

    const previewSpeech = (wav, capture, fromPlayback) => {
        if (preview.current || Date.now() < previewRetryAt.current
            || capture.signal.aborted || !isCurrentSession(requestGeneration)) return;
        const pending = { id: Crypto.randomUUID(), controller: new AbortController() };
        const isEcho = fromPlayback ? echoTranscript.current?.snapshot(performance.now()) : null;
        preview.current = pending;
        void axios.post(`${baseUrl}/transcriptions`, wav, {
            params: { requestId: pending.id },
            headers: { 'Content-Type': 'audio/wav' }, _salusAuthGeneration: requestGeneration,
            signal: pending.controller.signal, timeout: 4000,
        }).then(({ data }) => {
            const text = data?.text?.trim();
            if (text && !isEcho?.(text) && preview.current === pending && !capture.signal.aborted && isCurrentSession(requestGeneration)) {
                setDraft(text);
            }
        }).catch(error => {
            if (error?.response?.status === 429 && preview.current === pending) {
                previewRetryAt.current = Date.now() + 5000;
            }
            if (error?.code === 'ECONNABORTED' && preview.current === pending) void stopPreview();
        }).finally(() => {
            if (preview.current === pending) preview.current = null;
        });
    };

    const cancelTurn = () => {
        const pending = turn.current;
        turn.current = null;
        if (!pending) return;
        pending.controller.abort();
        if (pending.serverRequestId && isCurrentSession(requestGeneration)) {
            void axios.delete(`${baseUrl}/turns/${pending.serverRequestId}`, {
                _salusAuthGeneration: requestGeneration, timeout: 3000,
            }).catch(() => {});
        }
    };

    const interrupt = () => {
        void stopPreview();
        cancelTurn();
        const speaking = playback.current;
        playback.current = null;
        if (speaking) {
            speaking.controller.abort();
        } else if (!inline || echoPaused.current) window.speechSynthesis.cancel();
        resumeAfterInterruptionCheck();
        if (inline) setActiveCaption('');
    };

    const stop = () => {
        interrupt();
        mic.current?.abort();
        mic.current = null;
        setDraft('');
        setStatus('ready');
        setMessage('');
    };

    useEffect(() => {
        const controller = new AbortController();
        if ((!inline || inlineOpen) && isCurrentSession(requestGeneration)) {
            void axios.post(`${baseUrl}/prepare`, null, {
                signal: controller.signal, _salusAuthGeneration: requestGeneration, timeout: 4000,
            }).catch(() => {});
        }
        return () => controller.abort();
    }, [inlineOpen, requestGeneration]);

    useEffect(() => {
        if (inline && !inlineOpen && mic.current) stop();
    }, [inlineOpen]);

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
            mic.current = null;
            interrupt();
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
                window.speechSynthesis.speak(createUtterance('타이머가 끝났어요.'));
            }
        }, 250);
        return true;
    };

    const send = async (wav, capture, fromPlayback) => {
        if (capture.signal.aborted || !isCurrentSession(requestGeneration)) return;
        const previewStopped = stopPreview();
        cancelTurn();
        const request = new AbortController();
        const pending = { id: Crypto.randomUUID(), controller: request, serverRequestId: null };
        const isEcho = fromPlayback ? echoTranscript.current?.snapshot(performance.now()) : null;
        const isInterrupted = () => request.signal.aborted || capture.signal.aborted || !isCurrentSession(requestGeneration);
        const options = { _salusAuthGeneration: requestGeneration, signal: request.signal, timeout: 30000 };
        turn.current = pending;
        setStatus('transcribing');
        let chatQueue;
        try {
            if (previewStopped) await previewStopped;
            if (isInterrupted()) return;
            pending.serverRequestId = pending.id;
            const { data: transcription } = await axios.post(`${baseUrl}/transcriptions`, wav, {
                ...options, params: { requestId: pending.serverRequestId }, headers: { 'Content-Type': 'audio/wav' },
            });
            pending.serverRequestId = null;
            if (isInterrupted()) return;
            const text = transcription?.text?.trim();
            setDraft('');
            if (text && isEcho?.(text)) return;
            if (!text) {
                const prompt = '잘 듣지 못했어요. 다시 말해 주세요.';
                if (!fromPlayback) setMessage(prompt);
                return;
            }
            if (!inline) addCaption(pending.id, text, '나');
            setStatus('thinking');
            if (!cooking) {
                const reply = await sendChatRef.current(text, {
                    voiceSignal: request.signal,
                    onVoiceDelta: delta => {
                        if (isInterrupted()) return;
                        chatQueue ??= queueChatReply();
                        chatQueue.push(delta);
                    },
                });
                if (!isInterrupted() && reply?.text) {
                    chatQueue ??= queueChatReply();
                    chatQueue.finish(reply.text);
                } else if (!isInterrupted()) {
                    chatQueue?.finish('');
                }
                return;
            }
            pending.serverRequestId = Crypto.randomUUID();
            const { data } = await axios.post(`${recipeUrl}/turn`, { transcript: text }, {
                ...options, params: { requestId: pending.serverRequestId, step: currentStep.current },
            });
            pending.serverRequestId = null;
            if (isInterrupted()) return;
            currentStep.current = data.step;
            setStep(data.step);
            let reply = data.speech;
            if (data.timerSeconds != null && !startTimer(data.timerSeconds)) reply = '이미 타이머가 실행 중이에요.';
            if (data.stop) {
                turn.current = null;
                stop();
            }
            speak(`${pending.id}-reply`, reply);
        } catch (error) {
            if (isInterrupted()) return;
            chatQueue?.finish('');
            setDraft('');
            if ([401, 403].includes(error?.response?.status)) stop();
            setMessage(getApiErrorMessage(error, '음성 응답을 받지 못했어요. 다시 말씀해 주세요.'));
        } finally {
            if (turn.current === pending) {
                turn.current = null;
                if (!playback.current && mic.current === capture) setStatus('listening');
            }
        }
    };

    const start = async () => {
        if ((cooking && !recipe) || mic.current || !isCurrentSession(requestGeneration)) return;
        const capture = new AbortController();
        mic.current = capture;
        echoTranscript.current = createVoiceEchoTranscript();
        setMessage('');
        setStatus('starting');
        try {
            await openCookingVoiceCapture(capture.signal, () => {
                interrupt();
                setDraft('');
                setMessage('');
                setStatus('listening');
            }, (audio, fromPlayback) => { void send(audio, capture, fromPlayback); },
            (audio, fromPlayback) => previewSpeech(audio, capture, fromPlayback), () => {
                if (mic.current !== capture) return;
                stop();
                setMessage('마이크 연결이 끊겼어요. 연결을 확인하고 다시 켜 주세요.');
            }, {
                isPlaying: () => window.speechSynthesis.speaking && !echoPaused.current,
                pause: pauseForInterruptionCheck,
                resume: resumeAfterInterruptionCheck,
            });
            if (capture.signal.aborted) return;
            setStatus('listening');
            if (!cooking) return;
            const instruction = `${currentStep.current + 1}단계예요. ${recipe.steps[currentStep.current]}`;
            const greeting = [...recipe.safetyNotes, instruction].join(' ');
            speak(Crypto.randomUUID(), greeting);
        } catch (error) {
            if (capture.signal.aborted) return;
            stop();
            setMessage(micSetupMessages[error?.name] || '음성 모드를 시작하지 못했어요. 마이크를 다시 켜 주세요.');
        }
    };

    const statusText = {
        ready: '마이크 꺼짐', starting: '마이크 연결 중', listening: '듣고 있어요',
        transcribing: '말씀을 글로 옮기는 중', thinking: '답변 준비 중', speaking: '답변하는 중 · 말씀하시면 멈춰요',
    }[status];
    if (inline) {
        if (!inlineOpen) {
            return (
                <TouchableOpacity ref={primaryVoiceControl} style={launcherStyle}
                    accessibilityRole="button" accessibilityLabel="실시간 음성 대화"
                    onPress={() => { moveVoiceFocus.current = true; onOpen(); void start(); }}>
                    <Ionicons name="mic-outline" size={20} color={colors.action} />
                </TouchableOpacity>
            );
        }
        return (
            <View style={styles.inlineControls}>
                <View style={styles.inlineStatus}>
                    <Text accessibilityLiveRegion="polite" style={styles.inlineStatusText}>{statusText}</Text>
                    {!!activeCaption && <Text numberOfLines={2} style={styles.inlineCaption}>{activeCaption}</Text>}
                    {!!message && <Text accessibilityRole="alert" style={styles.inlineMessage}>{message}</Text>}
                </View>
                <TouchableOpacity ref={primaryVoiceControl} style={styles.inlineButton} accessibilityRole="button"
                    accessibilityLabel={status === 'ready' ? '마이크 켜기' : '마이크 끄기'}
                    onPress={status === 'ready' ? start : stop}>
                    <Ionicons name={status === 'ready' ? 'mic-off-outline' : 'mic-outline'} size={21} color={colors.action} />
                </TouchableOpacity>
                <TouchableOpacity style={styles.inlineButton} accessibilityRole="button" accessibilityLabel="음성 대화 종료"
                    onPress={() => { moveVoiceFocus.current = true; stop(); onClose(); }}>
                    <Ionicons name="close" size={23} color={colors.text} />
                </TouchableOpacity>
            </View>
        );
    }
    return (
        <Modal visible onRequestClose={onClose} animationType="fade" transparent>
            <View style={styles.backdrop}>
                <View style={[styles.card, styles.controls]}>
                    <Text accessibilityRole="header" aria-level={2} style={styles.title}>{cooking ? '실시간 음성 요리' : '실시간 음성 대화'}</Text>
                    {recipe && <Text style={styles.text}>{recipe.title} · {step + 1}/{recipe.steps.length}단계</Text>}
                    <Text style={styles.text} accessibilityLiveRegion="polite">{statusText}</Text>
                    {!!message && <Text style={styles.text} accessibilityLiveRegion="polite">{message}</Text>}
                    {(captions.length > 0 || !!draftCaption) && (
                        <ScrollView ref={transcript} style={styles.transcript}
                            contentContainerStyle={styles.captionList}
                            onContentSizeChange={() => transcript.current?.scrollToEnd({ animated: false })}
                            accessibilityLabel="음성 대화 자막">
                            {captions.map(caption => (
                                <View key={caption.id} style={styles.caption}>
                                    <Text style={styles.speaker}>{caption.speaker}</Text>
                                    <Text selectable style={styles.text}>{caption.text}</Text>
                                </View>
                            ))}
                            {!!draftCaption && (
                                <View style={styles.caption}>
                                    <Text style={styles.speaker}>나 · 인식 중</Text>
                                    <Text style={styles.draft}>{draftCaption}</Text>
                                </View>
                            )}
                        </ScrollView>
                    )}
                    {remaining != null && <Text style={styles.text}>{remaining ? `타이머 ${Math.floor(remaining / 60)}분 ${remaining % 60}초` : '타이머 종료'}</Text>}
                    {status === 'ready' ? <Button label="마이크 켜기" disabled={cooking && !recipe} onPress={start} />
                        : <Button label="마이크 끄기" variant="secondary" onPress={stop} />}
                    <Button label="닫기" variant="ghost" onPress={onClose} />
                </View>
            </View>
        </Modal>
    );
}

const styles = StyleSheet.create({
    backdrop: { flex: 1, justifyContent: 'center', alignItems: 'center', padding: 16, backgroundColor: 'rgba(0,0,0,0.45)' },
    card: { flexGrow: 0, maxHeight: '90%', width: '100%', maxWidth: 480, borderRadius: 18, backgroundColor: colors.surface },
    controls: { padding: 24, gap: 14 },
    inlineControls: { flex: 1, flexDirection: 'row', alignItems: 'center', gap: 8 },
    inlineStatus: { flex: 1, paddingLeft: 6 },
    inlineStatusText: { color: colors.text, fontSize: 14, fontWeight: '600' },
    inlineCaption: { color: colors.textSecondary, fontSize: 13, lineHeight: 18, marginTop: 2 },
    inlineMessage: { color: colors.text, fontSize: 13, marginTop: 4 },
    inlineButton: { width: 44, height: 44, borderRadius: 22, alignItems: 'center', justifyContent: 'center', backgroundColor: colors.surfaceAlt },
    transcript: { flexGrow: 0, flexShrink: 1 },
    captionList: { gap: 12 },
    caption: { padding: 12, gap: 4, borderRadius: 12, backgroundColor: colors.surfaceAlt },
    speaker: { color: colors.text, fontSize: 13, fontWeight: '700' },
    draft: { color: colors.text, opacity: 0.72, fontSize: 16, lineHeight: 24 },
    title: { fontSize: 22, fontWeight: '700', color: colors.text },
    text: { fontSize: 16, color: colors.text, lineHeight: 24 },
});
