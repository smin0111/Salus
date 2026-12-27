package com.salus.healthytable.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link RecipePromptFactory} 테스트입니다.
 */
@SuppressWarnings("unchecked")
class RecipePromptFactoryTest {

    private final RecipePromptFactory promptFactory = new RecipePromptFactory(new ObjectMapper());

    // 생성 프롬프트에 여러 출처의 실제 근거 내용과 URL이 빠지지 않고 들어가야 합니다.
    @Test
    void generationPromptKeepsActualEvidenceContentFromMultipleSources() {
        RecipeGenerationRequest request = new RecipeGenerationRequest(
                RecipeGenerationRequest.Mode.CREATE,
                "김치찌개 레시피 알려줘",
                "김치찌개",
                List.of(),
                """
                        검색어: 김치찌개
                        - 출처: https://example.com/one
                          제목: 김치찌개 레시피
                          내용: 김치 200g과 돼지고기 150g을 먼저 볶는다.
                        - 출처: https://example.org/two
                          제목: 김치찌개 만드는 법
                          내용: 물 500ml를 붓고 15분 끓인 뒤 두부 반 모를 넣는다.
                        """,
                "test",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), List.of(), List.of(), List.of()),
                "",
                List.of(),
                List.of(),
                List.of());

        String prompt = promptFactory.buildGenerationPrompt(request);

        assertThat(prompt)
                .contains("김치 200g과 돼지고기 150g")
                .contains("물 500ml를 붓고 15분")
                .contains("https://example.com/one")
                .contains("https://example.org/two");
    }

    // 복구 프롬프트의 근거는 최초 생성 프롬프트보다 훨씬 짧게(1,800자) 잘려야 합니다.
    @Test
    void repairEvidenceIsMuchSmallerThanInitialEvidence() {
        String oversizedEvidence = "A".repeat(10_000);
        RecipeGenerationRequest request = new RecipeGenerationRequest(
                RecipeGenerationRequest.Mode.CREATE,
                "감자구이 레시피 알려줘",
                "감자구이",
                List.of(),
                oversizedEvidence,
                "test",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), List.of(), List.of(), List.of()),
                "",
                List.of(),
                List.of(),
                List.of());
        GeneratedRecipeDraft invalidDraft = new GeneratedRecipeDraft(
                "감자구이", "감자를 굽는 요리", 1, 20, null, 1,
                List.of(new GeneratedIngredient("감자", "200g")),
                List.of(new GeneratedCookingStep(
                        1, "감자를 굽는다", "중불", 10, "속까지 익은 상태", null, List.of("감자"))),
                List.of());

        String generationPrompt = promptFactory.buildGenerationPrompt(request);
        String repairPrompt = promptFactory.buildRepairPrompt(
                request,
                invalidDraft,
                List.of("완료 기준을 수정하세요."));

        assertThat(generationPrompt)
                .contains("A".repeat(5_000))
                .doesNotContain("A".repeat(5_001));
        assertThat(repairPrompt)
                .contains("A".repeat(1_800))
                .doesNotContain("A".repeat(1_801));
        assertThat(repairPrompt.length()).isLessThan(generationPrompt.length());
    }

    // 복구 프롬프트는 실패한 단계를 원문과 현재 값으로 짚어 줍니다(2026-12-17 live: 복구가 같은 JSON을 되풀이).
    @Test
    void repairPromptPointsAtTheFailedStep() {
        RecipeGenerationRequest request = new RecipeGenerationRequest(
                RecipeGenerationRequest.Mode.CREATE, "감자전 알려줘", "감자전",
                List.of(), "근거", "searxng",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), List.of(), List.of(), List.of()),
                "", List.of(), List.of(), List.of());
        GeneratedRecipeDraft invalidDraft = new GeneratedRecipeDraft(
                "감자전", "설명", 2, 25, null, 2,
                List.of(new GeneratedIngredient("감자", "3개")),
                List.of(new GeneratedCookingStep(1, "감자를 삶아 껍질을 벗깁니다.", null, null, "부드러운 상태", null, List.of("감자"))),
                List.of());

        String prompt = promptFactory.buildRepairPrompt(request, invalidDraft,
                List.of("팬·냄비 조리 단계에는 불 세기가 필요합니다. 문제 단계: 1", "상단 조리 시간이 다릅니다."));

        assertThat(prompt).contains("[반드시 고칠 곳]")
                .contains("- 1단계 \"감자를 삶아 껍질을 벗깁니다.\" (현재 heatLevel=null, minutes=null")
                .contains("- 상단 조리 시간이 다릅니다.");

        String timeAndProtein = promptFactory.buildRepairPrompt(request, new GeneratedRecipeDraft(
                        "김치찌개", "설명", 2, 25, null, 2,
                        List.of(new GeneratedIngredient("돼지고기", "150g")),
                        List.of(new GeneratedCookingStep(1, "돼지고기를 볶는다.", "중강불", 30, "갈색이 난다.", null, List.of("돼지고기"))),
                        List.of()),
                List.of("상단 조리 시간과 단계별 시간 합계가 허용 오차를 벗어났습니다. 상단: 25분 / 단계 합계: 35분 / 허용 오차: 3분",
                        "고위험 단백질은 중심까지 안전하게 익었는지 확인하는 완료 기준이 필요합니다: 돼지고기"));
        // 초안 문자열(재료 이름)에 섞인 단계·시간 문구는 해석하지 않고, 손질 단계와 비슷한 이름(게맛살)은 짚지 않습니다.
        String tricky = promptFactory.buildRepairPrompt(request, new GeneratedRecipeDraft(
                        "게찜", "설명", 2, 25, null, 2,
                        List.of(new GeneratedIngredient("게", "2마리")),
                        List.of(new GeneratedCookingStep(1, "게를 손질한다.", null, null, "깨끗한 상태", null, List.of("게")),
                                new GeneratedCookingStep(2, "게맛살을 찐다.", "중불", 10, "따뜻한 상태", null, List.of("게맛살")),
                                new GeneratedCookingStep(3, "게를 찐다.", "중불", 15, "붉게 변한 상태", null, List.of("게"))),
                        List.of()),
                List.of("재료 목록에 없는 재료가 있습니다: 문제 단계: 2147483648", "재료 목록에 없는 재료가 있습니다: 문제 단계: 1",
                        "고위험 단백질은 중심까지 안전하게 익었는지 확인하는 완료 기준이 필요합니다: 게"));
        assertThat(tricky).contains("- 재료 목록에 없는 재료가 있습니다: 문제 단계: 2147483648")
                .contains("- 재료 목록에 없는 재료가 있습니다: 문제 단계: 1")
                .contains("- 3단계 \"게를 찐다.\"").doesNotContain("1단계 \"게를 손질한다.\" (현재 completionCue")
                .doesNotContain("2단계 \"게맛살을 찐다.\" (현재 completionCue");

        // "돼지고기, 다진 것"처럼 쉼표가 든 이름은 나눠서 다른 재료 단계를 짚지 않습니다.
        String commaName = promptFactory.buildRepairPrompt(request, new GeneratedRecipeDraft(
                        "볶음", "설명", 2, 25, null, 2,
                        List.of(new GeneratedIngredient("돼지고기, 다진 것", "100g"), new GeneratedIngredient("돼지고기", "100g")),
                        List.of(new GeneratedCookingStep(1, "돼지고기를 볶는다.", "중불", 10, "갈색", null, List.of("돼지고기"))),
                        List.of()),
                List.of("고위험 단백질은 중심까지 안전하게 익었는지 확인하는 완료 기준이 필요합니다: 돼지고기, 다진 것"));
        assertThat(commaName).doesNotContain("1단계 \"돼지고기를 볶는다.\" (현재 completionCue");

        // 쉼표 양쪽이 모두 별도 재료로 선언돼 있어도 경계가 모호하면 짚지 않고, 1440분을 넘는 합계는 단계 쪽을 고치게 합니다.
        String ambiguous = promptFactory.buildRepairPrompt(request, new GeneratedRecipeDraft(
                        "볶음", "설명", 2, 60, null, 2,
                        List.of(new GeneratedIngredient("돼지고기, 양파", "100g"), new GeneratedIngredient("돼지고기", "100g"),
                                new GeneratedIngredient("양파", "1개")),
                        List.of(new GeneratedCookingStep(1, "양파를 볶는다.", "중불", 1500, "투명", null, List.of("양파"))),
                        List.of()),
                List.of("고위험 단백질은 중심까지 안전하게 익었는지 확인하는 완료 기준이 필요합니다: 돼지고기, 양파",
                        "상단 조리 시간과 단계별 시간 합계가 허용 오차를 벗어났습니다. 상단: 60분 / 단계 합계: 1500분 / 허용 오차: 6분"));
        assertThat(ambiguous).doesNotContain("1단계 \"양파를 볶는다.\" (현재 completionCue")
                .contains("- 단계별 minutes 합계(1500분)가 너무 큽니다.");

        assertThat(timeAndProtein)
                .contains("- cookingTimeMinutes(현재 25분)를 단계별 minutes 합계(35분) 이상으로 고치거나")
                .contains("- 1단계 \"돼지고기를 볶는다.\" (현재 completionCue=갈색이 난다.)의 completionCue에");
    }

    // 대체 요청이면 adjustments를 스키마에서 강제해야 합니다.
    // 프롬프트로만 부탁하면 모델이 빈 배열을 내고 ADJUSTMENT_REASON_MISSING으로 실패합니다.
    @Test
    void substituteRequestRequiresAdjustmentsInSchema() {
        RecipeGenerationRequest request = substituteRequest();

        Map<String, Object> schema = promptFactory.jsonSchema(request);

        assertThat((List<String>) schema.get("required")).contains("adjustments");
        Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        assertThat((Map<String, Object>) properties.get("adjustments")).containsEntry("minItems", 1);
    }

    // 일반 생성 요청에는 adjustments를 강제하지 않아야 합니다. 빈 값이 정상입니다.
    @Test
    void createRequestDoesNotRequireAdjustments() {
        RecipeGenerationRequest request = new RecipeGenerationRequest(
                RecipeGenerationRequest.Mode.CREATE, "김치찌개 알려줘", "김치찌개",
                List.of(), "근거", "searxng",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), List.of(), List.of(), List.of()),
                "", List.of(), List.of(), List.of());

        Map<String, Object> schema = promptFactory.jsonSchema(request);

        assertThat((List<String>) schema.get("required")).doesNotContain("adjustments");
    }

    // 모드가 SUBSTITUTE여도 실제 대체 목록이 없으면 강제하지 않아야 합니다.
    @Test
    void substituteModeWithoutSubstitutionsDoesNotRequireAdjustments() {
        RecipeGenerationRequest request = new RecipeGenerationRequest(
                RecipeGenerationRequest.Mode.SUBSTITUTE, "바꿔줘", "김치찌개",
                List.of(), "근거", "searxng",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), List.of(), List.of(), List.of()),
                "", List.of(), List.of(), List.of());

        Map<String, Object> schema = promptFactory.jsonSchema(request);

        assertThat((List<String>) schema.get("required")).doesNotContain("adjustments");
    }

    // 인자 없는 기존 스키마는 그대로여야 합니다.
    @Test
    void schemaWithoutRequestKeepsOriginalRequiredFields() {
        assertThat((List<String>) promptFactory.jsonSchema().get("required")).doesNotContain("adjustments");
    }

    private RecipeGenerationRequest substituteRequest() {
        return new RecipeGenerationRequest(
                RecipeGenerationRequest.Mode.SUBSTITUTE,
                "돼지고기를 두부로 바꿔줘", "김치찌개",
                List.of(), "근거", "searxng",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), List.of(), List.of(), List.of()),
                "", List.of(), List.of(),
                List.of(new RecipeGenerationRequest.IngredientSubstitution("돼지고기", "두부")));
    }

    // 대체가 한 건이면 방향과 분량을 스키마로 고정해야 합니다.
    // minItems만으로는 모델이 from/to를 뒤집고 quantityAdjustment에 null을 넣습니다.
    @Test
    void singleSubstitutionPinsDirectionAndQuantityInSchema() {
        Map<String, Object> schema = promptFactory.jsonSchema(substituteRequest());

        Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        Map<String, Object> adjustments = (Map<String, Object>) properties.get("adjustments");
        Map<String, Object> item = (Map<String, Object>) adjustments.get("items");
        Map<String, Object> itemProperties = (Map<String, Object>) item.get("properties");

        assertThat((Map<String, Object>) itemProperties.get("fromIngredient"))
                .containsEntry("const", "돼지고기").containsEntry("type", "string");
        assertThat((Map<String, Object>) itemProperties.get("toIngredient"))
                .containsEntry("const", "두부");
        // required는 키 존재만 보장하므로 타입에서 null을 빼야 실제로 값이 들어옵니다.
        assertThat((Map<String, Object>) itemProperties.get("quantityAdjustment"))
                .containsEntry("type", "string");
        assertThat((Map<String, Object>) itemProperties.get("reason"))
                .containsEntry("type", "string");
    }

    // 대체가 여러 건이면 항목별 값을 고정할 수 없으므로 적용하지 않습니다.
    @Test
    void multipleSubstitutionsDoNotPinDirection() {
        RecipeGenerationRequest request = new RecipeGenerationRequest(
                RecipeGenerationRequest.Mode.SUBSTITUTE, "바꿔줘", "김치찌개",
                List.of(), "근거", "searxng",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), List.of(), List.of(), List.of()),
                "", List.of(), List.of(),
                List.of(new RecipeGenerationRequest.IngredientSubstitution("돼지고기", "두부"),
                        new RecipeGenerationRequest.IngredientSubstitution("대파", "양파")));

        Map<String, Object> schema = promptFactory.jsonSchema(request);
        Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        Map<String, Object> adjustments = (Map<String, Object>) properties.get("adjustments");
        Map<String, Object> item = (Map<String, Object>) adjustments.get("items");
        Map<String, Object> itemProperties = (Map<String, Object>) item.get("properties");

        assertThat((Map<String, Object>) itemProperties.get("fromIngredient")).doesNotContainKey("const");
    }

    // 에어프라이어 요리면 최소 한 단계에 온도를 요구해야 합니다.
    // 프롬프트 안내만으로는 모델이 온도를 문장에만 쓰고 필드를 비웁니다.
    @Test
    void airFryerRequestRequiresTemperatureInAtLeastOneStep() {
        RecipeGenerationRequest request = new RecipeGenerationRequest(
                RecipeGenerationRequest.Mode.CREATE, "에어프라이어 감자구이 알려줘", "에어프라이어 감자구이",
                List.of(), "근거", "searxng",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), List.of(), List.of(), List.of()),
                "", List.of(), List.of(), List.of());

        Map<String, Object> properties = (Map<String, Object>) promptFactory.jsonSchema(request).get("properties");
        Map<String, Object> steps = (Map<String, Object>) properties.get("steps");

        assertThat(steps).containsKey("contains").containsEntry("minContains", 1);
        Map<String, Object> contains = (Map<String, Object>) steps.get("contains");
        assertThat((List<String>) contains.get("required")).contains("temperatureC");
    }

    // 오븐을 쓰지 않는 요리에는 온도를 요구하지 않아야 합니다. 팬 조리는 temperatureC가 null입니다.
    @Test
    void stovetopRequestDoesNotRequireTemperature() {
        RecipeGenerationRequest request = new RecipeGenerationRequest(
                RecipeGenerationRequest.Mode.CREATE, "김치찌개 알려줘", "김치찌개",
                List.of(), "근거", "searxng",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), List.of(), List.of(), List.of()),
                "", List.of(), List.of(), List.of());

        Map<String, Object> properties = (Map<String, Object>) promptFactory.jsonSchema(request).get("properties");
        assertThat((Map<String, Object>) properties.get("steps")).doesNotContainKey("contains");
    }

    // Ollama는 스키마 properties 순서대로 필드를 생성합니다. Map.of/Map.copyOf를 쓰면 이 순서가
    // JVM마다 바뀌어 같은 코드의 평가 결과가 실행마다 달라졌습니다. 요청 종류와 상관없이 고정돼야 합니다.
    @Test
    void schemaPropertyOrderIsFixedForEveryRequestKind() throws Exception {
        RecipeGenerationRequest airFryer = new RecipeGenerationRequest(
                RecipeGenerationRequest.Mode.CREATE, "에어프라이어 감자구이 알려줘", "에어프라이어 감자구이",
                List.of(), "근거", "searxng",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), List.of(), List.of(), List.of()),
                "", List.of(), List.of(), List.of());
        List<Map<String, Object>> schemas = List.of(
                promptFactory.jsonSchema(), promptFactory.jsonSchema(substituteRequest()), promptFactory.jsonSchema(airFryer));

        for (Map<String, Object> schema : schemas) {
            Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
            assertThat(properties.keySet()).containsExactly(
                    "title", "description", "servings", "cookingTimeMinutes", "caloriesKcal", "difficulty",
                    "ingredients", "steps", "adjustments", "safetyNotes");
            Map<String, Object> ingredient = (Map<String, Object>) ((Map<String, Object>) properties.get("ingredients")).get("items");
            assertThat(((Map<String, Object>) ingredient.get("properties")).keySet())
                    .containsExactly("unit", "name", "amount", "preparation");
            Map<String, Object> adjustment = (Map<String, Object>) ((Map<String, Object>) properties.get("adjustments")).get("items");
            assertThat(((Map<String, Object>) adjustment.get("properties")).keySet())
                    .containsExactly("type", "fromIngredient", "toIngredient", "reason", "quantityAdjustment");
            // 실제로 Ollama에 보내는 JSON 문자열에서도 순서가 유지돼야 합니다.
            String json = new ObjectMapper().writeValueAsString(schema);
            assertThat(json).contains("\"properties\":{\"title\":");
            assertThat(json).contains("\"properties\":{\"unit\":");
        }
    }

    // 식단 제한과 건강 목표가 함께 있을 때만 우선순위 문장을 넣습니다.
    @Test
    void generationPromptPutsRestrictionBeforeGoalOnlyWhenBothExist() {
        assertThat(promptWith(List.of("비건"), List.of("단백질 섭취 늘리기")))
                .contains("건강 목표: ").contains(ChatSafetyContextService.RESTRICTION_FIRST);
        assertThat(promptWith(List.of("비건"), List.of())).doesNotContain(ChatSafetyContextService.RESTRICTION_FIRST);
        assertThat(promptWith(List.of(), List.of("체중 관리"))).doesNotContain(ChatSafetyContextService.RESTRICTION_FIRST);
    }

    // 제한 이름만으로는 모델이 근거의 고기를 옮기므로, 근거에 나온 재료 이름을 제외 재료로 적습니다.
    @Test
    void generationPromptListsEvidenceIngredientsThatBreakTheDiet() {
        String evidence = "신김치, 돼지고기, 두부로 끓이고 멸치 육수를 쓴다. 비건 버터도 좋다.";
        assertThat(promptWith("비건", evidence)).contains("제외 재료: 육수, 돼지고기, 멸치 (식단 제한이므로 근거에 있어도 쓰지 마세요)");
        assertThat(promptWith("유당 제한", "생크림, 파마산 치즈를 넣는다.")).contains("제외 재료: ", "생크림", "파마산");
        assertThat(promptWith("글루텐 제한", "밀가루를 풀어 농도를 맞춘다.")).contains("제외 재료: 밀가루 (");
        // 근거에 없으면 규칙의 재료를, 저염·모르는 제한은 아무것도 넣지 않습니다.
        assertThat(promptWith("페스코 채식", "당면과 시금치를 볶는다.")).contains("제외 재료: 소고기, 돼지고기, 닭고기");
        // 요리 이름이 제한과 부딪치면 빼지 않습니다(결과에는 확인 안내가 붙거나, 채식 계열이면 막힙니다).
        assertThat(promptWith("유당 제한", "버섯 크림파스타", "생크림을 넣는다.")).doesNotContain("제외 재료: ");
        assertThat(promptWith("저염식", "간장으로 조린다.")).doesNotContain("제외 재료: ");
        assertThat(promptWith("키토", "간장으로 조린다.")).doesNotContain("제외 재료: ");
    }

    private String promptWith(String restriction, String evidence) {
        return promptWith(restriction, "요리", evidence);
    }

    private String promptWith(String restriction, String title, String evidence) {
        return promptFactory.buildGenerationPrompt(new RecipeGenerationRequest(
                RecipeGenerationRequest.Mode.CREATE, "알려줘", title, List.of(), evidence, "searxng",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), List.of(restriction), List.of(), List.of()),
                "", List.of(), List.of(), List.of()));
    }

    private String promptWith(List<String> restrictions, List<String> goals) {
        return promptFactory.buildGenerationPrompt(new RecipeGenerationRequest(
                RecipeGenerationRequest.Mode.CREATE, "감자전 알려줘", "감자전", List.of(), "근거", "searxng",
                new RecipeGenerationRequest.SafetyConditions(List.of(), List.of(), restrictions, List.of(), goals),
                "", List.of(), List.of(), List.of()));
    }
}
