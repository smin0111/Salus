package com.salus.healthytable.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link RecipeDraftValidator} 테스트입니다. 규칙마다 통과/실패 예시와 실패 코드를 확인합니다.
 */
class RecipeDraftValidatorTest {

    private final RecipeDraftValidator validator = new RecipeDraftValidator();

    // 조리 단계에서 쓴 재료가 재료 목록에 없으면 실패해야 합니다.
    @Test
    void stepIngredientNotDeclaredFailsValidation() {
        GeneratedRecipeDraft draft = draft(
                "감자구이",
                List.of(new GeneratedIngredient("감자", "2개")),
                List.of(new GeneratedCookingStep(1, "감자와 버터를 팬에 넣습니다", "중불", 3, "감자가 노릇한 상태", "타면 불을 낮추세요", List.of("감자", "버터"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(request("감자구이", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.retryable()).isTrue();
        assertThat(result.codes()).contains("STEP_INGREDIENT_NOT_DECLARED");
    }

    // 조리 설명 속 단어를 재료로 추측하지 않아야 합니다.
    @Test
    void instructionTokensAreNotGuessedAsIngredients() {
        GeneratedRecipeDraft draft = draft(
                "감자볶음",
                List.of(new GeneratedIngredient("감자", "2개")),
                List.of(new GeneratedCookingStep(1, "감자를 잘게 썰어 5분 볶는다", "중불", 5, "감자가 익은 상태", "타면 불을 줄이세요", List.of("감자"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(request("감자볶음", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isTrue();
        assertThat(result.reasons()).doesNotContain("잘게", "썰어", "5분");
    }

    // 달걀과 계란은 같은 재료로 인정해야 합니다.
    @Test
    void eggAndGyeranAreAliases() {
        GeneratedRecipeDraft draft = draft(
                "계란찜",
                List.of(new GeneratedIngredient("계란", "2개"), new GeneratedIngredient("물", "100ml")),
                List.of(new GeneratedCookingStep(1, "달걀과 물을 섞습니다", "약불", 5, "부드럽게 굳은 상태", "덜 익으면 1분 더 익히세요", List.of("달걀", "물"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(request("계란찜", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isTrue();
    }

    // 불을 쓰지 않는 음료는 불 세기 없이 통과해야 합니다.
    @Test
    void noHeatBeveragePassesWithoutHeatLevel() {
        GeneratedRecipeDraft draft = draft(
                "청포도 에이드",
                List.of(new GeneratedIngredient("청포도 베이스", "45g"), new GeneratedIngredient("사이다", "160ml")),
                List.of(new GeneratedCookingStep(
                        1,
                        "청포도 베이스와 사이다를 잔에 붓습니다",
                        null,
                        null,
                        "차갑게 섞인 상태",
                        "탄산은 마지막에 천천히 부으세요",
                        List.of("청포도 베이스", "사이다"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(request("청포도 에이드", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isTrue();
    }

    // 무가열 음료에 불 세기가 있으면 실패해야 합니다.
    @Test
    void noHeatBeverageWithHeatLevelFailsValidation() {
        GeneratedRecipeDraft draft = draft(
                "청포도 에이드",
                List.of(new GeneratedIngredient("청포도 베이스", "45g"), new GeneratedIngredient("사이다", "160ml")),
                List.of(new GeneratedCookingStep(1, "청포도 베이스와 사이다를 잔에 붓습니다", "중불", 1, "섞인 상태", "넘치면 잠시 기다리세요")));

        RecipeDraftValidator.ValidationResult result = validator.validate(request("청포도 에이드", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("NO_HEAT_HAS_HEAT_LEVEL");
    }

    // 대체 후 재료는 재료 목록과 조리 단계 모두에 있어야 합니다.
    @Test
    void substitutionTargetMustRemainInIngredientsAndSteps() {
        GeneratedRecipeDraft draft = draft(
                "알룰로스 토마토 샐러드",
                List.of(new GeneratedIngredient("토마토", "1개"), new GeneratedIngredient("알룰로스", "1작은술")),
                List.of(new GeneratedCookingStep(1, "토마토에 알룰로스를 넣고 섞습니다", null, null, "고르게 섞인 상태", "너무 달면 토마토를 더 넣으세요", List.of("토마토", "알룰로스"))),
                List.of(new RecipeAdjustment(
                        "SUBSTITUTION",
                        "설탕",
                        "알룰로스",
                        "알룰로스는 단맛이 달라 처음에는 적게 넣습니다.",
                        "설탕 1작은술 대신 알룰로스 1작은술부터 넣고 맛을 확인합니다.")));

        RecipeDraftValidator.ValidationResult result = validator.validate(request(
                "토마토 샐러드",
                List.of(),
                List.of(new RecipeGenerationRequest.IngredientSubstitution("설탕", "알룰로스")),
                List.of()), draft);

        assertThat(result.valid()).isTrue();
    }

    // 영어 단위 tbsp는 큰술로 정규화되어야 합니다.
    @Test
    void englishTablespoonIsNormalizedToKoreanUnit() {
        GeneratedIngredient ingredient = new GeneratedIngredient("고추장", 2.0, "tbsp", null);
        RecipeDraftMapper mapper = new RecipeDraftMapper();

        assertThat(ingredient.normalizedUnit()).isEqualTo("큰술");
        assertThat(mapper.toIngredientLines(List.of(ingredient))).containsExactly("고추장 2큰술");
    }

    // 알 수 없는 단위는 실패해야 합니다.
    @Test
    void unknownEnglishUnitFailsValidation() {
        GeneratedRecipeDraft draft = draft(
                "제육볶음",
                List.of(new GeneratedIngredient("돼지고기", "300g"), new GeneratedIngredient("고추장", 1.0, "bsp", null)),
                List.of(new GeneratedCookingStep(1, "돼지고기와 고추장을 볶습니다", "중불", 5, "양념이 배인 상태", "타면 불을 낮추세요", List.of("돼지고기", "고추장"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(request("제육볶음", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("INGREDIENT_UNIT_UNKNOWN");
    }

    // medium-high 불 세기는 중강불로 정규화되어야 합니다.
    @Test
    void mediumHighHeatLevelIsNormalized() {
        GeneratedCookingStep step = new GeneratedCookingStep(1, "팬을 달군 뒤 볶습니다", "medium-high", 3, "향이 올라온 상태", "타면 중불로 낮추세요", List.of("감자"));
        GeneratedRecipeDraft draft = draft(
                "감자볶음",
                List.of(new GeneratedIngredient("감자", "2개")),
                List.of(step));

        RecipeDraftValidator.ValidationResult result = validator.validate(request("감자볶음", List.of(), List.of(), List.of()), draft);

        assertThat(step.normalizedHeatLevel()).isEqualTo("중강불");
        assertThat(result.valid()).isTrue();
    }

    // 무가열 음료에 medium(중불)이 들어가면 정규화 후에도 실패해야 합니다.
    @Test
    void noHeatBeverageWithMediumFailsAfterNormalization() {
        GeneratedRecipeDraft draft = draft(
                "바나나 스무디",
                List.of(new GeneratedIngredient("바나나", "1개"), new GeneratedIngredient("우유", "200ml")),
                List.of(new GeneratedCookingStep(1, "바나나와 우유를 갈아줍니다", "medium", 1, "부드러운 상태", "덩어리가 남으면 더 갈아주세요", List.of("바나나", "우유"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(request("바나나 스무디", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("NO_HEAT_HAS_HEAT_LEVEL");
    }

    // 대체 요청에 수량 조정 설명이 없으면 QUANTITY_ADJUSTMENT_MISSING 코드로 실패해야 합니다.
    @Test
    void substitutionWithoutQuantityAdjustmentFailsWithSpecificCode() {
        GeneratedRecipeDraft draft = draft(
                "알룰로스 제육볶음",
                List.of(new GeneratedIngredient("돼지고기", "300g"), new GeneratedIngredient("알룰로스", "1작은술")),
                List.of(new GeneratedCookingStep(1, "돼지고기에 알룰로스를 넣고 볶습니다", "중불", 5, "돼지고기가 중심까지 익고 양념이 고르게 배인 상태", "타면 물을 조금 넣으세요", List.of("돼지고기", "알룰로스"))),
                List.of(new RecipeAdjustment(
                        "SUBSTITUTION",
                        "설탕",
                        "알룰로스",
                        "알룰로스는 단맛이 다를 수 있어 조절합니다.",
                        null)));

        RecipeDraftValidator.ValidationResult result = validator.validate(request(
                "제육볶음",
                List.of(),
                List.of(new RecipeGenerationRequest.IngredientSubstitution("설탕", "알룰로스")),
                List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("QUANTITY_ADJUSTMENT_MISSING");
    }

    // "substitution" 같은 의미 없는 값은 수량 조정 설명으로 인정하지 않아야 합니다.
    @Test
    void substitutionLabelIsNotAcceptedAsQuantityAdjustment() {
        GeneratedRecipeDraft draft = draft(
                "알룰로스 제육볶음",
                List.of(new GeneratedIngredient("돼지고기", "300g"), new GeneratedIngredient("알룰로스", "1작은술")),
                List.of(new GeneratedCookingStep(1, "돼지고기에 알룰로스를 넣고 볶습니다", "중불", 5, "돼지고기가 중심까지 익고 양념이 배인 상태", "타면 물을 조금 넣으세요", List.of("돼지고기", "알룰로스"))),
                List.of(new RecipeAdjustment(
                        "SUBSTITUTION",
                        "설탕",
                        "알룰로스",
                        "알룰로스는 단맛이 다를 수 있어 조절합니다.",
                        "SUBSTITUTE")));

        RecipeDraftValidator.ValidationResult result = validator.validate(request(
                "제육볶음",
                List.of(),
                List.of(new RecipeGenerationRequest.IngredientSubstitution("설탕", "알룰로스")),
                List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("QUANTITY_ADJUSTMENT_MISSING");
    }

    // 제외한 재료를 조리 지시에서 사용하면 실패해야 합니다.
    @Test
    void excludedIngredientUsedInInstructionFails() {
        GeneratedRecipeDraft draft = draft(
                "양파 없는 제육볶음",
                List.of(new GeneratedIngredient("돼지고기", "300g"), new GeneratedIngredient("대파", "1대")),
                List.of(new GeneratedCookingStep(1, "양파를 넣고 돼지고기와 볶습니다", "중불", 5, "고기가 익은 상태", "타면 불을 낮추세요", List.of("돼지고기", "대파"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(request("제육볶음", List.of("양파"), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("EXCLUDED_INGREDIENT_REMAINED");
    }

    // "양파 없이"처럼 제외를 설명하는 문장은 실패로 보지 않아야 합니다.
    @Test
    void excludedIngredientNegationInInstructionDoesNotFail() {
        GeneratedRecipeDraft draft = draft(
                "양파 없는 제육볶음",
                List.of(new GeneratedIngredient("돼지고기", "300g"), new GeneratedIngredient("대파", "1대")),
                List.of(new GeneratedCookingStep(1, "양파 없이 대파와 돼지고기를 볶아 향을 보완합니다", "중불", 5, "돼지고기가 중심까지 익고 대파 향이 올라온 상태", "타면 불을 낮추세요", List.of("돼지고기", "대파"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(request("제육볶음", List.of("양파"), List.of(), List.of()), draft);

        assertThat(result.valid()).isTrue();
    }

    // 제외한 재료가 재료 목록에 남아 있으면 실패해야 합니다.
    @Test
    void excludedIngredientRemainingFailsValidation() {
        GeneratedRecipeDraft draft = draft(
                "설탕 없는 샐러드",
                List.of(new GeneratedIngredient("토마토", "1개"), new GeneratedIngredient("설탕", "1작은술")),
                List.of(new GeneratedCookingStep(1, "토마토에 설탕을 넣고 섞습니다", null, null, "고르게 섞인 상태", "너무 달면 토마토를 더 넣으세요")));

        RecipeDraftValidator.ValidationResult result = validator.validate(request("토마토 샐러드", List.of("설탕"), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("EXCLUDED_INGREDIENT_REMAINED");
    }

    // 요청한 요리 이름과 생성된 제목이 일치해야 합니다.
    @Test
    void requestedDishAndGeneratedTitleMustMatch() {
        GeneratedRecipeDraft draft = draft(
                "된장찌개",
                List.of(new GeneratedIngredient("된장", "2큰술"), new GeneratedIngredient("두부", "1모")),
                List.of(new GeneratedCookingStep(
                        1,
                        "된장과 두부를 넣고 끓입니다",
                        "중불",
                        8,
                        "두부가 따뜻해지고 국물이 고르게 끓는 상태",
                        "국물이 짜면 물을 조금 보충하세요",
                        List.of("된장", "두부"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("김치찌개", List.of(), List.of(), List.of()),
                draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("TITLE_MISMATCH");
    }

    // 요청한 요리를 다른 종류의 요리(예: 김치 → 김치볶음밥)로 바꾸면 실패해야 합니다.
    @Test
    void requestedDishCannotBeChangedIntoAnotherDishType() {
        GeneratedRecipeDraft draft = draft(
                "김치찌개 볶음밥",
                List.of(new GeneratedIngredient("김치", "200g"), new GeneratedIngredient("밥", "1공기")),
                List.of(new GeneratedCookingStep(
                        1,
                        "김치와 밥을 팬에서 볶습니다",
                        "중불",
                        5,
                        "밥알에 김치 양념이 고르게 배인 상태",
                        "밥이 달라붙으면 식용유를 조금 보충하세요",
                        List.of("김치", "밥"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("김치찌개", List.of(), List.of(), List.of()),
                draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("TITLE_MISMATCH");
    }

    // 실제로 따라 할 수 있는 레시피가 되려면 인분 수와 조리 시간이 필수여야 합니다.
    @Test
    void servingsAndCookingTimeAreRequiredForExecutableRecipe() {
        GeneratedRecipeDraft draft = new GeneratedRecipeDraft(
                "감자구이",
                "감자를 굽는 요리입니다.",
                null,
                null,
                180,
                1,
                List.of(new GeneratedIngredient("감자", "2개")),
                List.of(new GeneratedCookingStep(
                        1,
                        "감자를 팬에 올려 굽습니다",
                        "중불",
                        8,
                        "감자 중심까지 부드럽게 익고 표면이 노릇한 상태",
                        "겉만 타면 불을 낮추고 뚜껑을 덮으세요",
                        List.of("감자"))),
                List.of());

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("감자구이", List.of(), List.of(), List.of()),
                draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("SERVINGS_REQUIRED", "COOKING_TIME_REQUIRED");
    }

    // 0 이하의 재료 수량은 거부해야 합니다.
    @Test
    void zeroOrNegativeIngredientAmountIsRejected() {
        GeneratedRecipeDraft draft = draft(
                "감자구이",
                List.of(new GeneratedIngredient("감자", 0.0, "개", null)),
                List.of(new GeneratedCookingStep(
                        1,
                        "감자를 팬에 올려 굽습니다",
                        "중불",
                        8,
                        "감자 중심까지 부드럽게 익고 표면이 노릇한 상태",
                        "겉만 타면 불을 낮추고 뚜껑을 덮으세요",
                        List.of("감자"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("감자구이", List.of(), List.of(), List.of()),
                draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("INGREDIENT_AMOUNT_INVALID");
    }

    // 별칭만 다른 같은 재료(달걀/계란)가 중복 선언되면 거부해야 합니다.
    @Test
    void aliasDuplicateIngredientsAreRejected() {
        GeneratedRecipeDraft draft = draft(
                "계란찜",
                List.of(new GeneratedIngredient("계란", "1개"), new GeneratedIngredient("달걀", "1개")),
                List.of(new GeneratedCookingStep(
                        1,
                        "계란을 풀어 약불에서 익힙니다",
                        "약불",
                        7,
                        "달걀물이 완전히 응고되고 중심까지 익은 상태",
                        "바닥이 눌어붙으면 불을 더 낮추세요",
                        List.of("계란"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("계란찜", List.of(), List.of(), List.of()),
                draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("INGREDIENT_DUPLICATED");
    }

    // 가열 단계에는 불 세기, 시간, 완료 기준이 필요해야 합니다.
    @Test
    void heatedStepRequiresHeatTimeAndCompletionCue() {
        GeneratedRecipeDraft draft = draft(
                "감자볶음",
                List.of(new GeneratedIngredient("감자", "2개")),
                List.of(new GeneratedCookingStep(
                        1,
                        "감자를 팬에서 볶습니다",
                        null,
                        null,
                        null,
                        "타기 시작하면 식용유를 조금 보충하세요",
                        List.of("감자"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("감자볶음", List.of(), List.of(), List.of()),
                draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains(
                "COOKING_HEAT_REQUIRED",
                "COOKING_MINUTES_REQUIRED",
                "COMPLETION_CUE_REQUIRED");
    }

    // 2026-12-17 live 평가: "삶은 감자를 씻고", "볶은 두부를 밥 위에 올리고", "냄비에 담습니다"는 가열 단계가 아닙니다.
    // "양파를 볶은 뒤", "냄비에 물을 붓고 끓인다", "삶은 감자를 팬에 굽는다"는 그대로 불 세기·시간을 요구합니다.
    @Test
    void cookedIngredientModifiersAndContainerOnlyStepsAreNotHeating() {
        List<String> notHeating = List.of("삶은 감자를 깨끗이 씻고, 양파는 썰어 준비합니다.",
                "밥 위에 볶은 두부를 올리고, 가볍게 섞습니다.", "감자와 양파를 곱게 갈아 냄비에 담습니다.",
                "볶기 전에 두부에 양념을 섞습니다.", "굽기 전까지 양파를 냉장고에 둡니다.",
                "완성된 된장찌개를 그릇에 담아냅니다.");
        for (String instruction : notHeating) {
            GeneratedRecipeDraft draft = draft("감자수프", List.of(new GeneratedIngredient("감자", "2개"),
                            new GeneratedIngredient("두부", "1모"), new GeneratedIngredient("양파", "1개")),
                    List.of(new GeneratedCookingStep(1, instruction, null, null, "준비된 상태", null,
                            List.of("감자", "두부", "양파"))));
            assertThat(validator.validate(request("감자수프", List.of(), List.of(), List.of()), draft).codes())
                    .as(instruction).doesNotContain("COOKING_HEAT_REQUIRED", "COOKING_MINUTES_REQUIRED");
        }
        List<String> heating = List.of("양파를 볶은 뒤 물을 붓습니다.", "냄비에 물을 붓고 끓입니다.",
                "삶은 감자를 팬에 굽습니다.", "감자를 삶아 껍질을 벗깁니다.", "삶은 감자를 냄비에 담아 다시 데웁니다.",
                "감자를 냄비에 담아 다시 데웁니다.", "감자를 냄비에 담아 속까지 익혀 줍니다.",
                "불을 켜고 감자를 팬에 담습니다.", "약불에 올린 뒤 감자를 팬에 담습니다.",
                "끓이기 전에 섞은 감자를 약하게 끓입니다.", "굽기 전에 팬에 기름을 두릅니다.", "끓기 전에 감자를 건집니다.",
                "감자를 찜기에 넣고 찌세요.", "찌개를 한 번 더 끓입니다.");
        for (String instruction : heating) {
            GeneratedRecipeDraft draft = draft("감자수프", List.of(new GeneratedIngredient("감자", "2개"),
                            new GeneratedIngredient("양파", "1개")),
                    List.of(new GeneratedCookingStep(1, instruction, null, null, "준비된 상태", null,
                            List.of("감자", "양파"))));
            assertThat(validator.validate(request("감자수프", List.of(), List.of(), List.of()), draft).codes())
                    .as(instruction).contains("COOKING_HEAT_REQUIRED", "COOKING_MINUTES_REQUIRED");
        }
    }

    // 2026-12-27 live 평가: "스파게티면"의 "게"를 게로 보아 익힘 확인을 요구했습니다. 진짜 게는 그대로 요구합니다.
    @Test
    void spaghettiIsNotCrabButCrabStillNeedsDonenessCue() {
        for (String name : List.of("스파게티면", "건조 스파게티", "바게트")) {
            assertThat(proteinCodes(name, "면을 냄비에 넣고 끓입니다")).as(name).doesNotContain("PROTEIN_DONENESS_CUE_REQUIRED");
        }
        for (String name : List.of("꽃게", "게", "게살", "꽃게 스파게티", "스파게티용 새우", "닭고기")) {
            assertThat(proteinCodes(name, "재료를 냄비에 넣고 끓입니다")).as(name).contains("PROTEIN_DONENESS_CUE_REQUIRED");
        }
    }

    // 요리 이름이나 다음 단계를 가리키는 말만으로 고기를 익힌 단계가 있다고 보지 않습니다.
    @Test
    void stewNameOrUpcomingHeatingIsNotACookingStepForRawProtein() {
        for (String instruction : List.of("닭고기찌개를 그릇에 담습니다", "닭고기를 볶기 전에 양념에 버무립니다", "닭고기를 굽기 전까지 냉장고에 둡니다",
                "닭고기를 볶기 전에 팬에 담습니다.", "닭고기를 냄비에 담습니다", "닭고기를 중불로 볶기 전에 소금을 뿌립니다",
                "오븐에 굽기 전에 닭고기를 양념에 재웁니다", "에어프라이어에서 닭고기를 꺼내 접시에 담습니다", "삶은 닭고기를 그릇에 담습니다")) {
            assertThat(rawChickenCodes(instruction)).as(instruction).contains("PROTEIN_COOKING_STEP_REQUIRED");
            // 준비 단계에 불 세기와 시간을 적었어도 고기를 익힌 단계가 되지 않습니다.
            assertThat(rawChickenCodes(instruction, "중불", 10)).as(instruction + " 중불 10분").contains("PROTEIN_COOKING_STEP_REQUIRED");
        }
        for (String instruction : List.of("닭고기를 볶습니다", "볶기 전에 양념한 닭고기를 팬에 볶습니다",
                "닭고기를 냄비에 담아 속까지 익혀 줍니다", "닭고기를 팬에 올려 중불로 가열합니다", "에어프라이어에 닭고기를 넣고 굽습니다")) {
            assertThat(rawChickenCodes(instruction)).as(instruction).doesNotContain("PROTEIN_COOKING_STEP_REQUIRED");
        }
        // 동작 말이 없어도 불 세기와 시간이 있으면 익히는 단계입니다. 불 세기만으로는 아닙니다.
        assertThat(rawChickenCodes("닭고기를 뒤집어 더 둡니다", "중불", 5)).doesNotContain("PROTEIN_COOKING_STEP_REQUIRED");
        assertThat(rawChickenCodes("닭고기를 뒤집어 더 둡니다", "중불", null)).contains("PROTEIN_COOKING_STEP_REQUIRED");
    }

    // 오븐에 넣기 전 준비 단계에는 온도·시간을 요구하지 않고, 실제로 굽는 단계에는 그대로 요구합니다.
    @Test
    void preparationBeforeOvenNeedsNoTemperatureButBakingDoes() {
        for (String instruction : List.of("오븐에 굽기 전에 닭고기를 양념에 재웁니다", "에어프라이어에 넣기 전에 닭고기에 소금을 뿌립니다")) {
            assertThat(rawChickenCodes(instruction)).as(instruction)
                    .doesNotContain("COOKING_TEMPERATURE_REQUIRED", "COOKING_MINUTES_REQUIRED");
        }
        for (String instruction : List.of("오븐에 닭고기를 굽습니다", "소금을 뿌린 닭고기를 에어프라이어에 넣어 조리합니다")) {
            assertThat(rawChickenCodes(instruction)).as(instruction)
                    .contains("COOKING_TEMPERATURE_REQUIRED", "COOKING_MINUTES_REQUIRED");
        }
    }

    private List<String> rawChickenCodes(String instruction) {
        return rawChickenCodes(instruction, null, null);
    }

    private List<String> rawChickenCodes(String instruction, String heatLevel, Integer minutes) {
        GeneratedRecipeDraft draft = draft("닭고기볶음", List.of(new GeneratedIngredient("닭고기", "200g")),
                List.of(new GeneratedCookingStep(1, instruction, heatLevel, minutes, "속까지 익은 상태", null, List.of("닭고기"))));
        return validator.validate(request("닭고기볶음", List.of(), List.of(), List.of()), draft).codes();
    }

    private List<String> proteinCodes(String ingredient, String instruction) {
        GeneratedRecipeDraft draft = draft("파스타", List.of(new GeneratedIngredient(ingredient, "200g")),
                List.of(new GeneratedCookingStep(1, instruction, "중불", 5, "김이 오르는 상태", null, List.of(ingredient))));
        return validator.validate(request("파스타", List.of(), List.of(), List.of()), draft).codes();
    }

    // 재료 이름이 "삶은 감자"처럼 수식어를 포함해도 같은 단계 재료로 봅니다(2026-12-17 live).
    @Test
    void ingredientNamedWithCookedModifierIsNotHeating() {
        GeneratedRecipeDraft draft = draft("감자수프", List.of(new GeneratedIngredient("삶은 감자", "2개")),
                List.of(new GeneratedCookingStep(1, "삶은 감자를 깨끗이 씻고, 양파는 썰어 준비합니다.",
                        null, null, "준비된 상태", null, List.of("삶은 감자", "양파"))));
        assertThat(validator.validate(request("감자수프", List.of(), List.of(), List.of()), draft).codes())
                .doesNotContain("COOKING_HEAT_REQUIRED", "COOKING_MINUTES_REQUIRED");
    }

    // 익힌 재료 수식어를 빼도 오븐 조리 판정은 원문 기준이고, 재료 이름은 낱말 단위로 맞춥니다(콩 ≠ 콩나물).
    @Test
    void cookedModifierNarrowingKeepsOvenChecksAndWordBoundaries() {
        GeneratedRecipeDraft oven = draft("두부구이", List.of(new GeneratedIngredient("두부", "1모")),
                List.of(new GeneratedCookingStep(1, "볶은 두부를 오븐용 그릇에 담아 오븐에서 마저 조리합니다.",
                        null, null, "노릇한 상태", null, List.of("두부"))));
        assertThat(validator.validate(request("두부구이", List.of(), List.of(), List.of()), oven).codes())
                .contains("COOKING_TEMPERATURE_REQUIRED", "COOKING_MINUTES_REQUIRED");

        GeneratedRecipeDraft sprouts = draft("콩나물밥", List.of(new GeneratedIngredient("콩", "1컵")),
                List.of(new GeneratedCookingStep(1, "볶은 콩나물을 밥 위에 올립니다.",
                        null, null, "올린 상태", null, List.of("콩"))));
        assertThat(validator.validate(request("콩나물밥", List.of(), List.of(), List.of()), sprouts).codes())
                .contains("COOKING_HEAT_REQUIRED");
    }

    // 고위험 단백질에는 속까지 익었는지 확인하는 완료 기준이 필요해야 합니다.
    @Test
    void highRiskProteinRequiresSafeDonenessCue() {
        GeneratedRecipeDraft draft = draft(
                "닭볶음",
                List.of(new GeneratedIngredient("닭고기", "300g"), new GeneratedIngredient("간장", "1큰술")),
                List.of(new GeneratedCookingStep(
                        1,
                        "닭고기에 간장을 넣고 볶습니다",
                        "중불",
                        10,
                        "양념이 고르게 배인 상태",
                        "겉이 빨리 타면 물을 1큰술 넣으세요",
                        List.of("닭고기", "간장"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("닭볶음", List.of(), List.of(), List.of()),
                draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("PROTEIN_DONENESS_CUE_REQUIRED");
    }

    // 내부 작성 규칙 문구가 조리 설명에 노출되면 실패해야 합니다.
    @Test
    void leakedAuthoringRuleFailsValidation() {
        GeneratedRecipeDraft draft = draft(
                "김치볶음밥",
                List.of(new GeneratedIngredient("김치", "200g"), new GeneratedIngredient("밥", "1공기")),
                List.of(new GeneratedCookingStep(
                        1,
                        "청양고추가 재료 목록에 표시된 경우에만 김치와 밥을 볶습니다",
                        "중불",
                        5,
                        "밥알에 김치 양념이 고르게 밴 상태",
                        "팬이 마르면 식용유를 조금 보충하세요",
                        List.of("김치", "밥"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("김치볶음밥", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("AUTHORING_RULE_LEAKED");
    }

    // 단계별 시간 합계가 전체 조리 시간의 허용 오차(10%)를 넘으면 실패해야 합니다.
    @Test
    void stepTimeSumBeyondTenPercentToleranceFailsValidation() {
        GeneratedRecipeDraft draft = new GeneratedRecipeDraft(
                "감자볶음",
                "설명",
                2,
                35,
                200,
                1,
                List.of(new GeneratedIngredient("감자", "2개")),
                List.of(
                        new GeneratedCookingStep(1, "감자를 썹니다", "무가열", 20,
                                "크기가 고른 상태", "", List.of("감자")),
                        new GeneratedCookingStep(2, "감자를 팬에서 볶습니다", "중불", 21,
                                "감자가 속까지 익은 상태", "타면 불을 낮추세요", List.of("감자"))),
                List.of());

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("감자볶음", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("TIME_CONFLICT");
    }

    // 손질 단계에는 조리 온도를 넣을 수 없어야 합니다.
    @Test
    void preparationStepCannotExposeCookingTemperature() {
        GeneratedRecipeDraft draft = draft(
                "된장찌개",
                List.of(new GeneratedIngredient("감자", "100g")),
                List.of(new GeneratedCookingStep(
                        1, "감자를 고르게 썹니다", "무가열", 250, 7,
                        "감자 크기가 고른 상태", null, List.of("감자"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("된장찌개", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("NON_OVEN_TEMPERATURE_FORBIDDEN");
    }

    // 팬/냄비 단계에는 기기용 온도(℃)를 넣을 수 없어야 합니다.
    @Test
    void stovetopStepCannotExposeApplianceTemperature() {
        GeneratedRecipeDraft draft = draft(
                "된장찌개",
                List.of(new GeneratedIngredient("된장", "40g")),
                List.of(new GeneratedCookingStep(
                        1, "냄비에서 된장을 풀어 끓입니다", "중불", 180, 3,
                        "된장 덩어리 없이 국물이 균일한 상태", null, List.of("된장"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("된장찌개", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("NON_OVEN_TEMPERATURE_FORBIDDEN");
    }

    // 과조리된 상태에 더 가열하라는 복구 팁은 실패해야 합니다.
    @Test
    void recoveryActionCannotWorsenOvercookedIngredient() {
        GeneratedRecipeDraft draft = draft(
                "된장찌개",
                List.of(new GeneratedIngredient("애호박", "100g")),
                List.of(new GeneratedCookingStep(
                        1, "애호박을 냄비에서 끓입니다", "중약불", 7,
                        "애호박 모양이 유지된 상태",
                        "애호박이 너무 부드러우면 불을 높이거나 더 오래 끓이세요",
                        List.of("애호박"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("된장찌개", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("RECOVERY_ACTION_CONTRADICTS_FAILURE");
    }

    // 풀리지 않은 양념 덩어리에 더 끓이라는 복구 팁은 실패해야 합니다.
    @Test
    void additionalBoilingCannotBeSuggestedForUnmixedPaste() {
        GeneratedRecipeDraft draft = draft(
                "된장찌개",
                List.of(new GeneratedIngredient("된장", "40g")),
                List.of(new GeneratedCookingStep(
                        1, "육수에 된장을 풀어 끓입니다", "중불", 3,
                        "된장 덩어리 없이 국물이 균일한 상태",
                        "된장이 덩어리로 남으면 더 오래 끓이거나 체에 걸러 다시 섞으세요",
                        List.of("된장"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("된장찌개", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("RECOVERY_ACTION_INEFFECTIVE");
    }

    // 마무리로 넣는 파를 완전히 익히려고 불을 높이라는 지시는 실패해야 합니다.
    @Test
    void finishingScallionDoesNotNeedMoreHeatToBecomeFullyCooked() {
        GeneratedRecipeDraft draft = draft(
                "된장찌개",
                List.of(new GeneratedIngredient("대파", "20g")),
                List.of(new GeneratedCookingStep(
                        1, "대파를 넣어 짧게 끓이고 불을 끕니다", "중불", 2,
                        "파 향이 나고 국물이 가볍게 끓는 상태",
                        "대파가 익지 않으면 더 오래 끓이거나 불을 더 높이세요",
                        List.of("대파"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("된장찌개", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("UNNECESSARY_DONENESS_RECOVERY");
    }

    // 되돌릴 수 없는 실패라면 복구 팁이 없어도 통과해야 합니다.
    @Test
    void recoveryTipIsOptionalWhenTheFailureCannotBeReversed() {
        GeneratedRecipeDraft draft = draft(
                "감자볶음",
                List.of(new GeneratedIngredient("감자", "200g")),
                List.of(new GeneratedCookingStep(
                        1, "감자를 팬에서 볶습니다", "중불", 5,
                        "표면이 노릇하고 중심이 부드러운 상태", null, List.of("감자"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("감자볶음", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isTrue();
    }

    // 두부에 육류식 "중심까지 익히기" 안전 문구를 붙이면 실패해야 합니다.
    @Test
    void meatStyleSafetyWarningForTofuIsRejected() {
        GeneratedRecipeDraft draft = new GeneratedRecipeDraft(
                "된장찌개",
                "설명",
                2,
                10,
                210,
                1,
                List.of(new GeneratedIngredient("두부", "150g")),
                List.of(new GeneratedCookingStep(
                        1, "두부를 냄비에서 끓입니다", "중약불", 7,
                        "두부가 따뜻하고 국물이 가볍게 끓는 상태", null, List.of("두부"))),
                List.of("두부는 완전히 익혀야 합니다. 젓가락으로 중심까지 확인하세요."));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("된장찌개", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("EXCESSIVE_SAFETY_NOTE");
    }

    // "적당한 상태"처럼 관찰할 수 없는 완료 기준은 실패해야 합니다.
    @Test
    void vagueCompletionCueIsRejected() {
        GeneratedRecipeDraft draft = draft(
                "감자볶음",
                List.of(new GeneratedIngredient("감자", "200g")),
                List.of(new GeneratedCookingStep(
                        1, "감자를 팬에서 볶습니다", "중불", 5,
                        "적당한 상태", null, List.of("감자"))));

        RecipeDraftValidator.ValidationResult result = validator.validate(
                request("감자볶음", List.of(), List.of(), List.of()), draft);

        assertThat(result.valid()).isFalse();
        assertThat(result.codes()).contains("COMPLETION_CUE_NOT_OBSERVABLE");
    }

    // 테스트용 생성 요청과 초안을 만드는 도우미 메서드들입니다.
    private RecipeGenerationRequest request(
            String title,
            List<String> excluded,
            List<RecipeGenerationRequest.IngredientSubstitution> substitutions,
            List<String> dietaryRestrictions) {
        return new RecipeGenerationRequest(
                RecipeGenerationRequest.Mode.CREATE,
                title + " 레시피 알려줘",
                title,
                List.of(),
                title + " 근거",
                "test",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), dietaryRestrictions, List.of(), List.of()),
                "",
                List.of(),
                excluded,
                substitutions);
    }

    // 비건은 달걀·유제품도 막고, 페스코 채식은 생선을 막지 않습니다. 재료 목록에 없고 단계에만 나온 고기도 봅니다.
    @Test
    void dietaryRestrictionsBlockTheirOwnIngredients() {
        List<GeneratedCookingStep> steps = List.of(new GeneratedCookingStep(1, "재료를 섞습니다",
                "무가열", null, 0, null, null, List.of()));
        java.util.function.BiFunction<String, GeneratedRecipeDraft, List<String>> codes = (diet, draft) ->
                validator.validate(request("덮밥", List.of(), List.of(), List.of(diet)), draft).codes();
        GeneratedRecipeDraft egg = draft("덮밥", List.of(new GeneratedIngredient("계란", "2개")), steps);
        GeneratedRecipeDraft salmon = draft("덮밥", List.of(new GeneratedIngredient("연어", "100g")), steps);
        GeneratedRecipeDraft hidden = draft("덮밥", List.of(new GeneratedIngredient("두부", "1모")), List.of(
                new GeneratedCookingStep(1, "돼지고기를 넣어 섞습니다", "무가열", null, 0, null, null, List.of())));

        assertThat(codes.apply("비건", egg)).contains("DIETARY_RESTRICTION_CONFLICT");
        assertThat(codes.apply("채식", salmon)).contains("DIETARY_RESTRICTION_CONFLICT");
        assertThat(codes.apply("페스코 채식", salmon)).doesNotContain("DIETARY_RESTRICTION_CONFLICT");
        assertThat(codes.apply("페스코 채식", hidden)).contains("DIETARY_RESTRICTION_CONFLICT");
        // 재료 이름이 분량 칸에만 적혀도 봅니다.
        assertThat(codes.apply("비건", draft("덮밥", List.of(new GeneratedIngredient("다짐육", "돼지고기 100g")), steps)))
                .contains("DIETARY_RESTRICTION_CONFLICT");
        // 확인이 필요한 제한은 막지 않고 카드의 주의 문구로 알립니다.
        assertThat(codes.apply("유제품 제한", draft("덮밥", List.of(new GeneratedIngredient("버터", "10g")), steps)))
                .doesNotContain("DIETARY_RESTRICTION_CONFLICT");
    }

    // 기구 이름만 나오고 실제 가열이 아닌 취급 단계에는 온도·시간을 요구하지 않아야 합니다.
    // "에어프라이어에서 꺼내어 식힌다"까지 가열 단계로 보면 정상 레시피가 실패합니다.
    @Test
    void applianceMentionWithoutHeatingActionDoesNotRequireTemperature() {
        GeneratedRecipeDraft draft = draft(
                "에어프라이어 감자구이",
                List.of(new GeneratedIngredient("감자", "2개")),
                List.of(
                        new GeneratedCookingStep(1, "에어프라이어에 감자를 넣고 190도로 익힙니다",
                                "무가열", 190, 20, "감자가 노릇하게 익은 상태", null, List.of("감자")),
                        new GeneratedCookingStep(2, "에어프라이어에서 감자를 꺼내어 식힙니다",
                                "무가열", null, 0, null, null, List.of("감자"))));

        RecipeDraftValidator.ValidationResult result =
                validator.validate(request("에어프라이어 감자구이", List.of(), List.of(), List.of()), draft);

        assertThat(result.codes()).doesNotContain(
                "COOKING_TEMPERATURE_REQUIRED", "COOKING_MINUTES_REQUIRED", "COMPLETION_CUE_REQUIRED");
    }

    // 실제 가열 동작이 있는 오븐·에어프라이어 단계에는 온도를 계속 요구해야 합니다.
    @Test
    void applianceStepWithHeatingActionStillRequiresTemperature() {
        GeneratedRecipeDraft draft = draft(
                "에어프라이어 감자구이",
                List.of(new GeneratedIngredient("감자", "2개")),
                List.of(new GeneratedCookingStep(1, "에어프라이어에 감자를 넣고 굽습니다",
                        "무가열", null, 20, "감자가 노릇하게 익은 상태", null, List.of("감자"))));

        RecipeDraftValidator.ValidationResult result =
                validator.validate(request("에어프라이어 감자구이", List.of(), List.of(), List.of()), draft);

        assertThat(result.codes()).contains("COOKING_TEMPERATURE_REQUIRED");
    }

    // 취급 표현이 섞여 있어도 가열 동작이 함께 있으면 가열 단계로 봅니다.
    @Test
    void heatingVerbWinsOverHandlingWordInApplianceStep() {
        GeneratedRecipeDraft draft = draft(
                "오븐 감자구이",
                List.of(new GeneratedIngredient("감자", "2개")),
                List.of(new GeneratedCookingStep(1, "오븐에 넣어 구운 뒤 꺼냅니다",
                        "무가열", null, 15, "감자가 노릇하게 익은 상태", null, List.of("감자"))));

        RecipeDraftValidator.ValidationResult result =
                validator.validate(request("오븐 감자구이", List.of(), List.of(), List.of()), draft);

        assertThat(result.codes()).contains("COOKING_TEMPERATURE_REQUIRED");
    }

    // 기구를 언급하지 않은 단계의 temperatureC는 계속 금지해야 합니다.
    @Test
    void temperatureStillForbiddenWhenNoApplianceMentioned() {
        GeneratedRecipeDraft draft = draft(
                "감자볶음",
                List.of(new GeneratedIngredient("감자", "2개")),
                List.of(new GeneratedCookingStep(1, "감자를 팬에 볶습니다",
                        "중불", 200, 5, "감자가 노릇하게 익은 상태", null, List.of("감자"))));

        RecipeDraftValidator.ValidationResult result =
                validator.validate(request("감자볶음", List.of(), List.of(), List.of()), draft);

        assertThat(result.codes()).contains("NON_OVEN_TEMPERATURE_FORBIDDEN");
    }

    // 통조림처럼 이미 가열된 형태는 "중심까지 익힘" 확인을 요구하지 않아야 합니다.
    // "참치캔"이 "참치"에 부분 일치해 생선회처럼 취급되던 오탐입니다.
    @Test
    void precookedProteinDoesNotRequireDonenessCue() {
        GeneratedRecipeDraft draft = draft(
                "참치김치찌개",
                List.of(new GeneratedIngredient("김치", "200g"), new GeneratedIngredient("참치캔", "1개")),
                List.of(new GeneratedCookingStep(1, "김치를 볶다가 참치를 넣고 끓입니다",
                        "중불", 10, "김치 색이 진해진 상태", null, List.of("김치", "참치캔"))));

        RecipeDraftValidator.ValidationResult result =
                validator.validate(request("참치김치찌개", List.of(), List.of(), List.of()), draft);

        assertThat(result.codes()).doesNotContain("PROTEIN_DONENESS_CUE_REQUIRED");
    }

    // 생참치는 그대로 "중심까지 익힘" 확인을 요구해야 합니다. 규칙이 약해지면 안 됩니다.
    @Test
    void rawFishStillRequiresDonenessCue() {
        GeneratedRecipeDraft draft = draft(
                "참치스테이크",
                List.of(new GeneratedIngredient("참치", "200g")),
                List.of(new GeneratedCookingStep(1, "참치를 팬에 굽습니다",
                        "중불", 5, "겉면이 노릇해진 상태", null, List.of("참치"))));

        RecipeDraftValidator.ValidationResult result =
                validator.validate(request("참치스테이크", List.of(), List.of(), List.of()), draft);

        assertThat(result.codes()).contains("PROTEIN_DONENESS_CUE_REQUIRED");
    }

    // 생고기도 그대로 요구해야 합니다.
    @Test
    void rawPorkStillRequiresDonenessCue() {
        GeneratedRecipeDraft draft = draft(
                "김치찌개",
                List.of(new GeneratedIngredient("돼지고기", "200g")),
                // "익은 상태"는 검증기가 허용하는 표현이므로 일부러 쓰지 않습니다.
                List.of(new GeneratedCookingStep(1, "돼지고기를 볶습니다",
                        "중불", 7, "고기 색이 변한 상태", null, List.of("돼지고기"))));

        RecipeDraftValidator.ValidationResult result =
                validator.validate(request("김치찌개", List.of(), List.of(), List.of()), draft);

        assertThat(result.codes()).contains("PROTEIN_DONENESS_CUE_REQUIRED");
    }

    // "햄버거패티"는 "햄"을 포함하지만 생고기입니다. 가공품 예외로 익힘 확인이 빠지면 안 됩니다.
    @Test
    void rawHamburgerPattyStillRequiresDonenessCue() {
        GeneratedRecipeDraft draft = draft(
                "햄버그스테이크",
                List.of(new GeneratedIngredient("햄버거패티", "2장")),
                List.of(new GeneratedCookingStep(1, "햄버거패티를 팬에 굽습니다",
                        "중불", 8, "겉면이 노릇해진 상태", null, List.of("햄버거패티"))));

        RecipeDraftValidator.ValidationResult result =
                validator.validate(request("햄버그스테이크", List.of(), List.of(), List.of()), draft);

        assertThat(result.codes()).contains("PROTEIN_DONENESS_CUE_REQUIRED");
    }

    // 베이컨은 가열 전 상태로 팔리는 경우가 많아 가공품 예외를 적용하지 않습니다.
    @Test
    void baconMadeFromPorkStillRequiresDonenessCue() {
        GeneratedRecipeDraft draft = draft(
                "베이컨볶음밥",
                List.of(new GeneratedIngredient("돼지고기 베이컨", "100g")),
                List.of(new GeneratedCookingStep(1, "돼지고기 베이컨을 팬에 볶습니다",
                        "중불", 5, "노릇해진 상태", null, List.of("돼지고기 베이컨"))));

        RecipeDraftValidator.ValidationResult result =
                validator.validate(request("베이컨볶음밥", List.of(), List.of(), List.of()), draft);

        assertThat(result.codes()).contains("PROTEIN_DONENESS_CUE_REQUIRED");
    }

    private GeneratedRecipeDraft draft(String title, List<GeneratedIngredient> ingredients, List<GeneratedCookingStep> steps) {
        return new GeneratedRecipeDraft(title, "설명", 1, 10, 100, 1, ingredients, steps, List.of());
    }

    private GeneratedRecipeDraft draft(
            String title,
            List<GeneratedIngredient> ingredients,
            List<GeneratedCookingStep> steps,
            List<RecipeAdjustment> adjustments) {
        return new GeneratedRecipeDraft(title, "설명", 1, 10, 100, 1, ingredients, steps, adjustments, List.of());
    }
}
