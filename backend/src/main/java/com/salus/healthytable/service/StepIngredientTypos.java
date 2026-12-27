package com.salus.healthytable.service;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * 모델이 조리 단계의 재료 연결(steps[].ingredientNames)에 낸 한 글자 오타를 재료 목록의 이름으로 바로잡습니다.
 * 예) 재료 목록 "마늘", 단계 "마반" → "마늘"
 *
 * <p>작은 모델이 자주 내는 실수인데, 그대로 두면 이것 하나 때문에 레시피 전체를 다시 씁니다(2026-12-27 qwen3:8b에서 45~75초).
 * 재료 연결은 화면에 나오지 않는 내부 값입니다. 새 재료를 오타로 잘못 보고 숨기지 않도록 아래를 모두 만족할 때만 고치고,
 * 아니면 그대로 두어 검증기가 STEP_INGREDIENT_NOT_DECLARED로 거절합니다.
 * <ul>
 *   <li>재료 목록에 길이가 같고 첫 글자가 같으며 한 글자만 다른 이름이 정확히 하나 있다.</li>
 *   <li>그 낱말이 제목·설명·재료·단계 문장·주의 문구 어디에도 없다(실제로 쓰라고 한 재료가 아니다).</li>
 *   <li>알레르기 사전·등록한 알레르기·식단 제한·제외/대체 요청 재료와 겹치지 않는다.</li>
 * </ul>
 */
public final class StepIngredientTypos {

    private static final IngredientAliasNormalizer NAMES = new IngredientAliasNormalizer();

    private StepIngredientTypos() {
    }

    /** @param matters 안전 판단에 쓰일 수 있는 낱말이면 true. 이런 낱말은 추측해서 고치지 않습니다. */
    public static GeneratedRecipeDraft correct(RecipeGenerationRequest request, GeneratedRecipeDraft draft,
            Predicate<String> matters) {
        Predicate<String> mayMatter = matters.or(word -> mentionsRequestedChange(request, word));
        if (draft == null || draft.ingredients() == null || draft.steps() == null) {
            return draft;
        }
        List<String> declared = draft.ingredients().stream()
                .filter(ingredient -> ingredient != null && ingredient.name() != null)
                .map(ingredient -> ingredient.name().trim()).distinct().toList();
        String visibleText = visibleText(draft);
        boolean changed = false;
        List<GeneratedCookingStep> steps = new ArrayList<>();
        for (GeneratedCookingStep step : draft.steps()) {
            if (step == null || step.ingredientNames() == null) {
                steps.add(step);
                continue;
            }
            List<String> names = new ArrayList<>();
            for (String name : step.ingredientNames()) {
                String corrected = correctName(name, declared, visibleText, mayMatter);
                changed |= corrected != name;
                names.add(corrected);
            }
            steps.add(new GeneratedCookingStep(step.order(), step.instruction(), step.heatLevel(), step.temperatureC(),
                    step.minutes(), step.completionCue(), step.recoveryTip(), names));
        }
        return !changed ? draft : new GeneratedRecipeDraft(draft.title(), draft.description(), draft.servings(),
                draft.cookingTimeMinutes(), draft.caloriesKcal(), draft.difficulty(), draft.ingredients(), steps,
                draft.adjustments(), draft.safetyNotes());
    }

    // 고칠 수 없으면 받은 값을 그대로(같은 객체로) 돌려줍니다.
    private static String correctName(String name, List<String> declared, String visibleText, Predicate<String> mayMatter) {
        String word = name == null ? "" : name.trim();
        if (!word.matches("[가-힣]{2,}") || NAMES.matchesAnyDeclared(word, declared)) {
            return name;
        }
        List<String> candidates = declared.stream().filter(other -> differsByOneLetter(word, other)).toList();
        if (candidates.size() != 1 || visibleText.contains(word) || mayMatter.test(word)) {
            return name;
        }
        return candidates.get(0);
    }

    private static boolean differsByOneLetter(String word, String other) {
        if (word.length() != other.length() || word.charAt(0) != other.charAt(0)) {
            return false;
        }
        int different = 0;
        for (int i = 1; i < word.length(); i++) {
            different += word.charAt(i) == other.charAt(i) ? 0 : 1;
        }
        return different == 1;
    }

    // 띄어 쓴 표현("다진 마 반")에 숨지 않도록 공백을 지우고 비교합니다.
    private static String visibleText(GeneratedRecipeDraft draft) {
        Stream<String> ingredients = draft.ingredients().stream().filter(java.util.Objects::nonNull)
                .flatMap(ingredient -> Stream.of(String.valueOf(ingredient.name()), String.valueOf(ingredient.quantity())));
        Stream<String> steps = draft.steps().stream().filter(java.util.Objects::nonNull)
                .flatMap(step -> Stream.of(String.valueOf(step.instruction()), String.valueOf(step.completionCue()),
                        String.valueOf(step.recoveryTip())));
        Stream<String> rest = Stream.of(String.valueOf(draft.title()), String.valueOf(draft.description()),
                String.valueOf(draft.adjustments()), String.valueOf(draft.safetyNotes()));
        return Stream.of(ingredients, steps, rest).flatMap(part -> part)
                .map(text -> text.replaceAll("\\s+", "")).collect(java.util.stream.Collectors.joining("\n"));
    }

    // 사용자가 빼거나 바꾸라고 한 재료와 겹치는 낱말인지 봅니다.
    private static boolean mentionsRequestedChange(RecipeGenerationRequest request, String word) {
        List<String> changed = new ArrayList<>(request.excludedIngredients() == null ? List.of() : request.excludedIngredients());
        if (request.substitutions() != null) {
            request.substitutions().forEach(substitution -> {
                changed.add(substitution.from());
                changed.add(substitution.to());
            });
        }
        return changed.stream().filter(value -> value != null && !value.isBlank()).map(value -> value.replaceAll("\\s+", ""))
                .anyMatch(value -> value.contains(word) || word.contains(value));
    }
}
