package com.salus.healthytable.dto;

import java.time.LocalDate;
import java.util.List;

/** 대화에서 저장한 조리 기억(직접 만든 기록과 요리별 선호)의 조회 응답입니다. */
public final class CookingMemoryDto {

    private CookingMemoryDto() {
    }

    /**
     * @param dish      요리 이름. 원래 레시피 카드를 읽지 못하면 null
     * @param change    저장한 변경(예: "고추장 1큰술 추가")
     * @param cookedOn  직접 만든 날짜. 선호만 저장했으면 null
     * @param preferred 이 요리를 다시 물을 때 선호로 쓰는지
     */
    public record Item(Long id, String dish, String change, LocalDate cookedOn, Integer cookedServings,
                       boolean preferred) {
    }

    /** @param nextBefore 더 있으면 다음 조회의 before 값, 없으면 null */
    public record Page(List<Item> items, Long nextBefore) {
    }
}
