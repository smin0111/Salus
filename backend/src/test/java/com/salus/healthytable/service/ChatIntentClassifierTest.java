package com.salus.healthytable.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ChatIntentClassifier}의 레시피 요청 판별을 확인합니다.
 */
class ChatIntentClassifierTest {

    private final ChatIntentClassifier classifier = new ChatIntentClassifier();

    // 재료를 빼거나 바꾸는 "말고"·"대신"은 레시피 요청입니다(2026-10-14 "깍두기 레시피 알려줘, 무 말고 …"가 일반 대화로 감).
    @Test
    void ingredientExclusionOrSubstitutionStaysRecipeRequest() {
        assertThat(classifier.classify("깍두기 레시피 알려줘, 무 말고 다른 건 다 괜찮아"))
                .isEqualTo(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        assertThat(classifier.classify("버터 대신 올리브유로 만드는 파스타 레시피"))
                .isEqualTo(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
    }

    // 레시피·요리 자체를 돌리는 말은 일반 대화입니다.
    @Test
    void redirectingAwayFromRecipesIsGeneralChat() {
        assertThat(classifier.classify("레시피 말고 그냥 얘기하자")).isEqualTo(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        assertThat(classifier.classify("요리 대신 다른 얘기 하자 레시피는 됐어")).isEqualTo(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        assertThat(classifier.classify("레시피 싫어")).isEqualTo(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
    }

    // 끼니만 말한 요청도 메뉴 추천입니다(2026-10-15 베타: 첫 화면 버튼 "간단한 10분 컷 아침 식사"가 일반 대화로 감).
    @Test
    void mealTimeRequestIsMenuRecommendation() {
        assertThat(classifier.classify("간단한 10분 컷 아침 식사")).isEqualTo(ChatIntentClassifier.ChatIntent.MENU_RECOMMENDATION);
        assertThat(classifier.classify("아침메뉴 뭐가 좋을까")).isEqualTo(ChatIntentClassifier.ChatIntent.MENU_RECOMMENDATION);
        assertThat(classifier.classify("점심 식사로 먹을 거")).isEqualTo(ChatIntentClassifier.ChatIntent.MENU_RECOMMENDATION);
    }

    @Test
    void aFoodCategoryDoesNotDetermineTheRequestedAction() {
        assertThat(classifier.classify("자몽주스는 어떻게 보관해?"))
                .isEqualTo(ChatIntentClassifier.ChatIntent.COOKING_QUESTION);
        assertThat(classifier.classify("청포도 에이드"))
                .isEqualTo(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        assertThat(classifier.classify("자몽주스 만드는 법 알려줘"))
                .isEqualTo(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
    }

    // 2026-12-16 경로 판정 세트에서 놓친 표현들입니다.
    @org.junit.jupiter.api.Test
    void recipeMenuAndCookingQuestionPhrasesFromTheRoutingSet() {
        assertThat(classifier.classify("된장찌개 어떻게 끓여?")).isEqualTo(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        assertThat(classifier.classify("생일 축하 문구 만들어줘")).isEqualTo(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        assertThat(classifier.classify("잡채 만드는 순서 알려줘")).isEqualTo(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        assertThat(classifier.classify("다이어트 식단 만들어줘")).isEqualTo(ChatIntentClassifier.ChatIntent.MENU_RECOMMENDATION);
        assertThat(classifier.classify("야식 뭐 먹을까")).isEqualTo(ChatIntentClassifier.ChatIntent.MENU_RECOMMENDATION);
        assertThat(classifier.classify("오늘 점심 뭐가 좋을까")).isEqualTo(ChatIntentClassifier.ChatIntent.MENU_RECOMMENDATION);
        assertThat(classifier.classify("닭가슴살로 만들 수 있는 요리 알려줘")).isEqualTo(ChatIntentClassifier.ChatIntent.MENU_RECOMMENDATION);
        assertThat(classifier.classify("밥물은 얼마나 넣어야 해?")).isEqualTo(ChatIntentClassifier.ChatIntent.COOKING_QUESTION);
        assertThat(classifier.classify("계란은 몇 분 삶아야 반숙이야?")).isEqualTo(ChatIntentClassifier.ChatIntent.COOKING_QUESTION);
        assertThat(classifier.classify("저염 식단에 넣을 된장찌개 레시피 알려줘")).isEqualTo(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        assertThat(classifier.classify("저염 식단에 넣을 된장찌개 끓이는 법을 정리해서 만들어줘")).isEqualTo(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        assertThat(classifier.classify("저염 식단에 넣을 된장찌개 만들어줘")).isNotEqualTo(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        assertThat(classifier.classify("식단 레시피 말고 그냥 얘기하자")).isEqualTo(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        assertThat(classifier.classify("안녕")).isEqualTo(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
    }
}
