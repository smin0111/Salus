package com.salus.healthytable.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DietRestrictionReviewTest {

    private static DietRestrictionReview.Review review(String restriction, String... ingredients) {
        return DietRestrictionReview.review(List.of(restriction), List.of(ingredients)).get(0);
    }

    @Test
    void everySuggestedRestrictionHasARule() {
        for (String value : List.of("저염식", "저당식", "채식", "비건", "페스코 채식", "글루텐 제한", "유제품 제한")) {
            assertThat(review(value, "두부").supported()).as(value).isTrue();
        }
        assertThat(review("개인 기준", "두부")).isEqualTo(
                new DietRestrictionReview.Review("개인 기준", false, false, List.of()));
    }

    // 달걀·유제품도 비건 제한과 겹치고, 페스코 채식은 생선을 먹습니다.
    @Test
    void plantDietsFollowTheirOwnIngredients() {
        assertThat(review("비건", "계란 2개", "버터 10g").terms()).contains("달걀", "우유");
        assertThat(review("비건", "계란 2개").strict()).isTrue();
        assertThat(review("채식", "삼겹살 200g").conflicts()).isTrue();
        assertThat(review("페스코 채식", "연어 1토막", "새우 5마리").conflicts()).isFalse();
        assertThat(review("페스코 채식", "베이컨 2줄").conflicts()).isTrue();
        assertThat(review("육류 제외", "닭고기 100g").strict()).isTrue();
    }

    // 한 글자 재료는 조사나 앞말이 붙어도 찾고, 다른 낱말과는 섞지 않습니다.
    @Test
    void oneLetterIngredientsAreFoundWithParticles() {
        for (String text : List.of("꿀을 넣으세요", "꿀로 단맛을 냅니다", "벌꿀 1큰술", "아카시아꿀을 두릅니다", "꿀물을 붓습니다", "꿀에 재웁니다", "꿀까지 넣습니다", "꿀 1큰술")) {
            assertThat(review("비건", text).terms()).as(text).containsExactly("꿀");
            assertThat(review("저당식", text).conflicts()).as(text).isTrue();
        }
        assertThat(review("채식", "게를 손질합니다").conflicts()).isTrue();
        assertThat(review("글루텐 제한", "밀을 갈아 넣습니다").conflicts()).isTrue();
        assertThat(review("비건", "고소하게 볶습니다", "꿀꿀이죽 그릇", "부드럽게 섞습니다",
                "두부로 바꿀 수 있습니다", "맛을 가꿀 때", "꿀팁").conflicts()).isFalse();
        assertThat(review("글루텐 제한", "밀도 있게 뭉칩니다", "밀폐 용기에 담습니다").conflicts()).isFalse();
    }

    @Test
    void plantSubstitutesAreNotAnimalIngredients() {
        assertThat(review("비건", "비건 버터 10g", "아몬드 우유 200ml", "콩고기 100g", "코코넛 밀크").conflicts()).isFalse();
        assertThat(review("비건", "아몬드 우유 200ml", "우유 100ml").terms()).containsExactly("우유");
        // "육수"만 적히면 고기 육수일 수 있어 겹침으로 보고, 식물성 육수와 페스코의 해물 육수는 겹치지 않습니다.
        assertThat(review("비건", "다시마 육수 500ml", "채소육수를 붓는다").conflicts()).isFalse();
        assertThat(review("비건", "멸치 다시마 육수 500ml").conflicts()).isTrue();
        assertThat(review("비건", "육수 500ml").conflicts()).isTrue();
        assertThat(review("페스코 채식", "멸치 육수 500ml", "멸치 다시마 육수").conflicts()).isFalse();
        assertThat(review("페스코 채식", "사골 육수 500ml").conflicts()).isTrue();
        // 식물성 표시가 있어도 글루텐 확인은 건너뛰지 않습니다.
        assertThat(review("글루텐 제한", "비건 식빵", "밀가루 100g").terms()).contains("밀");
    }

    @Test
    void cautionRestrictionsNameIngredientsWithoutBlocking() {
        var gluten = review("글루텐프리", "밀가루 100g", "메밀가루 10g");
        assertThat(gluten.strict()).isFalse();
        assertThat(gluten.terms()).containsExactly("밀");
        assertThat(DietRestrictionReview.notice(gluten)).contains("글루텐프리", "밀");
        assertThat(review("유제품 제한", "모차렐라 치즈", "생크림").terms()).containsExactly("우유");
        assertThat(review("글루텐 제한", "밀크티").conflicts()).isFalse();
        assertThat(review("저염식", "저염간장 1큰술").conflicts()).isTrue();
    }

    @Test
    void missingRecipeTextNeverThrows() {
        assertThat(DietRestrictionReview.review(null, null)).isEmpty();
        assertThat(DietRestrictionReview.review(List.of("비건"), null).get(0).conflicts()).isFalse();
    }
}
