import { ro } from '../utils/josa';
import { dayStamp } from '../features/meals/editModel';
import React, { useState, useRef, useEffect, useLayoutEffect } from 'react';
import { StyleSheet, Text, View, TextInput, TouchableOpacity, FlatList, KeyboardAvoidingView, Platform, SafeAreaView, ActivityIndicator, Modal, ScrollView, Pressable, Alert, Switch, Animated, Dimensions, Linking, Share, useWindowDimensions } from 'react-native';
import * as Crypto from 'expo-crypto';
import { Ionicons } from '@expo/vector-icons';
import axios from 'axios';
import * as Speech from 'expo-speech'; // 음성 읽기 기능
import { colors } from '../theme/colors';
import config from '../config';
import { useAuth } from '../context/AuthContext';
import { debugLog, describeError } from '../utils/logger';
import { getGuestSearchId } from '../utils/guestSearchId';
import { getApiErrorMessage as getErrorMessage, isAuthError } from '../utils/apiError';
import { saveCardOnce } from '../features/recipes/cardSave';
import { saveMyRecipeFromCard } from '../api/myRecipes';
import { getSearchUsage } from '../api/chat';
import { searchUsageText } from '../features/chat/usage';
import { takeStoppedQuestion } from '../features/chat/stoppedQuestion';
import { firstEmptyProfileId, readPersonalization } from '../features/chat/personalization';
import RecipeBasis from '../components/RecipeBasis';
import MedicalNotice, { MEDICAL_NOTICE_TEXT } from '../components/common/MedicalNotice';
import VoiceCookingDialog from '../components/VoiceCookingDialog';
import { supportsCookingVoice } from '../utils/cookingVoiceCapture';
import { formatSpokenReply } from '../utils/voiceCaptionPlayback';
import { attachChatSession, createChatComposer, updateChatDraft } from '../utils/chatDrafts';
import { createChatStream, parseChatHttpBody } from '../utils/chatStream';
import ChatMarkdown from '../components/ChatMarkdown';
import ChatHistorySidebar from '../components/ChatHistorySidebar';

/*
 * 채팅 화면입니다.
 * 사용자가 메시지를 보내면 백엔드(POST /api/chat/message)가 건강 프로필을 반영해 답변하고,
 * 레시피가 포함되면 답변 본문에 재료와 조리 순서를 보여 줍니다. 로그인 사용자는 대화 세션 관리, 음성 읽기(TTS), 식단 저장을 쓸 수 있습니다.
 */
// 재료 정보·요리 상식 답변 본문 끝의 "출처: 위키백과 「…」 일부 발췌 (…)"와 그 아래 주소 줄을 화면 표시에서만 뺍니다.
// 뒤에 알레르기 주의 문구가 붙어 있어도 출처 묶음만 뺍니다. 주소 줄은 http(s)로 시작하는 줄만 봅니다
// (공백 없는 아무 줄이나 지우면 바로 아래 주의 문구가 사라질 수 있음).
const stripIngredientSourceLines = (text) => (text || '').replace(/\n\n출처: [^\n]*(?:\n(?=https?:\/\/)[^\s]+(?=\n|$))*/, '');

// 재료 정보 답변의 출처 목록. 답변 문장은 이 문서들의 원문을 그대로 옮긴 것입니다.
const IngredientSourceList = ({ items, sourceLabel }) => (
    <View style={styles.ingredientSources}>
        {items.map((source, index) => (
            <TouchableOpacity
                key={`${source.url || source.title}-${index}`}
                disabled={!source.url}
                onPress={() => source.url && Linking.openURL(source.url).catch(() => {})}
                style={styles.recipeSourceRow}
                accessibilityRole="link"
                accessibilityLabel={`출처 ${source.title} 열기`}
            >
                <Ionicons name="link-outline" size={14} color={colors.action} />
                <View style={styles.recipeSourceTextGroup}>
                    <Text style={[styles.recipeSourceTitle, styles.recipeSourceLink]} numberOfLines={1}>
                        {source.publisher || '위키백과'} 「{source.title}」
                    </Text>
                    {source.asked && source.asked !== source.title && (
                        <Text style={styles.recipeSourceBadge}>‘{source.asked}’{ro(source.asked)} 찾은 문서</Text>
                    )}
                </View>
            </TouchableOpacity>
        ))}
        <Text style={styles.recipeSourceNote}>{sourceLabel ? `${sourceLabel} · ` : ''}원문 일부를 그대로 옮겼어요.</Text>
    </View>
);

