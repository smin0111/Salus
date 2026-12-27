package com.salus.healthytable.service;

import com.salus.healthytable.dto.ChatDto;
import com.salus.healthytable.dto.ChatDto.BasisItem;
import com.salus.healthytable.dto.ChatDto.BasisUse;
import com.salus.healthytable.service.ChatSafetyContextService.SafetyContext;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * 레시피 답변 하나에 내 건강 정보가 어떻게 쓰였는지 정리합니다(점검표 H09).
 *
 * <p>답변을 만든 경로마다 실제로 하는 일이 다릅니다. 하지 않은 확인을 한 것처럼 보이지 않도록
 * 규칙으로 비교한 것, AI에 전달만 한 것, 쓰지 못한 것을 나눕니다.
 */
public final class PersonalizationBasis {

    /** 답변을 만든 방식입니다. */
    public enum Path {
        /** 검토된 레시피나 직전 레시피를 규칙으로 고친 답변: AI에 건강 정보를 보내지 않습니다. */
        RULES,
        /** AI가 새로 쓴 레시피: 건강 정보를 조건으로 전달하고 결과를 규칙으로 다시 비교합니다. */
        GENERATED,
        /** 웹 출처에서 옮긴 레시피: 정책 규칙으로만 비교하고 검진 기록은 보지 않습니다. */
        SOURCED
    }

    private PersonalizationBasis() {
    }

    static ChatDto.Personalization describe(SafetyContext context, LocalDate checkupDate,
            Path path, boolean medicationChecked) {
        List<BasisItem> items = new ArrayList<>();
        add(items, "allergies", context.allergies(), BasisUse.COMPARED);
        split(items, "chronicConditions", context.chronicConditions(), path, condition -> hasConditionRule(condition, path));
        split(items, "dietaryRestrictions", context.dietaryRestrictions(), path, restriction ->
                DietRestrictionReview.review(List.of(restriction), List.of()).get(0).supported());
        split(items, "goals", context.goals(), path, goal -> path == Path.SOURCED && hasGoalRule(goal));
        add(items, "medications", context.medications(), medicationChecked ? BasisUse.COMPARED : BasisUse.NOT_USED);
        return new ChatDto.Personalization(!context.hasAny(), List.copyOf(items),
                path == Path.SOURCED ? null : checkupDate);
    }

    /** 혈압 관리(염분 줄이기) 안내 대상인지. "저혈압"에는 염분을 줄이라고 하지 않습니다. */
    public static boolean managesHighBloodPressure(List<String> conditions) {
        return conditions != null && conditions.stream().anyMatch(PersonalizationBasis::isHighBloodPressure);
    }

    private static boolean isHighBloodPressure(String condition) {
        String compact = compact(condition);
        return compact.contains("고혈압") || (compact.contains("혈압") && !compact.contains("저혈압"));
    }

    private static boolean hasConditionRule(String condition, Path path) {
        String compact = compact(condition);
        if (isHighBloodPressure(condition) || compact.contains("당뇨") || compact.contains("혈당")) {
            return true;
        }
        return path == Path.SOURCED
                ? compact.contains("신장") || compact.contains("콩팥")
                : compact.contains("고지혈") || compact.contains("콜레스테롤") || compact.contains("지질")
                    || compact.contains("중성지방");
    }

    private static boolean hasGoalRule(String goal) {
        String compact = compact(goal);
        return compact.contains("당류줄이기") || compact.contains("저당") || compact.contains("저염") || compact.contains("나트륨");
    }

    // 규칙이 있는 항목은 비교함, 없는 항목은 AI 답변이면 전달함, 아니면 쓰지 못함입니다.
    private static void split(List<BasisItem> items, String category, List<String> values, Path path,
            Predicate<String> hasRule) {
        add(items, category, values.stream().filter(hasRule).toList(), BasisUse.COMPARED);
        add(items, category, values.stream().filter(hasRule.negate()).toList(),
                path == Path.GENERATED ? BasisUse.SENT : BasisUse.NOT_USED);
    }

    private static void add(List<BasisItem> items, String category, List<String> values, BasisUse use) {
        if (!values.isEmpty()) {
            items.add(new BasisItem(category, List.copyOf(values), use));
        }
    }

    private static String compact(String value) {
        return value == null ? "" : value.replaceAll("\\s+", "");
    }
}
