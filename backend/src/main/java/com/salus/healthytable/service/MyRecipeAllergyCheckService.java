package com.salus.healthytable.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.salus.healthytable.dto.MyRecipeDto;
import com.salus.healthytable.service.allergen.AllergenDictionary;
import com.salus.healthytable.service.allergen.AllergenMatcher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 저장한 레시피를 현재 등록된 알레르기와 식단 제한으로 다시 비교합니다(점검표 D09).
 *
 * <p>저장 뒤 알레르기를 새로 등록했거나, 직접 쓴·고친 레시피는 생성 때 검사를 거치지 않았을 수 있습니다.
 * 건강 정보는 채팅과 같은 {@link ChatSafetyContextService#build}로 읽고, 판정은 {@link AllergenMatcher} 한 곳을 씁니다.
 * 읽지 못하면 UNAVAILABLE이며 "알레르기 없음"으로 바꾸지 않습니다.
 */
@Service
@RequiredArgsConstructor
public class MyRecipeAllergyCheckService {

    static final String CONFLICT = "CONFLICT";
    static final String CHECKED = "CHECKED";
    static final String NO_ALLERGIES = "NO_ALLERGIES";
    static final String UNAVAILABLE = "UNAVAILABLE";

    // 식단 제한별로 살펴볼 단어만 설정한다. 파생 재료와 별칭 판정은 기존 사전을 사용한다.
    private static final Map<String, List<String>> DIET_TERMS = loadDietTerms();

    private static Map<String, List<String>> loadDietTerms() {
        try (var input = MyRecipeAllergyCheckService.class.getResourceAsStream("/recipes/diet-review.json")) {
            return new ObjectMapper().readValue(input,
                    new TypeReference<>() {});
        } catch (java.io.IOException | IllegalArgumentException e) {
            return Map.of();
        }
    }

    private final UserRecipeService userRecipeService;
    private final ChatSafetyContextService chatSafetyContextService;
    private final AllergenMatcher allergenMatcher;
    private final AllergenDictionary allergenDictionary;

    public MyRecipeDto.AllergyCheck check(Long userId, Long recipeId) {
        // 소유 확인이 먼저입니다: 남의 레시피면 여기서 404가 나고 건강 정보는 읽지 않습니다.
        MyRecipeDto.Detail detail = userRecipeService.get(userId, recipeId);
        Integer version = detail.version();
        ChatSafetyContextService.SafetyContext context;
        try {
            context = chatSafetyContextService.build(Optional.of(userId), null);
        } catch (RuntimeException error) {
            return result(UNAVAILABLE, version, List.of(), List.of(), List.of());
        }
        if (context == null || !context.healthContextAvailable()) {
            return result(UNAVAILABLE, version, List.of(), List.of(), List.of());
        }
        List<String> allergies = context.allergies();
        // 저장 내용이 비었거나 재료가 하나도 읽히지 않으면 비교할 대상이 없으므로 "겹침 없음"이 아니라 확인 불가입니다.
        if (!hasIngredients(detail.current())) {
            return result(UNAVAILABLE, version, List.of(), List.of(), List.of());
        }

        List<String> texts = recipeTexts(detail.current());
        boolean incomplete = detail.current().ingredients().stream().anyMatch(item -> item == null || item.isBlank());
        List<MyRecipeDto.DietReview> reviews = context.dietaryRestrictions().stream().map(restriction -> {
            var terms = DIET_TERMS.get(restriction.replaceAll("\\s+", ""));
            return new MyRecipeDto.DietReview(restriction, terms != null,
                    terms == null ? List.of() : allergenMatcher.findConflicts(terms, texts));
        }).toList();
        List<String> conflicts = allergenMatcher.findConflicts(allergies, texts);
        Set<String> notices = new LinkedHashSet<>();
        List<String> unrecognized = new ArrayList<>();
        for (String allergy : allergies) {
            if (!allergenDictionary.isKnown(allergy)) {
                unrecognized.add(allergy);
            }
            if (conflicts.contains(allergy)) {
                continue;
            }
            List<String> terms = allergenMatcher.findLabelCheckTerms(allergy, texts);
            if (!terms.isEmpty()) {
                notices.addAll(allergenMatcher.labelCheckNotices(allergy, terms));
            }
        }
        if (incomplete) {
            return result(conflicts.isEmpty() ? UNAVAILABLE : CONFLICT, version, conflicts, List.copyOf(notices), unrecognized);
        }
        String status = allergies.isEmpty() ? NO_ALLERGIES : conflicts.isEmpty() ? CHECKED : CONFLICT;
        return new MyRecipeDto.AllergyCheck(status, version, List.copyOf(conflicts), List.copyOf(notices),
                List.copyOf(unrecognized), reviews);
    }

    // 채팅 검사(findAllergyConflicts)와 같이 제목·재료·조리 순서를 봅니다. 설명도 사용자가 쓴 글이라 함께 봅니다.
    private static List<String> recipeTexts(MyRecipeDto.Content content) {
        List<String> texts = new ArrayList<>();
        if (content == null) {
            return texts;
        }
        addIfPresent(texts, content.title());
        addIfPresent(texts, content.description());
        if (content.ingredients() != null) content.ingredients().forEach(value -> addIfPresent(texts, value));
        if (content.steps() != null) content.steps().forEach(value -> addIfPresent(texts, value));
        return texts;
    }

    private static boolean hasIngredients(MyRecipeDto.Content content) {
        return content != null && content.ingredients() != null
                && content.ingredients().stream().anyMatch(value -> value != null && !value.isBlank());
    }

    private static void addIfPresent(List<String> texts, String value) {
        if (value != null && !value.isBlank()) {
            texts.add(value.trim());
        }
    }

    private static MyRecipeDto.AllergyCheck result(String status, Integer version, List<String> conflicts,
                                                   List<String> notices, List<String> unrecognized) {
        return new MyRecipeDto.AllergyCheck(status, version, List.copyOf(conflicts), List.copyOf(notices), List.copyOf(unrecognized), null);
    }
}
