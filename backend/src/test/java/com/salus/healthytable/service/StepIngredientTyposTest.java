package com.salus.healthytable.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 조리 단계 재료 연결의 한 글자 오타 교정 테스트입니다. 애매하면 고치지 않고 검증기에 맡겨야 합니다. */
class StepIngredientTyposTest {

    @ParameterizedTest
    @CsvSource({"마늘,마반", "물엿,물엣", "고춧가루,고춧기루"})
    void correctsOneLetterTypoOfTheOnlyCandidate(String declared, String typo) {
        assertThat(names(StepIngredientTypos.correct(request(), draft("재료를 섞습니다", typo, declared, "두부"), word -> false)))
                .containsExactly(declared);
    }

    @Test
    void leavesAmbiguousOrVisibleOrSafetyWordsForTheValidator() {
        // 후보가 둘
        assertUnchanged(draft("재료를 섞습니다", "대구", "대파", "대추"), false);
        // 문장에 실제로 쓰라고 적힌 재료
        assertUnchanged(draft("대추를 넣습니다", "대추", "대파"), false);
        assertUnchanged(draft("대 추를 넣습니다", "대추", "대파"), false);
        // 안전 판단에 쓰일 수 있는 낱말
        assertUnchanged(draft("재료를 섞습니다", "대두", "대파"), true);
        // 첫 글자나 길이가 다르거나 두 글자가 다름
        assertUnchanged(draft("재료를 섞습니다", "바늘", "마늘"), false);
        assertUnchanged(draft("재료를 섞습니다", "마", "마늘"), false);
        assertUnchanged(draft("재료를 섞습니다", "고추장류", "고춧가루"), false);
        // 이미 재료 목록에 있는 이름과 별칭
        assertUnchanged(draft("재료를 섞습니다", "달걀", "계란"), false);
    }

    // 빼거나 바꿔 달라고 한 재료와 겹치면 고치지 않습니다.
    @Test
    void leavesWordsOfRequestedChangesAlone() {
        GeneratedRecipeDraft draft = draft("재료를 섞습니다", "대추", "대파");
        assertThat(StepIngredientTypos.correct(request("대추"), draft, word -> false)).isSameAs(draft);
        assertThat(names(StepIngredientTypos.correct(request(), draft, word -> false))).containsExactly("대파");
    }

    private static RecipeGenerationRequest request(String... excluded) {
        return new RecipeGenerationRequest(RecipeGenerationRequest.Mode.CREATE, "덮밥", "덮밥", List.of(), "", "",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), List.of(), List.of(), List.of()),
                "", List.of(), List.of(excluded), List.of());
    }

    private static void assertUnchanged(GeneratedRecipeDraft draft, boolean mayMatter) {
        assertThat(StepIngredientTypos.correct(request(), draft, word -> mayMatter)).isSameAs(draft);
    }

    private static List<String> names(GeneratedRecipeDraft draft) {
        return draft.steps().get(0).ingredientNames();
    }

    private static GeneratedRecipeDraft draft(String instruction, String used, String... declared) {
        return new GeneratedRecipeDraft("덮밥", "간단한 덮밥", 2, 10, null, 1,
                java.util.Arrays.stream(declared).map(name -> new GeneratedIngredient(name, "1개")).toList(),
                List.of(new GeneratedCookingStep(1, instruction, "무가열", null, 0, null, null, List.of(used))), List.of());
    }
}