const parseRecipeFromText = (reply) => {
    // 구조화된 RecipeCard가 없을 때만 fallback으로 텍스트를 파싱합니다.
    // 프론트 파서는 보조 수단이고, 안전 검증과 레시피 신뢰 판단은 백엔드에서 끝내는 것이 원칙입니다.
    // "[재료]" 또는 "[재료 - 2인분]" 헤더와 "[조리 순서]" 헤더가 모두 있어야 레시피 텍스트로 봅니다.
    const text = reply?.replace(/\*\*|`/g, '').replace(/^#{1,6}[ \t]+/gm, '');
    const ingredientHeader = text?.match(/\[재료(?:\s*-\s*\d+인분)?\]/)?.[0];
    if (!text || !ingredientHeader || !text.includes('[조리 순서]')) {
        return null;
    }

    // Recipe Agent 답변은 "[원본 레시피 기준]" 같은 구역 제목으로 시작하므로, 구역 제목 줄은 제목으로 쓰지 않고
    // "- 요리명: ..." 줄을 우선합니다. 이 형식에는 설명 문단이 없어 "그대로 추천" 같은 판단 문구를 설명으로 쓰지 않습니다.
    const isAgentReply = text.includes('[원본 레시피 기준]');
    const dishNameLine = text.match(/^-\s*요리명:\s*(.+)$/m)?.[1];
    const title = (dishNameLine || text.split('\n').find(line => line.trim() && !line.trim().startsWith('[')) || '')
        .replace(/\s+\d+인분\s+레시피입니다\.$/, '')
        .replace(' 레시피입니다.', '')
        .trim();
    const description = isAgentReply ? null : text
        .split('\n')
        .map(line => line.trim())
        .filter(Boolean)
        .find(line => !line.includes('레시피입니다.') && !line.includes('조리 시간:') && !line.startsWith('[') && !line.startsWith('- ') && !/^\d+\./.test(line));
    const ingredientsBlock = text.split(ingredientHeader)[1]?.split('[조리 순서]')[0] || '';
    // 조리 순서 다음 구역("[검증 출처]" 등)이나 안내 문구가 나오면 거기서 끊습니다. 출처 줄이 단계로 보이던 문제를 막습니다.
    const stepsBlock = (text.split('[조리 순서]')[1]?.split('위 내용은')[0] || '').split(/\n\s*\[/)[0];
    const safetyBlock = text.includes('[건강 주의]')
        ? text.split('[건강 주의]')[1]?.split(ingredientHeader)[0] || ''
        : '';

    const ingredients = ingredientsBlock
        .split('\n')
        .map(line => line.replace(/^- /, '').trim())
        .filter(Boolean);
    const steps = stepsBlock
        .split('\n')
        .map(line => line.replace(/^\d+\.\s*/, '').trim())
        .filter(Boolean);
    const safetyNotes = safetyBlock
        .split('\n')
        .map(line => line.replace(/^- /, '').trim())
        .filter(Boolean);

    // 본문에서 인분/열량/조리 시간/난이도 숫자를 정규식으로 찾습니다. 못 찾으면 null로 둡니다(추측하지 않음).
    const servings = text.match(/(?:^|\s|\[재료\s*-\s*|인분:\s*)(\d+)인분/)?.[1];
    const calories = text.match(/열량:\s*(?:1인분당\s*약\s*)?(\d+)/)?.[1];
    const cookingTime = text.match(/조리 시간:\s*(?:약\s*)?(\d+)/)?.[1];
    const difficulty = text.match(/난이도:\s*(\d+)/)?.[1];
    const isPerServingCalories = /열량:\s*1인분당/.test(text);

    return {
        title,
        description,
        ingredients,
        steps,
        safetyNotes,
        servings: servings ? Number(servings) : null,
        calories: calories ? Number(calories) : null,
        caloriesPerServing: calories && isPerServingCalories ? Number(calories) : null,
        cookingTime: cookingTime ? Number(cookingTime) : null,
        difficulty: difficulty ? Number(difficulty) : null,
    };
};

// 배열의 문자열 앞뒤 공백을 지우고 빈 값은 제거합니다. 배열이 아니면 빈 배열을 반환합니다.
const compactStringList = (values) => {
    if (!Array.isArray(values)) return [];
    return values
        .map(value => (typeof value === 'string' ? value.trim() : ''))
        .filter(Boolean);
};

// 서버로 보낼 건강 프로필(알레르기, 질환, 식단 제한, 복용약, 목표)을 정리합니다.
const buildHealthProfilePayload = (profile = {}) => ({
    allergies: compactStringList(profile.allergies),
    chronicConditions: compactStringList(profile.chronicConditions),
    dietaryRestrictions: compactStringList(profile.dietaryRestrictions),
    medications: compactStringList(profile.medications),
    goals: compactStringList(profile.goals),
});

// 새 대화를 시작할 때 보여 주는 첫 인사 메시지
const initialGreeting = {
    id: 1,
    text: '안녕하세요! 건강한 식탁을 위한 Salus입니다.\n알레르기나 건강 정보를 알려주시면 더 안전한 레시피를 추천해드려요.',
    sender: 'ai'
};

const RecipeReply = ({ recipe }) => {
    // 열량은 "1인분 기준"이 확인된 값만 1인분 칼로리로 표시하고, 기준을 모르면 "기준 미확인"을 붙입니다.
    const servings = recipe.servings || recipe.baseServings || null;
    const caloriesPerServing = recipe.caloriesPerServing ?? null;
    const metaItems = [
        recipe.cookingTime ? `${recipe.cookingTime}분` : null,
        servings ? `${servings}인분` : null,
        caloriesPerServing ? `1인분 약 ${caloriesPerServing}kcal` : null,
        !caloriesPerServing && recipe.calories ? `열량 약 ${recipe.calories}kcal · 기준 미확인` : null,
        recipe.difficulty ? `난이도 ${recipe.difficulty}` : null,
    ].filter(Boolean);

    return (
        <View style={styles.recipeReply}>
            <Text accessibilityRole="header" aria-level={2} selectable style={styles.recipeTitle}>{recipe.title || '레시피'}</Text>
            {!!recipe.description && <Text selectable style={styles.recipeDescription}>{recipe.description}</Text>}
            {metaItems.length > 0 && (
                <Text selectable style={styles.recipeMeta}>{metaItems.join(' · ')}</Text>
            )}

            {/* 건강 주의가 아닌 안내("다른 출처를 찾지 못해 이전 레시피를 다시 보여 드려요" 등) */}
            {recipe.notices?.length > 0 && (
                <View style={styles.recipeNoticeBox}>
                    <View style={styles.recipeSectionTitleRow}>
                        <Ionicons name="information-circle-outline" size={16} color={colors.action} />
                        <Text style={styles.recipeNoticeTitle}>안내</Text>
                    </View>
                    {recipe.notices.map((note, index) => (
                        <Text key={`${note}-${index}`} selectable style={styles.recipeSafetyText}>- {note}</Text>
                    ))}
                </View>
            )}

            {recipe.safetyNotes?.length > 0 && (
                <View style={styles.recipeSafetyBox}>
                    <View style={styles.recipeSectionTitleRow}>
                        <Ionicons name="shield-checkmark-outline" size={16} color={colors.warning} />
                        <Text style={styles.recipeSafetyTitle}>건강 주의</Text>
                    </View>
                    {recipe.safetyNotes.map((note, index) => (
                        <Text key={`${note}-${index}`} selectable style={styles.recipeSafetyText}>- {note}</Text>
                    ))}
                </View>
            )}

            {recipe.ingredients?.length > 0 && (
                <View style={styles.recipeSection}>
                    <Text accessibilityRole="header" aria-level={3} style={styles.recipeSectionTitle}>재료</Text>
                    <View style={styles.ingredientList}>
                        {recipe.ingredients.map((ingredient, index) => (
                            <View key={index} style={styles.recipeStepRow}>
                                <Text style={styles.recipeListMarker}>•</Text>
                                <Text selectable style={styles.recipeStepText}>{ingredient}</Text>
                            </View>
                        ))}
                    </View>
                </View>
            )}

            {recipe.steps?.length > 0 && (
                <View style={styles.recipeSection}>
                    <Text accessibilityRole="header" aria-level={3} style={styles.recipeSectionTitle}>조리 순서</Text>
                    {recipe.steps.map((step, index) => {
                        const { text, heat, time, doneness } = splitStepAnnotation(step);
                        const tip = recipe.stepTips?.[index];
                        return (
                            <View key={`${index}-${step}`} style={styles.recipeStepRow}>
                                <Text style={styles.recipeListMarker}>{index + 1}.</Text>
                                <View style={styles.recipeStepBody}>
                                    <Text selectable style={styles.recipeStepText}>{text}</Text>
                                    {(heat || time) && (
                                        <Text style={styles.recipeStepMeta}>
                                            {[heat && `불: ${heat}`, time && `시간: ${time}`].filter(Boolean).join(' · ')}
                                        </Text>
                                    )}
                                    {!!doneness && <Text style={styles.recipeStepMeta}>완료 기준: {doneness}</Text>}
                                    {!!tip && <Text style={styles.recipeStepTip}>초보 팁: {tip}</Text>}
                                </View>
                            </View>
                        );
                    })}
                </View>
            )}

            {/* 이 레시피를 만들 때 참고한 출처. 누르면 원문이 열립니다. */}
            {recipe.sources?.length > 0 && (
                <View style={styles.recipeSection}>
                    <Text accessibilityRole="header" aria-level={3} style={styles.recipeSectionTitle}>참고한 출처</Text>
                    {recipe.sources.map((source, index) => (
                        <TouchableOpacity
                            key={`${source.url || source.title}-${index}`}
                            disabled={!source.url}
                            onPress={() => source.url && Linking.openURL(source.url).catch(() => {})}
                            style={styles.recipeSourceRow}
                        >
                            <Ionicons name={source.url ? 'link-outline' : 'document-text-outline'} size={14} color={colors.action} />
                            <View style={styles.recipeSourceTextGroup}>
                                <Text style={[styles.recipeSourceTitle, source.url && styles.recipeSourceLink]} numberOfLines={2}>
                                    {source.title || source.url}
                                </Text>
                                <Text style={styles.recipeSourceBadge}>
                                    {[source.primary ? '이 레시피의 출처' : (recipe.sources.some(item => item.primary) ? '비교한 출처' : null),
                                        source.reviewed ? '검토된 출처' : '웹 출처 · 검토 전'].filter(Boolean).join(' · ')}
                                </Text>
                            </View>
                        </TouchableOpacity>
                    ))}
                    {recipe.sources.some(source => !source.reviewed) && (
                        <Text style={styles.recipeSourceNote}>
                            웹 출처는 사람이 검토하지 않은 근거입니다. 자세한 내용과 사진은 원문에서 확인해 주세요.
                        </Text>
                    )}
                </View>
            )}

            <MedicalNotice kind="recipe" />
        </View>
    );
};

// 승인 레시피 단계 끝의 "[불: 중불 / 시간: 18분 / 완료 기준: …]"을 본문과 나눠 따로 보여 줍니다.
// 형식이 다르면 문장을 그대로 둡니다.
const STEP_ANNOTATION = /^(.*?)\s*\[불:\s*([^/\]]*?)\s*\/\s*시간:\s*([^/\]]*?)\s*\/\s*완료 기준:\s*([^\]]*?)\s*\]\s*$/;
const splitStepAnnotation = (step) => {
    const match = typeof step === 'string' ? step.match(STEP_ANNOTATION) : null;
    if (!match) {
        return { text: step };
    }
    return { text: match[1], heat: match[2], time: match[3], doneness: match[4] };
};

// 마지막 AI 답 뒤에 있는 멈춘 사용자 질문들의 문장입니다(오래된 순). 방금 멈춘 질문(justInterruptedId)은
// 상태 반영 전이라 따로 받습니다.
const pendingInterruptedTexts = (messages, justInterruptedId) => {
    const pending = [];
    for (let i = messages.length - 1; i >= 0; i -= 1) {
        const message = messages[i];
        if (message.sender !== 'user') break;
        if (!message.sendFailure && (message.interrupted || message.id === justInterruptedId)) {
            pending.unshift(message.text);
        }
    }
    return pending;
};

// 복사·공유용 레시피 글. 레시피 카드가 있으면 답변 글(한 줄 소개)이 아니라 화면에 보이는 카드 내용을 옮깁니다.
// 알레르기 등 건강 주의는 빠지면 안 되므로 재료보다 먼저 넣습니다.
const recipeToPlainText = (recipe, includeReferences = true) => {
    const lines = [recipe.title || '레시피'];
    if (recipe.description) lines.push(recipe.description);
    const servings = recipe.servings || recipe.baseServings || null;
    const caloriesPerServing = recipe.caloriesPerServing ?? null;
    const meta = [
        recipe.cookingTime ? `${recipe.cookingTime}분` : null,
        servings ? `${servings}인분` : null,
        caloriesPerServing ? `1인분 약 ${caloriesPerServing}kcal` : null,
        !caloriesPerServing && recipe.calories ? `열량 약 ${recipe.calories}kcal · 기준 미확인` : null,
        recipe.difficulty ? `난이도 ${recipe.difficulty}` : null,
    ].filter(Boolean).join(' · ');
    if (meta) lines.push(meta);
    if (recipe.notices?.length) lines.push('', '[안내]', ...recipe.notices.map(note => `- ${note}`));
    if (recipe.safetyNotes?.length) lines.push('', '[건강 주의]', ...recipe.safetyNotes.map(note => `- ${note}`));
    if (recipe.ingredients?.length) lines.push('', '[재료]', ...recipe.ingredients.map(ingredient => `- ${ingredient}`));
    if (recipe.steps?.length) lines.push('', '[조리 순서]', ...recipe.steps.map((step, index) =>
        `${index + 1}. ${step}${recipe.stepTips?.[index] ? `\n   초보 팁: ${recipe.stepTips[index]}` : ''}`));
    if (includeReferences && recipe.sources?.length) {
        const hasPrimary = recipe.sources.some(source => source.primary);
        lines.push('', '[출처]', ...recipe.sources.map(source => {
            const label = [source.primary ? '이 레시피의 출처' : (hasPrimary ? '비교한 출처' : null),
                source.reviewed ? '검토된 출처' : '웹 출처 · 검토 전'].filter(Boolean).join(' · ');
            return `- ${[source.title, source.url].filter(Boolean).join(' ')} (${label})`;
        }));
        if (recipe.sources.some(source => !source.reviewed)) {
            lines.push('웹 출처는 사람이 검토하지 않은 근거입니다. 자세한 내용과 사진은 원문에서 확인해 주세요.');
        }
    }
    // 복사해 다른 곳에 붙여도 의료 면책 안내가 함께 가도록 끝에 붙입니다.
    lines.push('', MEDICAL_NOTICE_TEXT.recipe);
    return lines.join('\n');
};

const AnimatedMessageBubble = ({ item, speakingMessageId, speak, isLoggedIn, openPlanModal, copiedMessageId, setCopiedMessageId, saveToMyRecipes, savingRecipeId, openVoiceCooking, editStopped, showSetup, onNavigate }) => {
    const scaleAnim = useRef(new Animated.Value(0.95)).current;
    const opacityAnim = useRef(new Animated.Value(0)).current;
    const isHovered = useRef(new Animated.Value(1)).current;

    useEffect(() => {
        Animated.parallel([
            Animated.timing(opacityAnim, {
                toValue: 1,
                duration: 300,
                useNativeDriver: true,
            }),
            Animated.spring(scaleAnim, {
                toValue: 1,
                friction: 8,
                tension: 40,
                useNativeDriver: true,
            })
        ]).start();
    }, []);

    // 웹 마우스 hover 애니메이션. 현재는 들어올 때/나갈 때 모두 크기 1로 설정되어 있어 눈에 보이는 변화는 없습니다.
    const handleMouseEnter = () => {
        if (Platform.OS === 'web') {
            Animated.spring(isHovered, {
                toValue: 1,
                friction: 5,
                useNativeDriver: true,
            }).start();
        }
    };

    const handleMouseLeave = () => {
        if (Platform.OS === 'web') {
            Animated.spring(isHovered, {
                toValue: 1,
                friction: 5,
                useNativeDriver: true,
            }).start();
        }
    };

    // 서버가 준 구조화 레시피를 우선 사용하고, 없으면 텍스트에서 파싱을 시도합니다.
    const recipe = item.sender === 'ai' && !item.isStreaming
        ? (item.recipe || parseRecipeFromText(item.text)) : null;
    // 재료 정보 답변은 본문 끝의 "출처:" 줄을 아래 출처 목록(누르면 원문이 열림)으로 보여 줍니다.
    // 저장·복사되는 본문(item.text)에는 출처와 라이선스 줄이 그대로 남습니다.
    const ingredientSources = item.sender === 'ai' ? item.ingredientInfo?.items || [] : [];
    const displayText = ingredientSources.length > 0 ? stripIngredientSourceLines(item.text) : item.text;

    const renderActions = () => item.sender === 'ai' && !item.isStreaming ? (
<View style={styles.messageActions}>
                        {/* 복사 버튼은 긴 레시피 답변을 다른 곳에 옮기기 쉽게 해줍니다. */}
                        <TouchableOpacity
                            style={styles.actionIconButton}
                            onPress={() => {
                                const textToCopy = recipe ? recipeToPlainText(recipe) : (item.text || '');
                                if (Platform.OS === 'web') {
                                    // 브라우저가 복사를 막거나 Clipboard API가 없으면 조용히 끝내지 않고 직접 복사하도록 안내합니다.
                                    const writeText = navigator.clipboard?.writeText?.bind(navigator.clipboard);
                                    Promise.resolve()
                                        .then(() => {
                                            if (!writeText) throw new Error('clipboard unavailable');
                                            return writeText(textToCopy);
                                        })
                                        .then(() => {
                                            setCopiedMessageId(item.id);
                                            setTimeout(() => setCopiedMessageId(null), 2000);
                                        })
                                        .catch(() => {
                                            window.alert('복사하지 못했어요\n\n브라우저가 복사를 허용하지 않았어요. 답변을 드래그해 직접 복사해 주세요.');
                                        });
                                } else {
                                    // 앱에는 클립보드 모듈이 없어 예전에는 복사하지 않고 "복사 완료"만 띄웠습니다.
                                    // 대신 시스템 공유 창을 엽니다(공유 창의 "복사"로 클립보드에 넣을 수 있음).
                                    Share.share({ message: textToCopy }).catch(() => {
                                        Alert.alert('공유하지 못했어요', '잠시 후 다시 시도해 주세요.');
                                    });
                                }
                            }}
                            accessibilityRole="button"
                            accessibilityLabel={copiedMessageId === item.id ? '답변 복사됨' : Platform.OS === 'web' ? '답변 복사' : '답변 공유·복사'}
                        >
                            <Ionicons
                                name={copiedMessageId === item.id ? "checkmark-circle" : "copy-outline"}
                                size={16}
                                color={copiedMessageId === item.id ? colors.success : colors.textTertiary}
                            />
                        </TouchableOpacity>

                        {/* TTS 버튼은 화면을 계속 보지 않아도 조리 중 답변을 들을 수 있게 합니다. */}
                        <TouchableOpacity
                            style={styles.actionIconButton}
                            onPress={() => speak(recipe ? recipeToPlainText(recipe, false) : item.text, item.id)}
                            accessibilityRole="button"
                            accessibilityLabel={speakingMessageId === item.id ? '답변 읽기 중지' : '답변 소리 내어 읽기'}
                        >
                            <Ionicons
                                name={speakingMessageId === item.id ? "volume-high" : "volume-medium-outline"}
                                size={16}
                                color={speakingMessageId === item.id ? colors.primary : colors.textTertiary}
                            />
                        </TouchableOpacity>

                        {openVoiceCooking && recipe?.cardId && recipe.steps?.length > 0 && (
                            <TouchableOpacity style={styles.addToPlanButton} accessibilityRole="button" accessibilityLabel="실시간 음성 요리"
                                onPress={() => openVoiceCooking(recipe.cardId)}>
                                <Ionicons name="mic-outline" size={16} color={colors.action} />
                                <Text style={styles.addToPlanText}>실시간 음성 요리</Text>
                            </TouchableOpacity>
                        )}

                        {/* 식단 추가는 사용자 데이터 저장이 필요하므로 로그인 상태에서만 보여줍니다.
                            레시피를 막은 답변·일반 대화처럼 레시피가 없는 답변에는 기록할 메뉴가 없어 보이지 않습니다(2026-11-12 베타). */}
                        {isLoggedIn && recipe && (
                            <TouchableOpacity
                                style={[styles.addToPlanButton, item.isMealSaved && styles.addToPlanButtonSaved]}
                                accessibilityRole="button"
                                accessibilityLabel={item.isMealSaved ? '식사 기록에 저장됨' : '식사 기록에 추가'}
                                onPress={() => openPlanModal(item)}
                                disabled={item.isMealSaved}
                            >
                                <Ionicons
                                    name={item.isMealSaved ? "checkmark-circle" : "calendar-outline"}
                                    size={14}
                                    color={item.isMealSaved ? colors.success : colors.secondary}
                                />
                                <Text style={[styles.addToPlanText, item.isMealSaved && styles.addToPlanTextSaved]}>
                                    {item.isMealSaved ? '저장됨' : '식사 기록에 추가'}
                                </Text>
                            </TouchableOpacity>
                        )}

                        {/* 내 레시피 저장은 서버가 저장해 둔 카드(cardId)가 있을 때만 됩니다. 글자에서 읽어 낸 카드나
                            저장에 실패한 카드는 원본을 보증할 수 없어 저장할 수 없다고 알려 줍니다. */}
                        {isLoggedIn && recipe && (recipe.cardId ? (
                            <TouchableOpacity
                                style={[styles.addToPlanButton, item.isRecipeSaved && styles.addToPlanButtonSaved]}
                                onPress={() => saveToMyRecipes(item, recipe.cardId)}
                                disabled={item.isRecipeSaved || savingRecipeId != null}
                                accessibilityRole="button"
                                accessibilityLabel={item.isRecipeSaved ? '내 레시피에 저장됨' : '내 레시피에 저장'}
                            >
                                {savingRecipeId === item.id ? (
                                    <ActivityIndicator size="small" color={colors.secondary} />
                                ) : (
                                    <Ionicons
                                        name={item.isRecipeSaved ? "bookmark" : "bookmark-outline"}
                                        size={14}
                                        color={item.isRecipeSaved ? colors.success : colors.secondary}
                                    />
                                )}
                                <Text style={[styles.addToPlanText, item.isRecipeSaved && styles.addToPlanTextSaved]}>
                                    {item.isRecipeSaved ? '내 레시피에 저장됨' : '내 레시피에 저장'}
                                </Text>
                            </TouchableOpacity>
                        ) : (
                            <View style={styles.addToPlanButton} accessibilityRole="text">
                                <Ionicons name="bookmark-outline" size={14} color={colors.disabledText} />
                                <Text style={[styles.addToPlanText, { color: colors.disabledText }]}>저장할 수 없는 레시피</Text>
                            </View>
                        ))}
                    </View>
    ) : null;

    return (
        <Animated.View
            style={[
                styles.messageBubble,
                item.sender === 'user' ? styles.userBubble : styles.aiBubble,
                { opacity: opacityAnim, transform: [{ scale: scaleAnim }, { scale: isHovered }] }
            ]}
            {...(Platform.OS === 'web' ? { onMouseEnter: handleMouseEnter, onMouseLeave: handleMouseLeave } : {})}
        >

            <View style={[
                styles.messageContent,
                item.sender === 'ai' && styles.aiMessageContent,
            ]}>
                {recipe ? <RecipeReply recipe={recipe} /> : item.sender === 'ai' ? (
                    <ChatMarkdown text={displayText} partial={item.isStreaming} />
                ) : <Text selectable style={[styles.messageText, styles.userText]}>{displayText}</Text>}
                {recipe && item.personalization && (
                    <RecipeBasis basis={item.personalization} showSetup={showSetup} onNavigate={onNavigate} />
                )}
                {ingredientSources.length > 0 && (
                    <IngredientSourceList items={ingredientSources} sourceLabel={item.ingredientInfo.sourceLabel} />
                )}
                {item.sender === 'user' && item.interrupted && (
                    <Text style={styles.interruptedLabel}>멈춤 · 다음 메시지와 함께 답해요</Text>
                )}
                {editStopped && (
                    <TouchableOpacity accessibilityRole="button" accessibilityLabel="멈춘 질문 수정"
                        style={styles.editStopped} onPress={() => editStopped(item.id)}>
                        <Ionicons name="create-outline" size={14} color={colors.action} />
                        <Text style={styles.editStoppedText}>질문 수정</Text>
                    </TouchableOpacity>
                )}
                {item.sender === 'user' && item.sendFailure && (
                    <Text accessibilityRole="alert" style={styles.interruptedLabel}>{item.sendFailure}</Text>
                )}

                {renderActions()}
            </View>
        </Animated.View>
    );
};

/**
 * 채팅 화면 본체입니다.
 * messages/healthProfile은 부모(AppNavigator)가 가진 상태이며, 식단 저장 성공을 부모에 알립니다.
 */
// active: 다른 탭을 보는 동안에도 대화·입력·기다리는 답을 잃지 않도록 부모가 이 화면을 숨겨 둔 채 유지합니다. 숨겨진 동안에는 덮는 창을 띄우지 않습니다.
// pendingPrompt: 다른 화면(식사 기록 등)이 넘긴 질문. 보내지는 않고 새 대화 입력창에 채워 사용자가 고쳐 보낼 수 있게 합니다.
export default function ChatScreen({ messages, setMessages, healthProfile, onMealSaved, isSidebarOpen, desktopHistoryOpen = true, onCollapseDesktopHistory, onToggleSidebar, onLoginPress, onNavigate, onCloseSidebar, newChatRequested = false, onNewChatHandled, guestDraft, pendingPrompt = null, onPromptHandled, active = true, webMode = false }) {
    const { width } = useWindowDimensions();
    const wide = width >= 768;
    const compactChat = width - (wide && desktopHistoryOpen ? 260 : 0) < 600;
    const { isLoggedIn, user, token, loading: authLoading, requestGeneration, isCurrentSession } = useAuth();
    const [voiceCookingAvailable, setVoiceCookingAvailable] = useState(false);
    const [voiceMode, setVoiceMode] = useState(null);
    const [voiceDraft, setVoiceDraft] = useState('');
    const [streamReply, setStreamReply] = useState(null);
    // 한 번에 도착한 답과 그 질문의 ID. 글이 흘러나온 답은 끝을 따라 읽고 있었으므로 비워 둡니다.
    const replyAnchorRef = useRef(null);
    const scrollSettleUntilRef = useRef(0);
    const chatVoiceOpen = active && voiceCookingAvailable && voiceMode?.cardId === null;
    const closeVoiceMode = () => {
        setVoiceMode(null);
        setVoiceDraft('');
    };
    useEffect(() => {
        closeVoiceMode();
        setVoiceCookingAvailable(false);
    }, [active, requestGeneration]);
    useEffect(() => {
        if (!active || !token || user?.grade !== 'PLUS' || Platform.OS !== 'web' || !supportsCookingVoice()) {
            setVoiceCookingAvailable(false);
            closeVoiceMode();
            return;
        }
        const controller = new AbortController();
        axios.get(`${config.API_BASE_URL}/voice-cooking/status`, {
            signal: controller.signal, _salusAuthGeneration: requestGeneration, timeout: 10000,
        }).then(({ data }) => {
            if (controller.signal.aborted) return;
            setVoiceCookingAvailable(data.available === true);
            if (data.available !== true) closeVoiceMode();
        }).catch(() => {});
        return () => controller.abort();
    }, [active, token, user?.grade, requestGeneration]);
    const latestRequestGeneration = useRef(requestGeneration);
    latestRequestGeneration.current = requestGeneration;
    const [composer, setComposer] = useState(createChatComposer);
    const { sessionId: chatSessionId } = composer;
    const inputText = composer.drafts.get(chatSessionId) ?? '';
    useLayoutEffect(() => {
        if (!isLoggedIn && !authLoading) guestDraft?.update(inputText);
    }, [inputText, guestDraft, isLoggedIn, authLoading]);
    const writeDraft = (sessionId, change) => setComposer(current => updateChatDraft(current, sessionId, change));
    const setInputText = change => writeDraft(chatSessionId, change);
    const setChatSessionId = sessionId => setComposer(current => ({ ...current, sessionId }));
    const [composerFocused, setComposerFocused] = useState(false);
    const [inputHeight, setInputHeight] = useState(Platform.OS === 'web' ? 26 : 36);

    useEffect(() => {
        if (!inputText) {
            setInputHeight(Platform.OS === 'web' ? 26 : 36);
        }
    }, [inputText]);

    const [loading, setLoading] = useState(false);
    // 오늘 남은 새 요리 찾기 횟수. 화면을 열 때와 답변이 끝날 때 다시 읽고, 읽지 못하면 안내를 숨깁니다.
    // 게스트는 질문을 보내기 전에 저장소 ID를 새로 만들지 않도록 첫 질문 뒤에만 읽습니다.
    const [searchUsage, setSearchUsage] = useState(null);
    useEffect(() => {
        if (!active || authLoading || loading) return undefined;
        if (!token && !messages.some(message => message.sender === 'user')) {
            setSearchUsage(null);
            return undefined;
        }
        const controller = new AbortController();
        const read = async () => {
            const guestId = token ? null : await getGuestSearchId();
            if (controller.signal.aborted || (!token && !guestId)) return null;
            const { data } = await getSearchUsage(token, requestGeneration, guestId, controller.signal);
            return searchUsageText(data);
        };
        read().catch(() => null).then(text => {
            if (!controller.signal.aborted) setSearchUsage(text);
        });
        return () => controller.abort();
    }, [active, authLoading, loading, token, user?.grade, requestGeneration]);
    // 답변 진행 단계("웹에서 레시피를 검색하고 있어요" 등)와 경과 시간(초). 서버가 알려 주는 실제 단계를 보여 줍니다.
    const [progressStage, setProgressStage] = useState(null);
    const [elapsedSeconds, setElapsedSeconds] = useState(0);
    const progressTimerRef = useRef(null);
    const [chatSessions, setChatSessions] = useState([]);
    // 대화 목록 상태: 불러오지 못한 목록을 "저장된 대화 없음"으로 보여 주지 않기 위해 구분합니다.
    const [sessionsStatus, setSessionsStatus] = useState('loading'); // 'loading' | 'ready' | 'error'
    const [loadingSessionId, setLoadingSessionId] = useState(null);
    const [sessionLoadFailureId, setSessionLoadFailureId] = useState(null);
    // 대화 불러오기 요청 번호. 메시지 전송 등으로 requestSeq가 바뀌어도 가장 최근 불러오기가 끝나면 로딩 표시를 지웁니다.
    const loadSessionSeqRef = useRef(0);
    const cookingFeedbackInFlight = useRef(new Set());
    const inputRef = useRef(null);
    const [renameModalVisible, setRenameModalVisible] = useState(false);
    const [editingSession, setEditingSession] = useState(null);
    const [editingSessionTitle, setEditingSessionTitle] = useState('');
    // authEpochRef: 로그인 사용자가 바뀔 때마다 증가하는 번호
    // requestSeqRef: 메시지 전송/새 대화/세션 삭제 때마다 증가하는 번호
    // 응답이 도착했을 때 두 번호가 요청 시점과 다르면 오래된 응답으로 보고 버립니다.
    const flatListRef = useRef(null);
    const authEpochRef = useRef(0);
    const requestSeqRef = useRef(0);
    // 진행 중인 답변 요청(멈춤용): 브라우저 요청을 끊는 AbortController와 서버에 알릴 요청 ID
    const activeRequestRef = useRef(null);
    // 답을 멈춘 직전 요청의 진행 ID. 대화방 ID를 아직 모를 때(첫 답변을 멈춤) 다음 메시지를 그 요청이 만든 방으로 잇습니다.
    const resumeProgressIdRef = useRef(null);
    // 보고 있는 대화가 바뀔 때마다(대화방 열기·새 대화) 올리는 번호. 늦게 온 멈춤 응답이 다른 대화의 방 ID를 바꾸지 않게 합니다.
    const chatViewRef = useRef(0);

    // 식단 추가 모달
    const [modalVisible, setModalVisible] = useState(false);
    const [selectedMessageId, setSelectedMessageId] = useState(null);
    const [selectedRecipeToAdd, setSelectedRecipeToAdd] = useState(null);
    const [targetDate, setTargetDate] = useState(new Date());
    const [targetMealType, setTargetMealType] = useState('lunch');
    const [recipeDetails, setRecipeDetails] = useState({ title: '', fullText: '' });
    const [mealSaving, setMealSaving] = useState(false);
    const [mealSaveError, setMealSaveError] = useState(null);
    const mealSaveRequest = useRef(null);
    // 이미 채워진 끼니를 바꾸기 전 확인 문구입니다. 날짜·끼니·메뉴가 바뀌면 다시 확인합니다.
    const [mealReplaceNotice, setMealReplaceNotice] = useState(null);
    useEffect(() => { setMealReplaceNotice(null); }, [targetDate, targetMealType, selectedRecipeToAdd]);

    // 음성 읽기(TTS) 상태
    const [speakingMessageId, setSpeakingMessageId] = useState(null);
    const [bestVoice, setBestVoice] = useState(null);

    // 복사 상태
    const [copiedMessageId, setCopiedMessageId] = useState(null);
    // 내 레시피에 저장 중인 메시지(버튼 연타 방지). 서버도 같은 카드는 한 번만 저장합니다.
    const savingCard = useRef(null);
    const [savingRecipeId, setSavingRecipeId] = useState(null);

    // 기기에서 사용할 수 있는 음성 목록 중 가장 좋은 한국어 음성을 한 번 찾아 둡니다.
    useEffect(() => {
        const findBestVoice = async () => {
            try {
                const voices = await Speech.getAvailableVoicesAsync();
                if (voices && voices.length > 0) {
                    // 한국어 음성만 필터링
                    const koVoices = voices.filter(v => v.language.includes('ko'));

                    if (koVoices.length > 0) {
                        // 가능하면 기기에서 제공하는 고품질 한국어 음성을 우선 사용합니다.
                        const premiumVoice = koVoices.find(v =>
                            v.identifier.toLowerCase().includes('siri') ||
                            v.identifier.toLowerCase().includes('premium') ||
                            v.quality === Speech.VoiceQuality.Enhanced
                        );

                        setBestVoice(premiumVoice || koVoices[0]);
                    }
                }
            } catch (e) {
                debugLog("Voice fetch failed", describeError(e));
            }
        };

        findBestVoice();
    }, []);

    // 로그인 상태 변경 시 전체 초기화합니다.
    // 사용자 전환 직전에 도착한 AI 응답이 다른 사용자의 대화에 섞이지 않도록 epoch와 요청 번호를 올립니다.
    // 토큰은 조건에 넣지 않습니다. 같은 사용자의 토큰 자동 갱신(30분)만으로 대화가 지워지고 기다리던 답이 버려졌습니다
    // (2026-10-14 "삼겹살 배추찜 레시피" 대기 중 화면 초기화). 세션 목록은 아래 토큰 효과에서 다시 불러옵니다.
    useEffect(() => {
        authEpochRef.current += 1;
        requestSeqRef.current += 1;
        chatViewRef.current += 1;
        const active = activeRequestRef.current;
        activeRequestRef.current = null;
        active?.abortController.abort();
        setStreamReply(null);
        stopProgressPolling();
        resumeProgressIdRef.current = null;
        setLoading(false);
        setComposer(createChatComposer());
        setSessionLoadFailureId(null);
        setRenameModalVisible(false);
        setEditingSession(null);
        setEditingSessionTitle('');
        setModalVisible(false);
        setSelectedMessageId(null);
        setSelectedRecipeToAdd(null);
        setRecipeDetails({ title: '', fullText: '' });
        mealSaveRequest.current = null;
        setMealSaving(false);
        setMealSaveError(null);
        setSpeakingMessageId(null);
        setLoadingSessionId(null);
        Speech.stop();

        setChatSessions([]);
        setSessionsStatus('loading');
        setMessages([initialGreeting]);
    }, [isLoggedIn, user?.id, requestGeneration]);

    // 컴포넌트 마운트 및 토큰 준비 시 세션 목록 복원
    useEffect(() => {
        if (isLoggedIn && token) {
            fetchChatSessions();
        }
    }, [isLoggedIn, token, user?.id, requestGeneration]);

    // 내 대화 세션 목록을 불러옵니다. 실패해도 채팅은 계속 쓸 수 있고, 사이드바에 다시 시도를 보여 줍니다.
    // 다른 사용자로 바뀐 뒤 늦게 온 응답은 버립니다.
    const fetchChatSessions = async () => {
        if (!token) return;
        const fetchEpoch = authEpochRef.current;
        try {
            const response = await axios.get(`${config.API_BASE_URL}/chat/sessions`, {
                headers: { Authorization: `Bearer ${token}` }
            });
            if (fetchEpoch !== authEpochRef.current) return;
            if (!Array.isArray(response.data)) throw new Error('Invalid session list');
            setChatSessions(response.data);
            setSessionsStatus('ready');
        } catch (error) {
            if (fetchEpoch !== authEpochRef.current) return;
            debugLog('Failed to fetch chat sessions:', describeError(error));
            setSessionsStatus('error');
        }
    };

    // 다른 대화로 옮기거나 새 대화를 시작하면 기다리던 답은 이 화면과 상관없으므로 버리고, 서버 작업도 멈춥니다.
    // (멈춤 버튼과 달리 "멈춘 질문"으로 표시하지 않습니다. 그 질문은 원래 대화방에 저장되어 있습니다.)
    const abandonActiveRequest = () => {
        chatViewRef.current += 1;
        resumeProgressIdRef.current = null;
        const active = activeRequestRef.current;
        if (!active) return;
        activeRequestRef.current = null;
        active.abortController.abort();
        setStreamReply(null);
        axios.post(`${config.API_BASE_URL}/chat/cancel/${active.progressId}`, null, {
            timeout: 5000, _salusAuthGeneration: active.requestGeneration,
        })
            .catch(() => {});
        stopProgressPolling();
        setLoading(false);
    };

    // 선택한 세션의 메시지를 불러와 화면 메시지 형식({ id, text, sender })으로 바꿉니다.
    // A 대화의 답을 기다리다 B 대화를 열면 A의 답이 B 화면에 들어오고 대화방 ID도 A로 돌아갔습니다(2026-10-17 리뷰).
    // 그래서 여는 순간 요청 번호를 올리고, 불러온 결과도 그사이 다른 대화를 고르지 않았을 때만 반영합니다.
    const loadChatSession = async (sessionId) => {
        if (!token) return;
        closeVoiceMode();
        abandonActiveRequest();
        const loadSeq = requestSeqRef.current + 1;
        requestSeqRef.current = loadSeq;
        const loadEpoch = authEpochRef.current;
        const loadToken = loadSessionSeqRef.current + 1;
        loadSessionSeqRef.current = loadToken;
        const isCurrentLoad = () => loadSeq === requestSeqRef.current && loadEpoch === authEpochRef.current
            && requestGeneration === latestRequestGeneration.current;
        setSessionLoadFailureId(null);
        setLoadingSessionId(sessionId);
        try {
            const response = await axios.get(`${config.API_BASE_URL}/chat/sessions/${sessionId}/messages`, {
                headers: { Authorization: `Bearer ${token}` },
                _salusAuthGeneration: requestGeneration,
            });
            if (!isCurrentLoad()) {
                return;
            }
            // 서버가 저장한 레시피 카드(recipe)가 있으면 그대로 쓰고, 카드 없이 저장된 예전 메시지는 지금처럼 글자에서 카드를 읽습니다.
            const loadedMessages = (response.data || []).map((msg, index) => ({
                id: `${sessionId}-${index}-${Date.now()}`,
                text: msg.content,
                sender: msg.role === 'user' ? 'user' : 'ai',
                ...(msg.role !== 'user' && msg.recipe ? { recipe: msg.recipe } : {}),
                cookingFeedbackProposalId: msg.cookingFeedbackProposalId || undefined,
                cookingFeedbackCanSaveCooked: msg.cookingFeedbackCanSaveCooked,
                cookingFeedbackBusy: cookingFeedbackInFlight.current.has(msg.cookingFeedbackProposalId),
            }));
            setChatSessionId(sessionId);
            setMessages(loadedMessages);
        } catch (error) {
            if (isAuthError(error)) return;
            if (!isCurrentLoad()) return;
            debugLog('Failed to load chat session:', describeError(error));
            setSessionLoadFailureId(sessionId);
        } finally {
            if (loadToken === loadSessionSeqRef.current) setLoadingSessionId(null);
        }
    };

    // 새 대화 시작. 진행 중인 요청의 응답이 새 대화에 끼어들지 않도록 요청 번호를 올립니다.
    const startNewChat = () => {
        closeVoiceMode();
        abandonActiveRequest();
        requestSeqRef.current += 1;
        setLoadingSessionId(null);
        setSessionLoadFailureId(null);
        setChatSessionId(null);
        setMessages([initialGreeting]);
        setLoading(false);
        // 새 대화 전환 시 이전 세션 목록을 최신 상태로 갱신
        if (isLoggedIn) {
            fetchChatSessions();
        }
    };

    // 대화 제목 수정 모달을 엽니다.
    const openRenameSession = (session) => {
        setEditingSession(session);
        setEditingSessionTitle(session.title || '');
        setRenameModalVisible(true);
    };

    // 제목을 서버에 저장하고 세션 목록에서 해당 항목만 교체합니다.
    const confirmRenameSession = async () => {
        const title = editingSessionTitle.trim();
        if (!editingSession || !title) {
            Alert.alert('확인 필요', '대화 제목을 입력해 주세요.');
            return;
        }

        try {
            const response = await axios.patch(
                `${config.API_BASE_URL}/chat/sessions/${editingSession.id}`,
                { title },
                { headers: token ? { Authorization: `Bearer ${token}` } : {} }
            );
            const updatedSession = response.data;
            setChatSessions(prev => prev.map(session =>
                session.id === updatedSession.id ? updatedSession : session
            ));
            setRenameModalVisible(false);
            setEditingSession(null);
            setEditingSessionTitle('');
        } catch (error) {
            if (isAuthError(error)) return;
            Alert.alert('오류', getErrorMessage(error, '대화 제목을 수정하지 못했습니다.'));
        }
    };

    // 대화 삭제 확인(웹은 브라우저 confirm, 앱은 Alert)
    const confirmDeleteSession = (session) => {
        if (Platform.OS === 'web' && typeof window !== 'undefined') {
            const confirmed = window.confirm(`'${session.title || '대화'}' 대화를 삭제할까요?`);
            if (confirmed) {
                deleteSession(session);
            }
            return;
        }

        Alert.alert(
            '대화 삭제',
            `'${session.title || '대화'}' 대화를 삭제할까요?`,
            [
                { text: '취소', style: 'cancel' },
                {
                    text: '삭제',
                    style: 'destructive',
                    onPress: () => deleteSession(session),
                },
            ]
        );
    };

    // 대화를 삭제하고, 보고 있던 대화였다면 새 대화로 전환합니다.
    const deleteSession = async (session) => {
        const viewAtDeletion = chatViewRef.current;
        try {
            await axios.delete(`${config.API_BASE_URL}/chat/sessions/${session.id}`, {
                headers: token ? { Authorization: `Bearer ${token}` } : {},
                _salusAuthGeneration: requestGeneration,
            });
            if (requestGeneration !== latestRequestGeneration.current) return;
            writeDraft(session.id, '');
            setSessionLoadFailureId(id => id === session.id ? null : id);
            setChatSessions(prev => prev.filter(item => item.id !== session.id));
            if (chatSessionId === session.id && viewAtDeletion === chatViewRef.current) {
                startNewChat();
            }
            await fetchChatSessions();
        } catch (error) {
            if (isAuthError(error)) return;
            Alert.alert('오류', getErrorMessage(error, '대화를 삭제하지 못했습니다.'));
        }
    };


    /**
     * 메시지를 보내고 AI 답변을 받아 화면에 추가합니다.
     * text를 넘기면 그 문장을, 아니면 입력창 내용을 보냅니다.
     * 요청 시점의 authEpoch/requestSeq를 저장해 두었다가, 응답 도착 시 값이 바뀌었으면 그 응답을 버립니다.
     */
    const sendMessage = async (text = null, { voiceSignal, onVoiceDelta } = {}) => {
        const messageText = typeof text === 'string' ? text : inputText;
        if (authLoading || !messageText.trim() || voiceSignal?.aborted) return;

        // 진행 조회·취소에 쓰는 ID는 암호학적 난수로 만듭니다.
        // getRandomValues는 개발용 HTTP 웹에서도 사용할 수 있습니다.
        let progressId;
        try {
            const randomBytes = Crypto.getRandomValues(new Uint8Array(16));
            progressId = `chat-${Array.from(randomBytes, byte => byte.toString(16).padStart(2, '0')).join('')}`;
        } catch {
            Alert.alert('메시지를 보내지 못했어요', '브라우저에서 보안 난수를 사용할 수 없어요. 페이지를 다시 열어 주세요.');
            return;
        }

        // 답을 기다리는 중에 새 메시지를 보내면 지금 답을 멈추고 새 메시지와 합쳐 다시 묻습니다(Claude·ChatGPT처럼).
        const interruptedNow = loading ? stopGeneration() : null;
        // 마지막 AI 답 뒤에 멈춘 질문들은 이번 메시지와 함께 보내 하나의 요청으로 이해하게 합니다.
        const interruptedMessages = pendingInterruptedTexts(messages, interruptedNow);

        const requestEpoch = authEpochRef.current;
        const requestSeq = requestSeqRef.current + 1;
        requestSeqRef.current = requestSeq;

        const isCurrentView = () => requestEpoch === authEpochRef.current && requestSeq === requestSeqRef.current;
        const isCurrentSend = () => isCurrentView() && requestGeneration === latestRequestGeneration.current;
        // 화면에는 먼저 사용자 메시지를 반영해 응답 대기 상태를 자연스럽게 보여줍니다.
        // 실제 저장과 세션 관리는 백엔드가 담당하고, 프론트는 sessionId를 받아 이어 붙입니다.
        const userMessage = { id: progressId, text: messageText, sender: 'user' };
        replyAnchorRef.current = null;
        setMessages(prev => {
            const last = prev[prev.length - 1];
            return last?.sendFailure && last.text === messageText
                ? [...prev.slice(0, -1), userMessage] : [...prev, userMessage];
        });
        if (!voiceSignal) setInputText('');
        setLoading(true);

        // 같은 ID로 서버의 진행 단계를 1초마다 물어봅니다.
        const abortController = new AbortController();
        const active = { abortController, progressId, userMessageId: userMessage.id, requestGeneration };
        const replyId = `${progressId}-reply`;
        activeRequestRef.current = active;
        const stopVoiceRequest = () => {
            if (activeRequestRef.current === active) stopGeneration();
        };
        voiceSignal?.addEventListener('abort', stopVoiceRequest, { once: true });
        startProgressPolling(active);

        try {
            // AI 컨텍스트에는 최근 대화와 건강 프로필만 압축해서 보냅니다.
            // 전체 대화를 계속 보내면 prompt가 길어지고, 알레르기 같은 중요한 정보가 묻힐 수 있습니다.
            const history = messages.filter(msg => !msg.interrupted && !msg.sendFailure && msg.id !== interruptedNow).slice(-10).map(msg => ({
                role: msg.sender === 'user' ? 'user' : 'model',
                content: msg.text
            }));
            const healthProfilePayload = buildHealthProfilePayload(healthProfile);

            debugLog('[DEBUG] Sending to AI:', {
                messageLength: messageText.trim().length,
                healthProfileIncluded: Object.values(healthProfilePayload).some(values => values.length > 0)
            });

            const guestSearchId = token ? null : await getGuestSearchId();
            if (abortController.signal.aborted || !isCurrentSend()) return;

            let replyWasLive = false;
            const stream = Platform.OS === 'web' ? createChatStream(delta => {
                if (!isCurrentSend() || abortController.signal.aborted) return;
                replyWasLive = true;
                setStreamReply(current => ({
                    id: replyId, sender: 'ai', isStreaming: true,
                    text: (current?.id === replyId ? current.text : '') + delta,
                }));
                onVoiceDelta?.(delta);
            }) : null;
            const response = await axios.post(
                `${config.API_BASE_URL}/chat/message`,
                {
                    sessionId: chatSessionId,
                    message: messageText,
                    history: history,
                    healthProfile: healthProfilePayload,
                    ...(interruptedMessages.length ? { interruptedMessages } : {}),
                    ...(!chatSessionId && resumeProgressIdRef.current ? { resumeProgressId: resumeProgressIdRef.current } : {}),
                },
                {
                    headers: {
                        ...(token ? { Authorization: `Bearer ${token}` } : {}),
                        'X-Request-Id': progressId,
                        ...(stream ? { 'X-Salus-Chat-Stream': '1', Accept: 'text/event-stream, application/json' } : {}),
                        ...(guestSearchId ? { 'X-Salus-Guest-Id': guestSearchId } : {}),
                    },
                    signal: abortController.signal,
                    _salusAuthGeneration: requestGeneration,
                    ...(stream ? {
                        responseType: 'text',
                        transformResponse: [parseChatHttpBody],
                        onDownloadProgress: ({ event }) => {
                            const xhr = event?.target;
                            if (xhr?.status === 200 && xhr.getResponseHeader('Content-Type')?.includes('text/event-stream')) {
                                stream.read(xhr.responseText);
                            }
                        },
                    } : {}),
                }
            );

            debugLog('[DEBUG] AI Response received');

            if (!isCurrentSend()) {
                // 요청 중에 로그아웃, 새 대화, 세션 삭제가 일어나면 예전 응답은 버립니다.
                // 느린 AI 응답이 뒤늦게 도착해 현재 화면을 덮어쓰는 race condition을 막기 위해서입니다.
                debugLog('[DEBUG] Chat state changed during request. Discarding AI response.');
                return;
            }

            // 서버 응답 예: { reply, sessionId, recipe(레시피일 때), mealSaved(대화 중 식단 저장이 처리됐을 때) }
            const streamed = Boolean(stream && response.headers?.['content-type']?.includes('text/event-stream'));
            if (streamed) response.data = stream.finish(response.data);
            const replyText = response.data.reply.trim();
            if (response.data.sessionId) {
                resumeProgressIdRef.current = null;
                setComposer(current => attachChatSession(current, response.data.sessionId));
            }

            const aiMessage = {
                id: replyId,
                text: replyText,
                recipe: response.data.recipe,
                ingredientInfo: response.data.ingredientInfo || undefined,
                personalization: readPersonalization(response.data.personalization) || undefined,
                cookingFeedbackProposalId: response.data.cookingFeedbackProposalId || undefined,
                cookingFeedbackCanSaveCooked: response.data.cookingFeedbackCanSaveCooked,
                sender: 'ai',
                isMealSaved: Boolean(response.data.mealSaved),
            };

            replyAnchorRef.current = replyWasLive ? null : { questionId: userMessage.id, replyId };
            const spokenRecipe = voiceSignal ? aiMessage.recipe || parseRecipeFromText(replyText) : null;
            setMessages(prev => {
                const nextMessages = response.data.mealSaved ? markLatestAiRecipeSaved(prev) : prev;
                return [...nextMessages, aiMessage];
            });
            setStreamReply(current => current?.id === replyId ? null : current);
            if (response.data.mealSaved) onMealSaved();

            if (isLoggedIn) {
                fetchChatSessions();
            }
            return voiceSignal
                ? { text: spokenRecipe ? recipeToPlainText(spokenRecipe, false) : replyText }
                : replyText;

        } catch (error) {
            // 사용자가 멈춘 요청은 오류가 아닙니다. 화면 정리는 stopGeneration이 이미 했습니다.
            if (axios.isCancel(error) || error?.code === 'ERR_CANCELED') {
                return;
            }
            debugLog('Chat response failed:', describeError(error));
            if (isCurrentSend()) {
                const sendFailure = error?.request && !error?.response
                    ? '연결이 끊겨 답변을 확인하지 못했어요.'
                    : getErrorMessage(error, '답변을 받지 못했어요. 질문을 다시 확인해 주세요.');
                setMessages(prev => prev.map(message => message.id === userMessage.id ? { ...message, sendFailure } : message));
                if (voiceSignal) throw error;
                setComposer(current =>
                    updateChatDraft(current, current.sessionId, draft => draft.trim() ? draft : messageText));
            }
        } finally {
            setStreamReply(current => current?.id === replyId ? null : current);
            voiceSignal?.removeEventListener('abort', stopVoiceRequest);
            if (activeRequestRef.current?.progressId === progressId) {
                activeRequestRef.current = null;
                stopProgressPolling();
            }
            if (isCurrentView()) {
                setLoading(false);
            }
        }
    };

    /**
     * 답을 기다리는 중에 멈춥니다. 브라우저 요청을 끊고, 서버에도 알려 Ollama 생성을 멈추게 합니다
     * (화면에서만 끊으면 서버는 버려진 답을 계속 만들고 다음 질문이 그 뒤에서 기다립니다).
     * 멈춘 질문에는 "멈춤" 표시를 붙여 두고, 다음에 보내는 메시지와 함께 서버에 보냅니다.
     * @returns 멈춘 사용자 메시지 ID(없으면 null)
     */
    const stopGeneration = () => {
        const active = activeRequestRef.current;
        if (!active) return null;
        activeRequestRef.current = null;
        active.abortController.abort();
        setStreamReply(null);
        resumeProgressIdRef.current = active.progressId;
        const viewAtStop = chatViewRef.current;
        axios.post(`${config.API_BASE_URL}/chat/cancel/${active.progressId}`, null, {
            timeout: 5000, _salusAuthGeneration: active.requestGeneration,
        })
            .then(response => {
                // 첫 답변을 멈춰도 서버가 만든 대화방 ID를 받아 둡니다(그사이 다른 대화로 옮겼으면 무시).
                const sessionId = response?.data?.sessionId;
                if (sessionId && viewAtStop === chatViewRef.current) {
                    setComposer(current => attachChatSession(current, sessionId, true));
                }
            })
            .catch(() => {}); // 서버 알림이 실패해도 화면은 이미 멈췄습니다. 서버 처리는 시간 제한으로 끝납니다.
        setMessages(prev => prev.map(message =>
            message.id === active.userMessageId ? { ...message, interrupted: true } : message
        ));
        stopProgressPolling();
        setLoading(false);
        return active.userMessageId;
    };

    // 진행 단계 조회를 시작합니다. 경과 시간은 서버 응답과 상관없이 화면에서 1초씩 올립니다.
    const startProgressPolling = (active) => {
        stopProgressPolling();
        const { progressId, requestGeneration } = active;
        const startedAt = Date.now();
        let polling = false;
        setProgressStage(null);
        setElapsedSeconds(0);
        progressTimerRef.current = setInterval(() => {
            if (activeRequestRef.current !== active || requestGeneration !== latestRequestGeneration.current) return;
            setElapsedSeconds(Math.floor((Date.now() - startedAt) / 1000));
            if (polling) return;
            polling = true;
            axios.get(`${config.API_BASE_URL}/chat/progress/${progressId}`, {
                timeout: 3000, signal: active.abortController.signal, _salusAuthGeneration: requestGeneration,
            })
                .then(response => {
                    if (activeRequestRef.current === active && requestGeneration === latestRequestGeneration.current && response.data?.stage) {
                        setProgressStage(response.data.stage);
                    }
                })
                .catch(() => {})
                .finally(() => { polling = false; });
        }, 1000);
    };

    const stopProgressPolling = () => {
        if (progressTimerRef.current) {
            clearInterval(progressTimerRef.current);
            progressTimerRef.current = null;
        }
        setProgressStage(null);
        setElapsedSeconds(0);
    };

    // 화면을 떠나면 진행 조회를 멈춥니다.
    useEffect(() => () => {
        const active = activeRequestRef.current;
        activeRequestRef.current = null;
        active?.abortController.abort();
        requestSeqRef.current += 1;
        if (progressTimerRef.current) {
            clearInterval(progressTimerRef.current);
        }
    }, []);

    // 웹: Enter는 전송, Shift+Enter는 줄바꿈
    const handleKeyPress = (e) => {
        if (Platform.OS === 'web') {
            // IME 조합 중이면 전송 방지 (중복 전송 버그 해결)
            if (e.nativeEvent.isComposing) return;

            if (e.nativeEvent.key === 'Enter' && !e.nativeEvent.shiftKey) {
                e.preventDefault();
                sendMessage();
            }
        }
    };

    // 메시지가 추가되면 목록 끝으로 스크롤합니다. 한 번에 도착한 답은 그 질문을 화면 맨 위로 올립니다.
    // 답이 짧으면 목록 끝에서 멈춰 전체가 보이고, 길면 119 안내 같은 첫 줄부터 읽을 수 있습니다.
    const scrollToLatest = () => {
        const animated = !chatVoiceOpen;
        // 그 답 뒤에 다른 메시지(요리 피드백 확인 등)가 붙으면 질문으로 되돌아가지 않고 끝을 보여 줍니다.
        const target = !chatVoiceOpen && messages[messages.length - 1]?.id === replyAnchorRef.current?.replyId
            ? replyAnchorRef.current : null;
        const anchor = target
            ? messages.filter(message => message.id !== initialGreeting.id).findIndex(message => message.id === target.questionId) : -1;
        if (anchor >= 0) flatListRef.current?.scrollToIndex({ index: anchor, animated });
        else flatListRef.current?.scrollToEnd({ animated });
    };
    // 새 메시지의 높이는 화면에 그려진 뒤에야 정해지므로 잠깐 동안만 다시 맞춥니다.
    // 계속 맞추면 사용자가 지난 대화를 보거나 카드를 펼칠 때 화면이 끌려갑니다.
    const keepLatestInView = () => {
        if (chatVoiceOpen || Date.now() < scrollSettleUntilRef.current) scrollToLatest();
    };
    const lastMessage = messages[messages.length - 1];
    const lastMessageState = `${lastMessage?.id}:${Boolean(lastMessage?.interrupted)}:${Boolean(lastMessage?.sendFailure)}`;
    useEffect(() => {
        scrollSettleUntilRef.current = Date.now() + 800;
        scrollToLatest();
    }, [lastMessageState, streamReply, voiceDraft, chatVoiceOpen]);

    // 음성 읽기(TTS) 토글. 같은 메시지를 다시 누르면 멈추고, 다른 메시지를 누르면 이전 읽기를 멈춘 뒤 새로 읽습니다.
    const speak = (text, id) => {
        if (!isLoggedIn) {
            Alert.alert("멤버십 기능", "음성 듣기 기능은 로그인 후 이용 가능합니다.");
            return;
        }

        if (speakingMessageId === id) {
            Speech.stop();
            setSpeakingMessageId(null);
        } else {
            Speech.stop();
            setSpeakingMessageId(id);

            const cleanText = formatSpokenReply(text).replace(/[\u{1F600}-\u{1F64F}\u{1F300}-\u{1F5FF}\u{1F680}-\u{1F6FF}\u{1F1E0}-\u{1F1FF}\u{2600}-\u{26FF}\u{2700}-\u{27BF}]/gu, '');

            const options = {
                language: 'ko-KR',
                onDone: () => setSpeakingMessageId(null),
                onStopped: () => setSpeakingMessageId(null),
                rate: 0.9,
                pitch: 1.0,
            };

            if (bestVoice) {
                options.voice = bestVoice.identifier;
            }

            Speech.speak(cleanText || text, options);
        }
    };

    // 대화 중 식단 저장이 처리된 경우, 아직 저장 표시가 없는 가장 최근 AI 메시지에 "저장됨" 표시를 합니다.
    const markLatestAiRecipeSaved = (messageList) => {
        const latestRecipeIndex = [...messageList]
            .map((message, index) => ({ message, index }))
            .reverse()
            .find(({ message }) => message.sender === 'ai' && !message.isMealSaved)?.index;

        if (latestRecipeIndex === undefined) {
            return messageList;
        }

        return messageList.map((message, index) =>
            index === latestRecipeIndex ? { ...message, isMealSaved: true } : message
        );
    };

    // "식단에 추가" 모달을 엽니다. 메뉴 이름은 레시피 제목(없으면 첫 줄)을 30자 이내로 줄여 기본값으로 넣습니다.
    const openPlanModal = (message) => {
        const text = message.text;
        const recipe = message.recipe || parseRecipeFromText(text);
        // 레시피 제목 추출
        const lines = text.split('\n');
        let title = recipe?.title || lines[0].replace(/\*\*/g, '').replace(/제목: /g, '').trim();
        if (title.length > 30) title = title.substring(0, 27) + '...';

        setSelectedMessageId(message.id);
        setSelectedRecipeToAdd(title);
        setRecipeDetails({ title: title, fullText: text, recipe });
        setMealSaveError(null);
        setMealReplaceNotice(null);
        setModalVisible(true);
    };

    // 선택한 날짜/끼니로 식단 기록을 저장하고, 캘린더 화면 상태(mealData)에도 바로 반영합니다.
    const confirmAddToPlan = async () => {
        if (mealSaveRequest.current) return;
        if (!isLoggedIn || !token) {
            setMealSaveError('로그인한 뒤 식사를 기록해 주세요.');
            return;
        }
        const menuName = selectedRecipeToAdd?.trim();
        if (!menuName) {
            setMealSaveError('메뉴 이름을 입력해 주세요.');
            return;
        }
        // "YYYY-MM-DD" 날짜 키는 기기 현지 날짜로 만듭니다(식사 기록 화면과 같은 기준).
        // toISOString()은 UTC라 한국 시간 오전 9시 이전에 저장하면 전날로 기록됐습니다(2026-10-31 로컬 확인).
        const dateKey = `${targetDate.getFullYear()}-${String(targetDate.getMonth() + 1).padStart(2, '0')}-${String(targetDate.getDate()).padStart(2, '0')}`;

        // 확인을 누른 뒤에도 서버가 날짜의 ID와 버전을 다시 대조한다.
        let expectedDay = mealReplaceNotice?.day ?? null;
        if (!mealReplaceNotice) {
            const check = {};
            mealSaveRequest.current = check;
            setMealSaving(true);
            setMealSaveError(null);
            let existing = null;
            let checkFailed = false;
            try {
                const { data } = await axios.get(`${config.API_BASE_URL}/meallogs`, {
                    headers: { Authorization: `Bearer ${token}` },
                    _salusAuthGeneration: requestGeneration,
                });
                // 항목 형식까지 확인합니다. 날짜 모양이 다르거나 끼니 값이 글자가 아니면 "빈 끼니"가 아니라 확인 실패입니다.
                const wellFormed = Array.isArray(data) && data.every(log => log && typeof log === 'object'
                    && typeof log.recordDate === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(log.recordDate));
                if (!wellFormed) throw new Error('unexpected meal logs');
                const sameDay = data.filter(log => log.recordDate === dateKey);
                if (sameDay.length > 1) throw new Error('duplicate meal log date');
                // 서버는 빈 끼니도 null로 담아 보냅니다(생략 설정 없음). 필드가 아예 없으면 읽지 못한 응답으로 봅니다.
                if (sameDay[0] && !Object.prototype.hasOwnProperty.call(sameDay[0], targetMealType)) throw new Error('missing meal field');
                expectedDay = dayStamp(sameDay[0]);
                if (sameDay[0] && !expectedDay) throw new Error('missing day version');
                const value = sameDay[0]?.[targetMealType];
                if (value != null && typeof value !== 'string') throw new Error('unexpected meal value');
                const day = sameDay[0];
                const details = typeof day?.mealDetails === 'string' ? JSON.parse(day.mealDetails) : day?.mealDetails;
                if (details != null && (typeof details !== 'object' || Array.isArray(details))) throw new Error('unexpected details');
                existing = value?.trim() || (details?.[targetMealType] != null || day?.[targetMealType + 'Calories'] != null
                    || day?.[targetMealType + 'Servings'] != null ? '기존 기록' : null);
            } catch (error) {
                checkFailed = true;
            }
            if (mealSaveRequest.current !== check) return;
            mealSaveRequest.current = null;
            setMealSaving(false);
            if (latestRequestGeneration.current !== requestGeneration) return;
            const slotLabel = targetMealType === 'breakfast' ? '아침' : targetMealType === 'lunch' ? '점심' : '저녁';
            if (checkFailed) {
                setMealSaveError(`기존 ${slotLabel} 기록을 확인하지 못해 저장하지 않았어요. 다시 시도해 주세요.`);
                return;
            }
            if (existing) {
                setMealReplaceNotice({ day: expectedDay, text: `${slotLabel} 기록 ‘${existing}’을 바꿀까요? 기존 인분과 상세도 교체돼요.` });
                return;
            }
        }

        const request = {};
        mealSaveRequest.current = request;
        setMealSaving(true);
        setMealSaveError(null);

        // 기준이 확인된 1인분 열량만 기록합니다. 예전 카드의 기준 미확인 열량은 비워 둡니다.
        const perServing = recipeDetails.recipe?.caloriesPerServing;
        const calories = Number.isInteger(perServing) && perServing > 0 ? perServing : null;

        try {
            // 식단 상세 JSON을 백엔드 저장 형식에 맞게 준비합니다.
            const nextMealDetails = {
                [targetMealType]: { // 아침, 점심, 저녁 중 저장 대상 식사 구분입니다.
                    fullText: recipeDetails.fullText,
                    title: menuName,
                    recipe: recipeDetails.recipe || undefined,
                    savedAt: new Date().toISOString()
                }
            };
            const detailsPayload = JSON.stringify(nextMealDetails);



            const payload = {
                recordDate: dateKey, checkDay: true, expectedDay,
                [targetMealType]: menuName,
                [`${targetMealType}Calories`]: calories,
                [`isAi${targetMealType.charAt(0).toUpperCase() + targetMealType.slice(1)}`]: true,
                mealDetails: detailsPayload
            };

            await axios.post(`${config.API_BASE_URL}/meallogs`, payload, {
                headers: { Authorization: `Bearer ${token}` },
                _salusAuthGeneration: requestGeneration,
            });
            if (mealSaveRequest.current !== request || latestRequestGeneration.current !== requestGeneration) return;

            setMessages(prev => prev.map(message =>
                message.id === selectedMessageId ? { ...message, isMealSaved: true } : message
            ));

            // 저장 결과를 화면 상태에 즉시 반영
            onMealSaved(prev => ({
                ...prev,
                [dateKey]: {
                    ...(prev[dateKey] || {}),
                    [targetMealType]: menuName,
                    [targetMealType + 'Servings']: null,
                    [`${targetMealType}Calories`]: calories,
                    [`isAi${targetMealType.charAt(0).toUpperCase() + targetMealType.slice(1)}`]: true,
                    mealDetails: {
                        ...(prev[dateKey]?.mealDetails || {}),
                        ...nextMealDetails
                    }
                }
            }));

            setModalVisible(false);
            setSelectedMessageId(null);
            if (Platform.OS !== 'web') Alert.alert('저장 완료', '식단에 추가되었습니다.');

        } catch (error) {
            if (mealSaveRequest.current === request && latestRequestGeneration.current === requestGeneration) {
                setMealReplaceNotice(null);
                setMealSaveError(getErrorMessage(error, '식사를 저장하지 못했어요. 다시 시도해 주세요.'));
            }
        } finally {
            if (mealSaveRequest.current === request) {
                mealSaveRequest.current = null;
                setMealSaving(false);
            }
        }
    };

    // 채팅 카드를 내 레시피로 저장합니다. 레시피 내용은 보내지 않고 서버가 발급한 cardId만 보냅니다.
    const saveToMyRecipes = async (message, cardId) => {
        if (!cardId || savingCard.current) return;
        const view = chatViewRef.current;
        const stillHere = () => view === chatViewRef.current && isCurrentSession(requestGeneration);
        setSavingRecipeId(message.id);
        try {
            const response = await saveCardOnce(savingCard, cardId, id => saveMyRecipeFromCard(id, token));
            if (!response || !stillHere()) return;
            setMessages(prev => prev.map(item => (item.id === message.id ? { ...item, isRecipeSaved: true } : item)));
            // 웹은 버튼이 '내 레시피에 저장됨'으로 바뀌는 것으로 알립니다(react-native-web의 Alert는 아무것도 띄우지 않음).
            if (Platform.OS !== 'web') {
                Alert.alert('내 레시피', response.status === 200
                    ? '이미 내 레시피에 있어요.'
                    : '내 레시피에 저장했어요. 내 입맛대로 고쳐 보세요.');
            }
        } catch (error) {
            if (!stillHere() || isAuthError(error)) return;
            const message = getErrorMessage(error, '내 레시피에 저장하지 못했어요.');
            if (Platform.OS === 'web') {
                window.alert(message);
            } else {
                Alert.alert('저장 실패', message);
            }
        } finally {
            setSavingRecipeId(null);
        }
    };

    const confirmCookingFeedback = async (item, choice) => {
        const proposalId = item.cookingFeedbackProposalId;
        if (!token || !chatSessionId || !proposalId || cookingFeedbackInFlight.current.has(proposalId)) return;
        cookingFeedbackInFlight.current.add(proposalId);
        const epoch = authEpochRef.current;
        setMessages(prev => prev.map(message => message.cookingFeedbackProposalId === proposalId
            ? { ...message, cookingFeedbackBusy: true, cookingFeedbackError: false }
            : message));
        try {
            const { data } = await axios.post(
                `${config.API_BASE_URL}/chat/sessions/${chatSessionId}/cooking-feedback/${proposalId}/confirm`,
                { choice },
                { headers: { Authorization: `Bearer ${token}` } }
            );
            if (epoch !== authEpochRef.current) return;
            setMessages(prev => {
                if (!prev.some(message => message.cookingFeedbackProposalId === proposalId)) return prev;
                return [...prev.map(message => message.cookingFeedbackProposalId === proposalId
                    ? { ...message, cookingFeedbackProposalId: undefined, cookingFeedbackBusy: false }
                    : message), { id: Date.now(), text: data.reply, sender: 'ai' }];
            });
        } catch {
            if (epoch === authEpochRef.current) {
                setMessages(prev => prev.map(message => message.cookingFeedbackProposalId === proposalId
                    ? { ...message, cookingFeedbackBusy: false, cookingFeedbackError: true }
                    : message));
            }
        } finally {
            cookingFeedbackInFlight.current.delete(proposalId);
        }
    };

    // 멈춘 질문을 입력창으로 옮깁니다. 고쳐 보내면 원래 질문은 함께 보내지 않습니다.
    const emptyProfileMessageId = firstEmptyProfileId(messages);
    const editStoppedQuestion = id => {
        const taken = takeStoppedQuestion(messages, id);
        if (!taken || loading || inputText.trim()) return;
        setMessages(taken.messages);
        setInputText(taken.text);
        if (Platform.OS === 'web') setTimeout(() => inputRef.current?.focus?.(), 0);
    };

    const renderItem = ({ item }) => (
        <View>
            <AnimatedMessageBubble
                item={item}
                speakingMessageId={speakingMessageId}
                speak={speak}
                isLoggedIn={isLoggedIn}
                openPlanModal={openPlanModal}
                copiedMessageId={copiedMessageId}
                setCopiedMessageId={setCopiedMessageId}
                saveToMyRecipes={saveToMyRecipes}
                savingRecipeId={savingRecipeId}
                editStopped={!inputText.trim() && !loading && !chatVoiceOpen && takeStoppedQuestion(messages, item.id)
                    ? editStoppedQuestion : null}
                showSetup={isLoggedIn && emptyProfileMessageId === item.id}
                onNavigate={onNavigate}
                openVoiceCooking={voiceCookingAvailable ? cardId => {
                    closeVoiceMode();
                    void Speech.stop();
                    setVoiceMode({ cardId });
                } : null}
            />
            {isLoggedIn && item.cookingFeedbackProposalId ? (
                <View style={styles.cookingFeedbackChoices}>
                    {[
                        ['COOKED', '조리 기록'],
                        ['PREFERRED', '다음에도 적용'],
                        ['BOTH', '둘 다 저장'],
                        ['DISCARD', '저장 안 함'],
                    ].filter(([choice]) => item.cookingFeedbackCanSaveCooked !== false
                        || choice === 'PREFERRED' || choice === 'DISCARD').map(([choice, label]) => (
                        <TouchableOpacity key={choice} accessibilityRole="button"
                            disabled={item.cookingFeedbackBusy}
                            accessibilityState={{ disabled: Boolean(item.cookingFeedbackBusy) }}
                            style={[styles.cookingFeedbackChoice, {
                                borderColor: colors.textTertiary, opacity: item.cookingFeedbackBusy ? 0.55 : 1,
                            }]}
                            onPress={() => confirmCookingFeedback(item, choice)}>
                            <Text style={[styles.cookingFeedbackChoiceText, { color: colors.text }]}>{label}</Text>
                        </TouchableOpacity>
                    ))}
                    {item.cookingFeedbackBusy && <Text accessibilityLiveRegion="polite" style={styles.cookingFeedbackStatus}>
                        선택을 처리하고 있어요.
                    </Text>}
                    {item.cookingFeedbackError && <Text accessibilityRole="alert" style={[styles.cookingFeedbackStatus, { color: colors.error }]}>
                        선택을 처리하지 못했어요. 같은 버튼을 눌러 다시 시도해 주세요.
                    </Text>}
                </View>
            ) : null}
        </View>
    );

    const liveDraft = chatVoiceOpen && voiceDraft;
    const visibleMessages = messages.filter(message => message.id !== initialGreeting.id);
    if (streamReply && !visibleMessages.some(message => message.id === streamReply.id)) visibleMessages.push(streamReply);

    const isEmptyChat = !chatVoiceOpen && messages.every(message => message.id === initialGreeting.id);
    useEffect(() => {
        if (newChatRequested) {
            startNewChat();
            onNewChatHandled?.();
        }
    }, [newChatRequested]);

    // 다른 화면이 넘긴 질문은 새 대화 입력창에 채웁니다. 답을 기다리는 중이면 그 답을 버리지 않고 입력창에만 채웁니다.
    useEffect(() => {
        if (!pendingPrompt) return;
        // 로그인 직후 빈 입력창을 복원할 때는 세션 목록을 다시 요청하지 않는다.
        if (!loading && (!isEmptyChat || chatSessionId != null || loadingSessionId != null)) startNewChat();
        writeDraft(loading ? chatSessionId : null, pendingPrompt);
        onPromptHandled?.();
        if (active && Platform.OS === 'web') setTimeout(() => inputRef.current?.focus?.(), 0);
    }, [pendingPrompt]);

    const renderHistory = (overlay = false) => (
        <ChatHistorySidebar
            sessions={chatSessions}
            status={sessionsStatus}
            activeSessionId={chatSessionId}
            loadingSessionId={loadingSessionId}
            onRetry={fetchChatSessions}
            isLoggedIn={isLoggedIn}
            overlay={overlay}
            active={active}
            onClose={overlay ? onCloseSidebar : onCollapseDesktopHistory}
            onNewChat={() => { startNewChat(); if (overlay) onCloseSidebar?.(); }}
            onSelect={id => { loadChatSession(id); if (overlay) onCloseSidebar?.(); }}
            onRename={session => { if (overlay) onCloseSidebar?.(); openRenameSession(session); }}
            onDelete={session => { if (overlay) onCloseSidebar?.(); confirmDeleteSession(session); }}
            onLogin={() => { if (overlay) onCloseSidebar?.(); onLoginPress(); }}
        />
    );

    return (
        <SafeAreaView style={styles.container}>
            <View style={styles.chatLayout}>
                {wide && desktopHistoryOpen && <View key="history" style={styles.desktopHistory}>{renderHistory()}</View>}
                <View key="chat-main" style={styles.chatMain}>
            <View style={[styles.chatWorkspace, isEmptyChat && styles.emptyWorkspace]}>
                {isEmptyChat ? <Text accessibilityRole="header" style={styles.chatWelcome}>{compactChat ? '식사에 대해\n무엇이 궁금하세요?' : '식사에 대해 무엇이 궁금하세요?'}</Text> : (
                    <>
                        <Text accessibilityRole="header" style={styles.conversationTitle}>{chatSessions.find(session => session.id === chatSessionId)?.title || '채팅'}</Text>
                        <FlatList ref={flatListRef} data={visibleMessages} renderItem={renderItem}
                            keyExtractor={item => item.id.toString()} contentContainerStyle={styles.listContent} style={styles.list}
                            keyboardShouldPersistTaps="handled"
                            ListFooterComponent={liveDraft ? (
                                <View style={[styles.messageBubble, styles.userBubble, styles.voiceDraft]}>
                                    <View style={styles.messageContent}>
                                        <Text style={styles.interruptedLabel}>음성 인식 중</Text>
                                        <Text style={[styles.messageText, styles.userText]}>{liveDraft}</Text>
                                    </View>
                                </View>
                            ) : null}
                            onContentSizeChange={keepLatestInView} onLayout={keepLatestInView}
                            onScrollToIndexFailed={() => flatListRef.current?.scrollToEnd({ animated: false })} />
                        {loading && !streamReply && <View style={styles.loadingContainer}><ActivityIndicator size="small" color={colors.action} /><Text style={styles.loadingText}>{progressStage || '답변을 생각하고 있어요'}{elapsedSeconds > 0 ? ` (${elapsedSeconds}초)` : ''}</Text></View>}
                    </>
                )}
            <KeyboardAvoidingView
                behavior={Platform.OS === "ios" ? "padding" : "height"}
                keyboardVerticalOffset={Platform.OS === "ios" ? 10 : 0}
                style={[styles.inputContainerWrapper, isEmptyChat && styles.emptyInputContainer]}
            >
                {sessionLoadFailureId != null && (
                    <View style={styles.sessionLoadError}>
                        <Text accessibilityRole="alert" style={styles.sessionLoadErrorText}>선택한 대화를 불러오지 못했어요.</Text>
                        <TouchableOpacity accessibilityRole="button" accessibilityLabel="대화 다시 불러오기"
                            style={styles.sessionLoadErrorAction} onPress={() => loadChatSession(sessionLoadFailureId)}>
                            <Text style={styles.sessionLoadErrorActionText}>다시 불러오기</Text>
                        </TouchableOpacity>
                        <TouchableOpacity accessibilityRole="button" accessibilityLabel="대화 열기 안내 닫기"
                            style={styles.sessionLoadErrorAction} onPress={() => setSessionLoadFailureId(null)}>
                            <Ionicons name="close" size={18} color={colors.textSecondary} />
                        </TouchableOpacity>
                    </View>
                )}
                {/* 입력창, 음성 입력, 전송 버튼 */}
                <View style={[styles.inputFloatingContainer, composerFocused && styles.composerFocused]}>
                    <View style={[styles.inputWrapper, isEmptyChat && styles.emptyInputWrapper]}>
                        {!chatVoiceOpen && <TextInput
                            ref={inputRef}
                            style={[
                                styles.input,
                                Platform.OS === 'web' ? {
                                    height: inputHeight,
                                    whiteSpace: 'pre-wrap',
                                    wordBreak: 'break-all',
                                    resize: 'none',
                                    width: '100%',
                                    minWidth: 0,
                                } : {
                                    height: inputHeight,
                                }
                            ]}
                            placeholder={isEmptyChat ? "식단, 재료, 먹은 음식에 대해 물어보세요." : "추가로 물어보세요."}
                            accessibilityLabel="채팅 메시지"
                            placeholderTextColor={colors.textTertiary}
                            value={inputText}
                            editable={!authLoading}
                            onChangeText={setInputText}
                            onKeyPress={handleKeyPress}
                            onFocus={() => setComposerFocused(true)}
                            onBlur={() => setComposerFocused(false)}
                            multiline={true}
                            numberOfLines={1}
                            // 입력 내용 높이에 맞춰 입력창 높이를 늘립니다(최대 120).
                            onContentSizeChange={(e) => {
                                const height = e.nativeEvent.contentSize.height;
                                const baseHeight = Platform.OS === 'web' ? 26 : 36;
                                const targetHeight = Math.min(120, Math.max(baseHeight, height));
                                setInputHeight(targetHeight);
                            }}
                        />}
                        {active && voiceCookingAvailable && (
                            <VoiceCookingDialog inline inlineOpen={chatVoiceOpen} sendChat={sendMessage}
                                launcherStyle={[styles.sendButton, { backgroundColor: colors.surfaceAlt }]}
                                onOpen={() => { void Speech.stop(); setVoiceMode({ cardId: null }); }}
                                onClose={closeVoiceMode} onChatDraft={setVoiceDraft} />
                        )}
                        {!chatVoiceOpen && (loading && !inputText.trim() ? (
                            // 답을 기다리는 동안은 멈춤 버튼을 보여 줍니다. 글을 쓰면 다시 보내기 버튼이 되고,
                            // 보내면 지금 답을 멈추고 새 메시지와 합쳐 다시 묻습니다.
                            <TouchableOpacity
                                style={[styles.sendButton, { backgroundColor: colors.text }]}
                                onPress={stopGeneration}
                                accessibilityRole="button"
                                accessibilityLabel="답변 멈추기"
                            >
                                <Ionicons name="stop" size={14} color={colors.surface} />
                            </TouchableOpacity>
                        ) : (
                            <TouchableOpacity
                                style={[styles.sendButton, { backgroundColor: !authLoading && inputText.trim() ? colors.primary : colors.disabled }]}
                                onPress={sendMessage}
                                disabled={authLoading || !inputText.trim()}
                                accessibilityRole="button"
                                accessibilityLabel="메시지 보내기"
                            >
                                <Ionicons name="arrow-up" size={18} color={colors.onPrimary} />
                            </TouchableOpacity>
                        ))}
                    </View>
                </View>
            </KeyboardAvoidingView>
                {isEmptyChat && <View style={styles.chatSuggestions}>
                    <TouchableOpacity onPress={() => onNavigate?.('health')} accessibilityRole="link" style={styles.healthLink}><Text style={styles.healthLinkText}>건강 정보 입력</Text></TouchableOpacity>
                    {['오늘 먹은 식사를 정리하고 싶어'].map(prompt => <TouchableOpacity key={prompt} disabled={authLoading} onPress={() => setInputText(prompt)} style={styles.suggestionPrompt} accessibilityRole="button"><Text style={styles.suggestionPromptText}>{prompt}</Text></TouchableOpacity>)}
                </View>}
                {!!searchUsage && <Text style={styles.searchUsage}>{searchUsage}</Text>}
                <Text style={styles.chatMedicalNotice}>생성된 정보는 확인이 필요하며 의료 조언이 아니에요.</Text>
            </View>
                </View>
            </View>
            {active && voiceMode?.cardId && <VoiceCookingDialog key={voiceMode.cardId}
                cardId={voiceMode.cardId} onClose={closeVoiceMode} />}
            <Modal visible={active && !wide && !!isSidebarOpen} transparent animationType="fade" onRequestClose={onCloseSidebar}>
                <View style={styles.historyOverlay}>
                    <Pressable style={StyleSheet.absoluteFill} onPress={onCloseSidebar} accessibilityRole="button" accessibilityLabel="채팅 기록 닫기" />
                    <SafeAreaView style={styles.historyDrawer}>
                        {active && !wide && isSidebarOpen && renderHistory(true)}
                    </SafeAreaView>
                </View>
            </Modal>

            {/* 대화 제목 수정 모달 */}
            <Modal
                animationType="slide"
                transparent={true}
                visible={active && renameModalVisible}
                onRequestClose={() => setRenameModalVisible(false)}
            >
                <View style={styles.modalOverlay}>
                    <View style={styles.renameModalContent}>
                        <View style={styles.modalHeaderTitleRow}>
                            <Ionicons name="create-outline" size={24} color={colors.action} />
                            <Text style={styles.modalTitle}>대화 제목 수정</Text>
                        </View>
                        <TextInput
                            style={styles.titleInput}
                            value={editingSessionTitle}
                            onChangeText={setEditingSessionTitle}
                            placeholder="대화 제목"
                            placeholderTextColor={colors.textTertiary}
                            maxLength={120}
                        />
                        <View style={styles.modalActions}>
                            <TouchableOpacity
                                onPress={() => setRenameModalVisible(false)}
                                style={styles.cancelButton}
                            >
                                <Text style={styles.cancelButtonText}>취소</Text>
                            </TouchableOpacity>
                            <TouchableOpacity
                                onPress={confirmRenameSession}
                                style={styles.confirmButton}
                            >
                                <Text style={styles.confirmButtonText}>수정</Text>
                            </TouchableOpacity>
                        </View>
                    </View>
                </View>
            </Modal>

            {/* 식단 기록 모달: 메뉴 이름, 날짜(오늘/내일), 끼니(아침/점심/저녁) 선택 */}
            <Modal
                animationType="slide"
                transparent={true}
                visible={active && modalVisible}
                onRequestClose={() => { if (!mealSaveRequest.current) setModalVisible(false); }}
            >
                <View style={styles.modalOverlay}>
                    <View style={styles.modalContent}>
                        <View style={styles.modalHeaderTitleRow}>
                            <Ionicons name="calendar" size={24} color={colors.action} />
                            <Text style={styles.modalTitle}>식단 기록하기</Text>
                        </View>

                        <View style={styles.recipeCard}>
                            <Text style={styles.inputLabel}>메뉴 이름 (수정 가능)</Text>
                            <TextInput
                                style={styles.titleInput}
                                value={selectedRecipeToAdd}
                                onChangeText={setSelectedRecipeToAdd}
                                accessibilityLabel="메뉴 이름"
                                editable={!mealSaving}
                                maxLength={255}
                                placeholder="메뉴 이름을 입력하세요"
                            />
                            <Text style={styles.recipePreviewHint}>
                                * 레시피 상세 내용은 자동으로 저장되어 캘린더에서 볼 수 있습니다.
                            </Text>
                        </View>

                        <Text style={styles.inputLabel}>날짜 선택</Text>
                        <View style={styles.selectionRow}>
                            <TouchableOpacity
                                style={[styles.selectButton, targetDate.toDateString() === new Date().toDateString() && styles.selectButtonActive]}
                                onPress={() => setTargetDate(new Date())}
                                disabled={mealSaving}
                            >
                                <Text style={[styles.selectButtonText, targetDate.toDateString() === new Date().toDateString() && styles.selectButtonTextActive]}>오늘</Text>
                            </TouchableOpacity>
                            <TouchableOpacity
                                style={[styles.selectButton, targetDate.toDateString() === new Date(Date.now() + 86400000).toDateString() && styles.selectButtonActive]}
                                onPress={() => setTargetDate(new Date(Date.now() + 86400000))}
                                disabled={mealSaving}
                            >
                                <Text style={[styles.selectButtonText, targetDate.toDateString() === new Date(Date.now() + 86400000).toDateString() && styles.selectButtonTextActive]}>내일</Text>
                            </TouchableOpacity>
                        </View>

                        <Text style={styles.inputLabel}>식사 종류</Text>
                        <View style={styles.selectionRow}>
                            {['breakfast', 'lunch', 'dinner'].map((type) => (
                                <TouchableOpacity
                                    key={type}
                                    style={[styles.selectButton, targetMealType === type && styles.selectButtonActive]}
                                    onPress={() => setTargetMealType(type)}
                                    disabled={mealSaving}
                                >
                                    <Text style={[styles.selectButtonText, targetMealType === type && styles.selectButtonTextActive]}>
                                        {type === 'breakfast' ? '아침' : type === 'lunch' ? '점심' : '저녁'}
                                    </Text>
                                </TouchableOpacity>
                            ))}
                        </View>

                        {!!mealReplaceNotice && <Text accessibilityRole="alert" style={styles.mealReplaceNotice}>{mealReplaceNotice.text}</Text>}
                        {mealSaveError && <Text accessibilityRole="alert" style={styles.mealSaveError}>{mealSaveError}</Text>}
                        <View style={styles.modalActions}>
                            <TouchableOpacity accessibilityRole="button" disabled={mealSaving} onPress={() => setModalVisible(false)} style={styles.cancelButton}>
                                <Text style={styles.cancelButtonText}>취소</Text>
                            </TouchableOpacity>
                            <TouchableOpacity accessibilityRole="button" accessibilityState={{ busy: mealSaving }} disabled={mealSaving}
                                onPress={confirmAddToPlan} style={[styles.confirmButton, mealSaving && { opacity: 0.65 }]}>
                                <Text style={styles.confirmButtonText}>{mealSaving ? '저장 중…' : mealReplaceNotice ? '바꿔서 저장' : '저장'}</Text>
                            </TouchableOpacity>
                        </View>
                    </View>
                </View>
            </Modal>

        </SafeAreaView>
    );
}

const styles = StyleSheet.create({
    cookingFeedbackChoices: {
        flexDirection: 'row',
        flexWrap: 'wrap',
        gap: 8,
        marginLeft: 12,
        marginBottom: 10,
    },
    cookingFeedbackChoice: {
        borderWidth: 1,
        borderRadius: 16,
        paddingHorizontal: 12,
        paddingVertical: 6,
    },
    cookingFeedbackChoiceText: {
        fontSize: 13,
        fontWeight: '600',
    },
    cookingFeedbackStatus: { width: '100%', fontSize: 13, color: colors.textSecondary },
    container: { flex: 1, backgroundColor: colors.background },
    chatLayout: { flex: 1, minHeight: 0, flexDirection: 'row' },
    desktopHistory: { width: 260, borderRightWidth: 1, borderRightColor: colors.divider },
    chatMain: { flex: 1, minWidth: 0, minHeight: 0 },
    chatWorkspace: { flex: 1, minHeight: 0, width: '100%', maxWidth: 768, alignSelf: 'center', paddingHorizontal: 20 },
    emptyWorkspace: { justifyContent: 'center', paddingBottom: 40 },
    chatWelcome: { color: colors.text, fontSize: 27, lineHeight: 38, fontWeight: '600', textAlign: 'center', marginBottom: 28 },
    conversationTitle: { color: colors.text, fontSize: 23, lineHeight: 31, fontWeight: '600', paddingTop: 24, paddingBottom: 12 },
    chatSuggestions: { alignItems: 'center', marginTop: 8 },
    healthLink: { paddingVertical: 12, minHeight: 44 },
    healthLinkText: { color: colors.action, fontSize: 14, textDecorationLine: 'underline' },
    suggestionPrompt: { minHeight: 44, paddingHorizontal: 12, paddingVertical: 10 },
    suggestionPromptText: { fontSize: 14, color: colors.textSecondary, textAlign: 'center' },
    chatMedicalNotice: { color: colors.textTertiary, fontSize: 11, lineHeight: 18, textAlign: 'center', paddingVertical: 10 },
    emptyInputContainer: { paddingBottom: 0 },
    emptyInputWrapper: { minHeight: 64, alignItems: 'center' },
    composerFocused: { borderColor: colors.action, borderWidth: 2 },
    historyOverlay: { flex: 1, backgroundColor: colors.overlay },
    historyDrawer: { height: '100%', width: 300, maxWidth: '88%', backgroundColor: colors.surfaceAlt },
    header: { padding: 16, backgroundColor: colors.surface, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', paddingTop: Platform.OS === 'android' ? 40 : 16, borderBottomWidth: 1, borderBottomColor: colors.border },
    headerLeft: { flexDirection: 'row', alignItems: 'center' },
    menuButton: { padding: 8, marginRight: 8 },
    headerTitle: { fontSize: 18, fontWeight: 'bold', color: colors.text },
    headerSubtitle: { fontSize: 12, color: colors.textSecondary },
    sessionBar: {
        flexDirection: 'row',
        alignItems: 'center',
        gap: 8,
        backgroundColor: colors.surface,
        paddingHorizontal: 16,
        paddingVertical: 10,
        borderBottomWidth: 1,
        borderBottomColor: colors.border,
    },
    webSessionBar: {
        paddingHorizontal: 24,
        paddingVertical: 12,
        backgroundColor: colors.surfaceAlt,
        borderBottomColor: colors.border,
    },
    sessionChip: {
        flexDirection: 'row',
        alignItems: 'center',
        gap: 4,
        maxWidth: 220,
        paddingHorizontal: 12,
        paddingVertical: 7,
        borderRadius: 16,
        backgroundColor: colors.surfaceAlt,
        borderWidth: 1,
        borderColor: colors.border,
    },
    sessionChipActive: {
        backgroundColor: colors.primary,
        borderColor: colors.primary,
    },
    sessionChipText: {
        color: colors.textSecondary,
        fontSize: 12,
        fontWeight: '700',
    },
    sessionChipTextActive: {
        color: colors.onPrimary,
    },
    sessionTitleButton: {
        minWidth: 48,
        maxWidth: 126,
    },
    sessionIconButton: {
        width: 22,
        height: 22,
        borderRadius: 11,
        alignItems: 'center',
        justifyContent: 'center',
    },
    loginButton: { backgroundColor: colors.primary, paddingHorizontal: 16, paddingVertical: 6, borderRadius: 20 },
    loginButtonText: { color: colors.onPrimary, fontWeight: 'bold', fontSize: 14 },
    list: { flex: 1 },
    listContent: {
        paddingHorizontal: 0,
        paddingTop: 16,
        paddingBottom: 40,
        ...Platform.select({
            web: {
                maxWidth: 800,
                width: '100%',
                alignSelf: 'center',
            }
        })
    },
    webListContent: {
        paddingTop: 28,
        paddingBottom: 56,
    },
    messageBubble: { marginBottom: 22, flexDirection: 'row', alignItems: 'flex-start' },
    userBubble: {
        backgroundColor: colors.surfaceStrong,
        alignSelf: 'flex-end',
        borderRadius: 18,
        maxWidth: '78%',
        paddingHorizontal: 15,
        paddingVertical: 11,
    },
    voiceDraft: { opacity: 0.78 },
    aiBubble: { backgroundColor: 'transparent', alignSelf: 'flex-start', width: '100%' },
    aiAvatar: {
        width: 30,
        height: 30,
        borderRadius: 15,
        backgroundColor: colors.surfaceAlt,
        justifyContent: 'center',
        alignItems: 'center',
        marginRight: 13,
        marginTop: 1,
        borderWidth: 1,
        borderColor: colors.border,
    },
    messageContent: { flexShrink: 1, minWidth: 0 },
    aiMessageContent: {
        flex: 1,
        maxWidth: 720,
        backgroundColor: 'transparent',
        borderWidth: 0,
        paddingHorizontal: 0,
        paddingVertical: 2,
    },
    messageText: { fontSize: 15, lineHeight: 25 },
    userText: { color: colors.text },
    messageActions: { flexWrap: 'wrap', flexDirection: 'row', alignItems: 'center', marginTop: 12, gap: 8 },
    addToPlanButton: { flexDirection: 'row', alignItems: 'center', paddingVertical: 4, paddingHorizontal: 8, borderRadius: 8 },
    addToPlanButtonSaved: { backgroundColor: colors.successLight },
    addToPlanText: { color: colors.textTertiary, fontSize: 12, fontWeight: '600', marginLeft: 4 },
    addToPlanTextSaved: { color: colors.success },
    actionIconButton: {
        width: 30,
        height: 30,
        borderRadius: 15,
        alignItems: 'center',
        justifyContent: 'center',
        backgroundColor: colors.surfaceAlt,
    },
    recipeReply: { width: '100%' },
    recipeTitle: { color: colors.text, fontSize: 20, lineHeight: 28, fontWeight: '700' },
    recipeDescription: { color: colors.text, fontSize: 15, lineHeight: 25, marginTop: 4 },
    recipeMeta: { color: colors.textSecondary, fontSize: 14, lineHeight: 22, marginTop: 4 },
    recipeSafetyBox: {
        marginTop: 14,
        borderLeftWidth: 2,
        borderLeftColor: colors.warning,
        paddingLeft: 10,
        gap: 6,
    },
    recipeSectionTitleRow: {
        flexDirection: 'row',
        alignItems: 'center',
        gap: 6,
    },
    recipeSafetyTitle: {
        color: colors.warning,
        fontSize: 13,
        fontWeight: '600',
    },
    recipeSafetyText: {
        color: colors.text,
        fontSize: 13,
        lineHeight: 19,
    },
    recipeSection: {
        marginTop: 16,
    },
    recipeNoticeBox: {
        marginTop: 14,
        gap: 4,
    },
    recipeNoticeTitle: {
        color: colors.action,
        fontSize: 13,
        fontWeight: '600',
    },
    ingredientSources: {
        marginTop: 10,
        paddingTop: 8,
        borderTopWidth: StyleSheet.hairlineWidth,
        borderTopColor: colors.border,
    },
    recipeSourceRow: {
        flexDirection: 'row',
        alignItems: 'flex-start',
        gap: 8,
        paddingVertical: 6,
    },
    recipeSourceTextGroup: {
        flex: 1,
        minWidth: 0,
    },
    recipeSourceTitle: {
        color: colors.text,
        fontSize: 13,
        lineHeight: 19,
    },
    recipeSourceLink: {
        color: colors.action,
        textDecorationLine: 'underline',
    },
    recipeSourceBadge: {
        color: colors.textSecondary,
        fontSize: 11,
        marginTop: 2,
    },
    recipeSourceNote: {
        color: colors.textSecondary,
        fontSize: 11,
        lineHeight: 16,
        marginTop: 4,
    },
    recipeSectionTitle: {
        color: colors.text,
        fontSize: 14,
        fontWeight: '600',
        marginBottom: 8,
    },
    ingredientList: { gap: 2 },
    recipeStepRow: { flexDirection: 'row', alignItems: 'flex-start', gap: 8, marginBottom: 4 },
    recipeListMarker: { minWidth: 18, color: colors.textSecondary, fontSize: 14, lineHeight: 22 },
    recipeStepText: {
        flex: 1,
        minWidth: 0,
        color: colors.text,
        fontSize: 14,
        lineHeight: 22,
    },
    recipeStepBody: {
        flex: 1,
        minWidth: 0,
        gap: 2,
    },
    recipeStepMeta: {
        color: colors.textSecondary,
        fontSize: 12,
        lineHeight: 18,
    },
    recipeStepTip: {
        color: colors.action,
        fontSize: 12,
        lineHeight: 18,
        marginTop: 2,
    },
    loadingContainer: { flexDirection: 'row', alignItems: 'center', justifyContent: 'center', padding: 20 },
    loadingText: { marginLeft: 10, color: colors.textSecondary, fontSize: 14 },
    gradeBadge: {
        paddingHorizontal: 6,
        paddingVertical: 2,
        borderRadius: 8,
        marginLeft: 8,
        borderWidth: 1,
    },
    gradeBadgePlus: {
        backgroundColor: colors.warningLight,
        borderColor: colors.borderHighlight,
    },
    gradeBadgeBasic: {
        backgroundColor: colors.surfaceAlt,
        borderColor: colors.border,
    },
    gradeBadgeText: {
        fontSize: 11,
        fontWeight: 'bold',
    },
    gradeBadgeTextPlus: {
        color: colors.text,
    },
    gradeBadgeTextBasic: {
        color: colors.textSecondary,
    },

    // 플로팅 입력창 스타일
    sessionLoadError: {
        flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center',
        borderWidth: 1, borderColor: colors.borderHighlight, borderRadius: 12,
        paddingHorizontal: 12, marginBottom: 6, backgroundColor: colors.surfaceAlt,
    },
    sessionLoadErrorText: { color: colors.textSecondary, flexGrow: 1, paddingVertical: 8, fontSize: 14 },
    sessionLoadErrorAction: { minWidth: 44, minHeight: 44, paddingHorizontal: 8, justifyContent: 'center', alignItems: 'center' },
    sessionLoadErrorActionText: { color: colors.action, fontSize: 14, fontWeight: '600' },
    inputContainerWrapper: {
        width: '100%',
        paddingBottom: Platform.OS === 'ios' ? 16 : 10,
        ...Platform.select({ web: { paddingBottom: 16 } })
    },
    inputFloatingContainer: {
        backgroundColor: colors.surface,
        borderRadius: 18,
        borderWidth: 1,
        borderColor: colors.borderHighlight,
        elevation: 0,
        marginHorizontal: 0,
        marginTop: 4,
        ...Platform.select({ web: { maxWidth: 728, width: '100%', alignSelf: 'center', marginHorizontal: 0 } })
    },
    inputWrapper: {
        flexDirection: 'row',
        alignItems: 'center',
        paddingHorizontal: 12,
        paddingVertical: 6,
        minHeight: 64,
    },
    micButton: { padding: 6, marginLeft: 2 },
    input: {
        flex: 1,
        minWidth: 0,
        backgroundColor: 'transparent',
        paddingHorizontal: 8,
        paddingVertical: 0,
        fontSize: 16,
        marginRight: 4,
        maxHeight: 120,
        color: colors.text,
        textAlignVertical: 'center',
        lineHeight: 22,
        ...Platform.select({
            web: {
                lineHeight: '22px',
                outlineStyle: 'none',
                outlineWidth: 0,
            }
        })
    },
    editStopped: { flexDirection: 'row', alignItems: 'center', alignSelf: 'flex-start', gap: 4, minHeight: 44 },
    editStoppedText: { fontSize: 13, color: colors.action },
    searchUsage: { color: colors.textSecondary, fontSize: 12, lineHeight: 18, textAlign: 'center', paddingTop: 8 },
    interruptedLabel: {
        marginTop: 4,
        fontSize: 11,
        color: colors.textTertiary,
    },
    sendButton: {
        borderRadius: 16,
        width: 44,
        height: 44,
        justifyContent: 'center',
        alignItems: 'center',
        backgroundColor: colors.primaryLight,
    },

    // 빈 상태 화면 스타일
    centeredInputContainer: {
        flex: 1,
        justifyContent: 'center',
        paddingBottom: Platform.OS === 'ios' ? 24 : 16,
        ...Platform.select({ web: { paddingBottom: 40 } })
    },
    webCenteredInputContainer: {
        backgroundColor: colors.background,
        paddingHorizontal: 28,
    },
    emptyStateContent: {
        alignItems: 'center',
        marginBottom: 32,
        paddingHorizontal: 20,
    },
    emptyStateContainer: { flex: 1, justifyContent: 'center', alignItems: 'center', padding: 20 },
    emptyTitle: { fontSize: 28, fontWeight: 'bold', color: colors.text, marginBottom: 30 },
    webEmptyTitle: {
        fontSize: 32,
        fontWeight: '500',
        color: colors.text,
        marginBottom: 14,
    },
    webHeroBadge: {
        flexDirection: 'row',
        alignItems: 'center',
        gap: 6,
        paddingHorizontal: 12,
        paddingVertical: 7,
        borderRadius: 8,
        backgroundColor: colors.primaryLight,
        borderWidth: 1,
        borderColor: colors.borderHighlight,
        marginBottom: 18,
    },
    webHeroBadgeText: {
        color: colors.action,
        fontSize: 12,
        fontWeight: '600',
    },
    webEmptySubtitle: {
        maxWidth: 560,
        textAlign: 'center',
        color: colors.textSecondary,
        fontSize: 14,
        lineHeight: 22,
        marginBottom: 28,
    },
    suggestionChips: { flexDirection: 'row', gap: 10, flexWrap: 'wrap', justifyContent: 'center' },
    suggestionChip: { paddingHorizontal: 16, paddingVertical: 10, borderRadius: 10, borderWidth: 1, borderColor: colors.border, backgroundColor: colors.surface },
    suggestionText: { color: colors.textSecondary, fontSize: 14, fontWeight: '500' },

    // 모달 스타일
    modalOverlay: { flex: 1, backgroundColor: colors.overlay, justifyContent: 'flex-end' },
    modalContent: { backgroundColor: colors.surface, borderTopLeftRadius: 24, borderTopRightRadius: 24, padding: 24, paddingBottom: 40 },
    renameModalContent: { backgroundColor: colors.surface, borderTopLeftRadius: 24, borderTopRightRadius: 24, padding: 24, paddingBottom: 40 },
    modalHeaderTitleRow: { flexDirection: 'row', alignItems: 'center', gap: 8, marginBottom: 16 },
    modalTitle: { fontSize: 20, fontWeight: 'bold', color: colors.text },
    recipeCard: { backgroundColor: colors.surfaceAlt, padding: 16, borderRadius: 12, borderLeftWidth: 4, borderLeftColor: colors.borderHighlight, marginBottom: 20 },
    titleInput: { fontSize: 16, color: colors.text, fontWeight: 'bold', borderBottomWidth: 1, borderBottomColor: colors.border, paddingVertical: 4, marginBottom: 8 },
    recipePreviewHint: { fontSize: 12, color: colors.textSecondary, marginTop: 4 },
    mealSaveError: { color: colors.error, fontSize: 14, marginTop: 12 },
    mealReplaceNotice: { color: colors.warning, fontSize: 14, lineHeight: 20, marginTop: 12 },
    recipePreview: { fontSize: 16, color: colors.text, fontWeight: '500' },
    inputLabel: { fontSize: 14, fontWeight: 'bold', color: colors.textSecondary, marginBottom: 8, marginLeft: 4 },
    selectionRow: { flexDirection: 'row', gap: 10, marginBottom: 20 },
    selectButton: { flex: 1, paddingVertical: 12, borderRadius: 12, backgroundColor: colors.surfaceAlt, alignItems: 'center', borderWidth: 1, borderColor: colors.border },
    selectButtonActive: { backgroundColor: colors.primaryLight, borderColor: colors.primary },
    selectButtonText: { fontSize: 14, color: colors.textSecondary, fontWeight: '600' },
    selectButtonTextActive: { color: colors.primary, fontWeight: 'bold' },
    modalActions: { flexDirection: 'row', gap: 12, marginTop: 8 },
    cancelButton: { flex: 1, padding: 16, backgroundColor: colors.surfaceAlt, borderRadius: 12, alignItems: 'center' },
    confirmButton: { flex: 2, padding: 16, backgroundColor: colors.primary, borderRadius: 12, alignItems: 'center' },
    cancelButtonText: { color: colors.textSecondary, fontWeight: '600' },
    confirmButtonText: { color: colors.onPrimary, fontWeight: 'bold', fontSize: 16 },

    // 요리 모드 스타일
    cookingModeButton: {
        width: 44,
        height: 44,
        borderRadius: 22,
        backgroundColor: colors.primaryLight,
        justifyContent: 'center',
        alignItems: 'center',
        borderWidth: 2,
        borderColor: colors.borderHighlight,
        position: 'relative',
    },
    activeBadge: {
        backgroundColor: 'rgba(255, 255, 255, 0.2)',
        paddingHorizontal: 6,
        paddingVertical: 2,
        borderRadius: 4,
        marginLeft: 8,
    },
    activeBadgeText: {
        color: colors.onPrimary,
        fontSize: 11,
        fontWeight: '600',
    },
    toggleDotOn: {
        backgroundColor: colors.primary
    },
    toggleDotOff: {
        backgroundColor: colors.disabled
    }
});
