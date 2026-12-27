package com.salus.healthytable.service.cooking;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class CookingQuestionTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "생닭 냉장고 어느 칸?", "바나나 냉장 보관 ㄱㅊ?", "고구마 냉장고에 넣어도 됨?", "얼린 고기 빨리 녹이려면 뜨거운 물에 담가도 돼?",
            "돼지고기 속 온도 몇 도 넘어야 돼?", "닭 씻을 때 주의할 점 있어?", "독버섯도 푹 익히면 독이 없어져?",
            "가스레인지 위에 국을 밤새 뒀는데 괜찮아?", "복어 독은 끓이면 없어져?", "봄나물 중에 생으로 먹을 수 있는 건 뭐야?", "반찬을 상온에 몇 시간 보관해도 돼?", "김밥 만들고 몇 시간까지 상온에 둬도 돼?", "명절 음식을 많이 만들어 두면 어떻게 보관해?", "김밥을 차 트렁크에 둬도 돼?", "고기는 몇 도까지 익혀야 안전해?"
    })
    void recognizesQuestionsThatMustNotBeGuessed(String message) {
        assertThat(CookingQuestion.asksHandling(message)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "냉장고에 감자랑 양파 있는데 뭐 해 먹지?", "보관하기 쉬운 반찬 추천해줘", "보관하기 쉬운 반찬 알려줘", "냉동 보관할 수 있는 도시락 만들어줘", "상온에 둔 두부로 만들 수 있는 요리 알려줘",
            "이거 며칠 보관할 수 있어?", "오늘 점심 뭐 먹을까?", "안녕 오늘 기분이 별로야", "어제 고기를 냉동 보관했어"
    })
    void leavesOtherConversationAlone(String message) {
        assertThat(CookingQuestion.asksHandling(message)).isFalse();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "양배추 농약은 어떻게 없애?|배추, 상추는 랩으로 포장해 보관한다.|false",
            "양배추 농약은 어떻게 없애?|수돗물을 받아 3회 정도 씻는 방법이 바람직하다.|true",
            "시금치 데칠 때 뚜껑을 여는 이유가 뭐야?|시금치는 0도 정도에 저장한다.|false",
            "냉장고는 몇 도로 맞춰?|냉장고는 70% 이하로 채운다.|false",
            "냉장고는 몇 도로 맞춰?|냉장식품은 5℃ 이하로 보관한다.|true",
            "다진 고기는 며칠 보관해?|다진 고기는 밀봉해 냉장고에 보관한다.|false",
            "다진 고기는 며칠 보관해?|냉장 보관 시에는 1~2일 내에 섭취한다.|true"
    })
    void rejectsSentenceAboutDifferentAction(String question, String fact, boolean expected) {
        assertThat(CookingQuestion.matchesAspect(question, fact)).isEqualTo(expected);
    }

    @Test
    void longMessageIsNotTreatedAsSingleQuestion() {
        assertThat(CookingQuestion.asksHandling("보관 ".repeat(80) + "어떻게 해?")).isFalse();
    }
}
