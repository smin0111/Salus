package com.salus.healthytable.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 총 조리 시간의 덧셈 실수를 맞추는 테스트입니다. 어느 쪽이 틀렸는지 알 수 없으면 그대로 두어야 합니다. */
class CookingTimeTotalTest {

    // 2026-12-27 qwen3:8b 첫 초안에서 나온 값입니다.
    @Test
    void raisesTotalToTheSumOfStepsAndKeepsEverythingElse() {
        GeneratedRecipeDraft draft = draft("김치찌개", "신김치로 끓인 찌개", 25, 5, 10, 10, 5, 5, 5);
        GeneratedRecipeDraft aligned = CookingTimeTotal.align(request("김치찌개 레시피 알려줘"), draft);

        assertThat(aligned.cookingTimeMinutes()).isEqualTo(40);
        assertThat(aligned.steps()).isEqualTo(draft.steps());
        assertThat(aligned.ingredients()).isEqualTo(draft.ingredients());
        assertThat(aligned.title()).isEqualTo(draft.title());
        assertThat(aligned.servings()).isEqualTo(draft.servings());
        assertThat(aligned.caloriesKcal()).isEqualTo(draft.caloriesKcal());
        assertThat(RecipeDraftValidator.stepMinutesExceedTotal(aligned)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"30,33", "20,15"}) // 허용 오차 안이거나 합계가 더 짧음
    void leavesValidTotalsAlone(int total, int step) {
        assertUnchanged("김치찌개 레시피 알려줘", draft("김치찌개", "설명", total, step));
    }

    // 두 배를 넘으면 단계 시간의 단위가 틀렸을 수 있어 검증기가 거절하게 둡니다.
    @Test
    void leavesImplausibleStepTimesForTheValidator() {
        GeneratedRecipeDraft draft = draft("김치찌개", "설명", 20, 41);
        assertUnchanged("김치찌개 레시피 알려줘", draft);
        assertThat(RecipeDraftValidator.stepMinutesExceedTotal(draft)).isTrue();
        assertUnchanged("김치찌개 레시피 알려줘", draft("곰국", "설명", 1000, 1441));
    }

    @ParameterizedTest
    @ValueSource(strings = {"15분 안에 되는 김치찌개", "한 시간 걸리는 김치찌개", "십 분 요리", "빨리 되는 김치찌개",
            "서른 분 안에 만드는 요리", "네 시간 끓이는 찌개", "30 min 김치찌개", "1 Hour stew", "마흔다섯 분 요리", "300초 안에 만드는 요리", "사십오 초 안에 만드는 요리", "사십오초만에 되는 요리", "사십오초로 제한해 줘", "서른 초 안에 만드는 요리", "다섯 초만에 완성되는 요리", "사십오초에 완성되는 요리", "300 seconds stew", "삼십여 분 요리", "30m 김치찌개", "초스피드 찌개", "점심시간에 먹을 찌개"})
    void leavesRequestsThatMentionTimeForTheValidator(String message) {
        assertUnchanged(message, draft("김치찌개", "설명", 25, 40));
    }

    @Test
    void leavesDraftsWhoseVisibleTextStatesATime() {
        assertUnchanged("김치찌개", draft("25분 김치찌개", "설명", 25, 40));
        assertUnchanged("김치찌개", draft("김치찌개", "25분이면 완성돼요", 25, 40));
        // "전분만으로", "당분 이내"의 '분'은 시간이 아닙니다(실측: 감자전 설명의 "감자 전분만으로" 때문에 맞추지 못했음).
        assertThat(CookingTimeTotal.align(request("밀가루 없이 감자전 부쳐줘"),
                draft("감자전", "밀가루 없이 감자 전분만으로 만든 감자전", 20, 25)).cookingTimeMinutes()).isEqualTo(25);
        // "2인분", "충분히"는 시간이 아닙니다.
        assertThat(CookingTimeTotal.align(request("오이 초무침 2인분"), draft("오이 초무침", "새콤한 무침", 25, 40))
                .cookingTimeMinutes()).isEqualTo(40);
        assertThat(CookingTimeTotal.align(request("김치찌개 2인분"), draft("김치찌개", "충분히 끓인 찌개", 25, 40))
                .cookingTimeMinutes()).isEqualTo(40);
    }

    @Test
    void acceptsMissingValues() {
        assertThat(CookingTimeTotal.align(request("김치찌개"), null)).isNull();
        assertUnchanged("김치찌개", draft("김치찌개", "설명", null, 40));
        GeneratedRecipeDraft noSteps = new GeneratedRecipeDraft("김치찌개", "설명", 2, 20, null, 1, List.of(), null, List.of());
        assertUnchanged("김치찌개", noSteps);
    }

    private static void assertUnchanged(String message, GeneratedRecipeDraft draft) {
        assertThat(CookingTimeTotal.align(request(message), draft)).isSameAs(draft);
    }

    private static RecipeGenerationRequest request(String message) {
        return new RecipeGenerationRequest(RecipeGenerationRequest.Mode.CREATE, message, "김치찌개", List.of(), "", "",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), List.of(), List.of(), List.of()),
                "", List.of(), List.of(), List.of());
    }

    private static GeneratedRecipeDraft draft(String title, String description, Integer total, Integer... minutes) {
        return new GeneratedRecipeDraft(title, description, 2, total, 300, 1,
                List.of(new GeneratedIngredient("김치", "200g")),
                Arrays.stream(minutes).map(value -> new GeneratedCookingStep(1, "김치를 끓입니다", "중불", value,
                        "국물이 끓는 상태", "", List.of("김치"))).toList(),
                List.of());
    }
}
