package com.salus.healthytable.service;

import com.salus.healthytable.dto.ChatDto.BasisItem;
import com.salus.healthytable.dto.ChatDto.BasisUse;
import com.salus.healthytable.service.ChatSafetyContextService.SafetyContext;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PersonalizationBasisTest {

    private static final LocalDate CHECKUP = LocalDate.of(2026, 10, 1);
    private static final SafetyContext PROFILE = new SafetyContext(List.of("땅콩"), List.of("고혈압", "천식"),
            List.of("글루텐 제한", "개인 기준"), List.of("와파린"), List.of("나트륨 섭취 줄이기", "규칙적인 식사"), true);

    // 답변을 만든 경로가 실제로 한 일만 적습니다.
    @Test
    void eachPathReportsOnlyWhatItDid() {
        var rules = PersonalizationBasis.describe(PROFILE, CHECKUP, PersonalizationBasis.Path.RULES, false);
        assertThat(rules.items()).containsExactly(
                new BasisItem("allergies", List.of("땅콩"), BasisUse.COMPARED),
                new BasisItem("chronicConditions", List.of("고혈압"), BasisUse.COMPARED),
                new BasisItem("chronicConditions", List.of("천식"), BasisUse.NOT_USED),
                new BasisItem("dietaryRestrictions", List.of("글루텐 제한"), BasisUse.COMPARED),
                new BasisItem("dietaryRestrictions", List.of("개인 기준"), BasisUse.NOT_USED),
                new BasisItem("goals", List.of("나트륨 섭취 줄이기", "규칙적인 식사"), BasisUse.NOT_USED),
                new BasisItem("medications", List.of("와파린"), BasisUse.NOT_USED));
        assertThat(rules.checkupDate()).isEqualTo(CHECKUP);

        var generated = PersonalizationBasis.describe(PROFILE, CHECKUP, PersonalizationBasis.Path.GENERATED, false);
        assertThat(generated.items()).contains(
                new BasisItem("chronicConditions", List.of("천식"), BasisUse.SENT),
                new BasisItem("dietaryRestrictions", List.of("개인 기준"), BasisUse.SENT),
                new BasisItem("medications", List.of("와파린"), BasisUse.NOT_USED));

        var sourced = PersonalizationBasis.describe(PROFILE, CHECKUP, PersonalizationBasis.Path.SOURCED, false);
        assertThat(sourced.items()).contains(
                new BasisItem("goals", List.of("나트륨 섭취 줄이기"), BasisUse.COMPARED),
                new BasisItem("goals", List.of("규칙적인 식사"), BasisUse.NOT_USED));
        assertThat(sourced.checkupDate()).isNull();
    }

    @Test
    void emptyProfileIsReported() {
        SafetyContext empty = new SafetyContext(List.of(), List.of(), List.of(), List.of(), List.of(), true);
        assertThat(PersonalizationBasis.describe(empty, null, PersonalizationBasis.Path.RULES, false).profileEmpty()).isTrue();
        assertThat(PersonalizationBasis.describe(PROFILE, null, PersonalizationBasis.Path.RULES, false).profileEmpty()).isFalse();
    }

    @Test
    void lowBloodPressureIsNotTreatedAsHigh() {
        assertThat(PersonalizationBasis.managesHighBloodPressure(List.of("저혈압"))).isFalse();
        assertThat(PersonalizationBasis.managesHighBloodPressure(List.of("저혈압", "고혈압"))).isTrue();
        assertThat(PersonalizationBasis.managesHighBloodPressure(List.of("혈압 관리"))).isTrue();
        assertThat(PersonalizationBasis.managesHighBloodPressure(null)).isFalse();
    }
}
