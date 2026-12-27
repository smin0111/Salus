package com.salus.healthytable.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 열량은 입력한 식사 전체의 합계다. 미입력은 0과 다르다. */
public record MealEditRequest(
        LocalDate fromDate, String fromSlot, Day source,
        LocalDate toDate, String toSlot, Day destination,
        String name, BigDecimal calories, BigDecimal servings,
        boolean replace, boolean detachRecipe) {
    public record Day(Long id, Long version) {}
}
