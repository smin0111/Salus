package com.salus.healthytable.service;

import org.springframework.stereotype.Component;

/**
 * 채팅 메시지의 의도(레시피 요청, 메뉴 추천, 요리 질문, 일반 대화)를 키워드 규칙으로 분류합니다.
 *
 * LLM을 부르지 않는 단순 규칙 기반이라 빠르지만, 표현이 다양하면 틀릴 수 있습니다.
 * 분류 결과에 따라 ChatService가 레시피 생성 파이프라인을 탈지, 일반 대화로 답할지 결정합니다.
 */
@Component
public class ChatIntentClassifier {

    // "레시피 말고", "그건 싫어"처럼 요청을 거절하거나 방향을 바꾸는 표현
    // "말고"·"대신"은 레시피·요리 자체를 돌릴 때만 봅니다. "깍두기 레시피, 무 말고"(재료 빼기)나 "버터 대신 올리브유로
    // 만드는 파스타 레시피"(재료 바꾸기)는 레시피 요청입니다(2026-10-14 일반 대화로 가서 180초 뒤 응답 없음).
    private static final String[] NEGATIVE_OR_REDIRECT_PHRASES = {
            "안땡겨", "싫어", "레시피말고", "레시피는말고", "요리말고", "아니", "레시피대신", "요리대신", "별로", "귀찮아"
    };

    // 조리 방법을 요청하는 표현. 음식 종류만 있는 입력은 ChatService에서 알려진 요리인지 확인합니다.
    private static final String[] RECIPE_KEYWORDS = {
            "레시피", "만드는법", "만드는방법", "조리법", "어떻게만들어", "끓이는법", "굽는법",
            // 2026-12-16 경로 판정 세트: "된장찌개 어떻게 끓여?", "잡채 만드는 순서"가 레시피로 가지 않음.
            // "만들어줘"는 넣지 않습니다. "생일 축하 문구 만들어줘", "식단 만들어줘"까지 레시피가 됩니다.
            "어떻게끓여", "어떻게끓이", "만드는순서"
    };

    // 끼니·야식을 말하며 무엇을 먹을지 묻는 표현("야식 뭐 먹을까", "오늘 점심 뭐가 좋을까")
    private static final java.util.regex.Pattern MEAL_CHOICE = java.util.regex.Pattern.compile(
            "(?:아침|점심|저녁|야식|간식|브런치).*(?:뭐먹|뭐가좋|뭘먹|뭐해먹)|뭐먹을까|뭐해먹지|만들수있는요리");

    private static final java.util.regex.Pattern COOKING_AMOUNT = java.util.regex.Pattern.compile(
            "얼마나(?:넣|삶|끓|익|구|볶|재우|불리)|몇분(?:삶|끓|익|구|볶|돌리)|몇도(?:에|로)");

    // 채팅 의도 종류
    public enum ChatIntent {
        RECIPE_REQUEST,       // 레시피/조리법 직접 요청
        MENU_RECOMMENDATION,  // 메뉴 추천 요청
        GENERAL_CHAT,         // 잡담 및 일반 질답
        COOKING_QUESTION      // 요리 관련 일반 상식 질문
    }

    /**
     * 메시지를 분류합니다. 검사 순서(레시피 → 메뉴 추천 → 요리 질문 → 일반 대화)가 곧 우선순위입니다.
     */
    public ChatIntent classify(String message) {
        if (message == null || message.isBlank()) {
            return ChatIntent.GENERAL_CHAT;
        }

        // 공백 제거 및 소문자 정형화
        String cleanMsg = message.replaceAll("\\s+", "").toLowerCase();

        // 1. 레시피 요청 판별
        if (containsAny(cleanMsg, RECIPE_KEYWORDS)) {
            // 레시피 키워드가 있어도 부정/전환 표현이 함께 있으면 레시피 생성 대신 일반 대화로 처리합니다.
            if (containsAny(cleanMsg, NEGATIVE_OR_REDIRECT_PHRASES)) {
                return ChatIntent.GENERAL_CHAT;
            }
            return ChatIntent.RECIPE_REQUEST;
        }

        // 2. 메뉴 추천 판별
        // "간단한 10분 컷 아침 식사"처럼 끼니만 말한 요청도 메뉴 추천입니다(2026-10-15 베타: 첫 화면 버튼이 일반 대화로 가서 자기소개만 답함).
        if (cleanMsg.contains("추천") || cleanMsg.contains("뭐먹지")
                || cleanMsg.contains("아침메뉴") || cleanMsg.contains("점심메뉴") || cleanMsg.contains("저녁메뉴")
                || cleanMsg.contains("아침식사") || cleanMsg.contains("점심식사") || cleanMsg.contains("저녁식사")
                || cleanMsg.contains("식단") || MEAL_CHOICE.matcher(cleanMsg).find()) {
            return ChatIntent.MENU_RECOMMENDATION;
        }

        // 3. 요리 일반 질문 판별
        // "밥물은 얼마나 넣어야 해?", "몇 분 삶아야 반숙이야?"처럼 양·시간을 묻는 질문도 요리 질문입니다.
        if (cleanMsg.contains("왜") || cleanMsg.contains("어떻게") || cleanMsg.contains("보관")
                || cleanMsg.contains("차이") || cleanMsg.contains("대체")
                || COOKING_AMOUNT.matcher(cleanMsg).find()) {
            return ChatIntent.COOKING_QUESTION;
        }

        return ChatIntent.GENERAL_CHAT;
    }

    // 키워드 중 하나라도 메시지에 포함되어 있으면 true입니다.
    private boolean containsAny(String message, String[] keywords) {
        for (String keyword : keywords) {
            if (message.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
