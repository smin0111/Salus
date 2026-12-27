package com.salus.healthytable.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** 복용약·섭취 질문을 레시피 요청이나 일반 대화보다 먼저 가려내는지 확인합니다(2026-12-16 경로 판정 세트 기준). */
class FoodSafetyQuestionTest {

    // '복용'이나 띄어 쓴 '약' 없이 말한 복용약, '먹어도'가 없는 주의 질문도 상호작용 질문입니다.
    @ParameterizedTest
    @ValueSource(strings = {
            "와파린 먹는데 시금치 많이 먹어도 괜찮아?", "혈압약이랑 바나나 같이 먹어도 돼?", "타이레놀 먹고 술 마셔도 돼?",
            "메트포르민이랑 같이 먹으면 안 되는 음식 있어?", "약 먹을 때 자몽 피해야 해?", "갑상선약 먹는 중인데 두유 괜찮아?",
            "자몽주스랑 심바스타틴 같이 먹어도 돼?", "혈압약, 바나나 같이 먹어도 돼?", "지금 먹는 건 혈압약인데 바나나 먹어도 돼?", "감기약이 있는데 자몽 괜찮아?", "혈압약 먹는 중인데 자몽은 피해야 해? 된장찌개 레시피 알려줘", "나 심바스타틴 복용중인데 자몽주스 먹어도 돼?"})
    void medicationQuestionsAreInteractionQuestions(String message) {
        assertThat(FoodSafetyQuestion.parse(message))
                .hasValueSatisfying(q -> assertThat(q.kind()).isEqualTo(FoodSafetyQuestion.Kind.MEDICATION_INTERACTION));
    }

    // '약'으로 끝나는 일반 낱말은 복용약으로 보지 않습니다.
    // "약과 먹어도 돼?"는 기존 규칙상 "약과(약이랑)"와 구별하지 못해 복용약 질문으로 갑니다. 약 이름을 되묻는 안전한 쪽이라 그대로 둡니다.
    @ParameterizedTest
    @ValueSource(strings = {"곤약 먹어도 돼?", "치약 맛 나는 민트초코 먹어도 괜찮아?", "다이어트 중인데 떡볶이 먹어도 돼?", "예약한 식당 음식 먹어도 돼?"})
    void ordinaryWordsEndingInYakStayConsumptionQuestions(String message) {
        assertThat(FoodSafetyQuestion.parse(message))
                .hasValueSatisfying(q -> assertThat(q.kind()).isEqualTo(FoodSafetyQuestion.Kind.CONSUMPTION));
    }

    // 주의 표현이 있어도 복용약 맥락이 없으면 섭취·상호작용 질문으로 가로채지 않습니다.
    @ParameterizedTest
    @ValueSource(strings = {"어제 예약한 식당 괜찮을까?", "보약 같은 삼계탕 레시피 알려줘", "김치찌개 레시피 괜찮아?", "요즘 절약하느라 힘들어", "곤약 넣어도 괜찮아? 곤약조림 레시피 알려줘",
            "혈압약 먹는 중인데, 된장찌개에 양파 넣어도 괜찮아? 레시피 알려줘"})
    void cautionWordsWithoutMedicationAreNotIntercepted(String message) {
        assertThat(FoodSafetyQuestion.parse(message)).isEmpty();
    }
}
