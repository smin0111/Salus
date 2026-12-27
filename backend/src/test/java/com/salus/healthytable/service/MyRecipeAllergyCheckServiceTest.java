package com.salus.healthytable.service;

import com.salus.healthytable.domain.UserRecipeOrigin;
import com.salus.healthytable.dto.MyRecipeDto;
import com.salus.healthytable.service.allergen.AllergenDictionary;
import com.salus.healthytable.service.allergen.AllergenMatcher;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 저장 레시피 알레르기 재확인(D09): 실제 사전과 Matcher로 판정하고, 건강 정보를 못 읽으면 "확인 불가"로 남는지 봅니다.
 */
class MyRecipeAllergyCheckServiceTest {

    private static AllergenDictionary dictionary;
    private static AllergenMatcher matcher;

    private final UserRecipeService recipes = mock(UserRecipeService.class);
    private final ChatSafetyContextService safety = mock(ChatSafetyContextService.class);
    private final MyRecipeAllergyCheckService service = new MyRecipeAllergyCheckService(recipes, safety, matcher, dictionary);

    @BeforeAll
    static void loadDictionary() {
        dictionary = new AllergenDictionary();
        dictionary.load();
        matcher = new AllergenMatcher(dictionary);
    }

    private static MyRecipeDto.Detail recipe(String title, List<String> ingredients, List<String> steps) {
        MyRecipeDto.Content content = new MyRecipeDto.Content(title, null, ingredients, steps, 1, 10, null, null);
        return detail(content, 0);
    }

    private static MyRecipeDto.Detail detail(MyRecipeDto.Content content, int version) {
        return new MyRecipeDto.Detail(7L, UserRecipeOrigin.values()[0], null, content, content, List.of(), null, version, null, null);
    }

    private static ChatSafetyContextService.SafetyContext context(boolean available, String... allergies) {
        return new ChatSafetyContextService.SafetyContext(List.of(allergies), List.of(), List.of(), List.of(), List.of(), available);
    }

    private void given(MyRecipeDto.Detail detail, ChatSafetyContextService.SafetyContext context) {
        when(recipes.get(1L, 7L)).thenReturn(detail);
        when(safety.build(Optional.of(1L), null)).thenReturn(context);
    }

    // 저장 뒤 우유 알레르기를 등록했다면 버터만 들어간 레시피도 겹침으로 나옵니다(파생 재료).
    @Test
    void reviewsCurrentDietEvenWithoutAllergiesAndKeepsCustomRulesUnknown() {
        given(recipe("감자구이", List.of("소금", "버터", "새우"), List.of("굽기")),
                new ChatSafetyContextService.SafetyContext(List.of(), List.of(),
                        List.of("저염식", "비건", "페스코 채식", "유제품 제한", "개인 기준"), List.of(), List.of(), true));
        var result = service.check(1L, 7L);
        assertThat(result.status()).isEqualTo("NO_ALLERGIES");
        var checks = result.dietReviews();
        assertThat(checks.get(0).terms()).contains("소금");
        assertThat(checks.get(1).terms()).contains("우유", "새우");
        assertThat(checks.get(2).supported()).isTrue();
        assertThat(checks.get(2).terms()).isEmpty();
        assertThat(checks.get(3).terms()).contains("우유");
        assertThat(checks.get(4).supported()).isFalse();
    }

    @Test
    void dietAndAllergyAreIndependentAndMissingDataCannotPass() {
        var ctx = new ChatSafetyContextService.SafetyContext(List.of("새우"), List.of(),
                List.of("채식", "저당식", "글루텐 제한"), List.of(), List.of(), true);
        given(recipe("새우전", List.of("밀가루", "새우"), List.of("설탕을 넣는다")), ctx);
        var result = service.check(1L, 7L);
        assertThat(result.status()).isEqualTo("CONFLICT");
        assertThat(result.dietReviews().get(0).terms()).contains("새우");
        assertThat(result.dietReviews().get(1).terms()).contains("설탕");
        assertThat(result.dietReviews().get(2).terms()).contains("밀");
        given(recipe("미상", List.of(), List.of()), context(true));
        assertThat(service.check(1L, 7L).status()).isEqualTo("UNAVAILABLE");
        assertThat(service.check(1L, 7L).dietReviews()).isNull();
    }

    @Test
    void derivedIngredientConflictsWithAllergyRegisteredLater() {
        given(recipe("감자구이", List.of("감자 2개", "버터 10g"), List.of("감자를 굽는다")), context(true, "우유"));

        MyRecipeDto.AllergyCheck result = service.check(1L, 7L);

        assertThat(result.status()).isEqualTo("CONFLICT");
        assertThat(result.conflicts()).containsExactly("우유");
    }

    // 조리 순서에만 나온 재료도 봅니다.
    @Test
    void stepsAreChecked() {
        given(recipe("볶음밥", List.of("밥 1공기"), List.of("새우를 넣고 볶는다")), context(true, "새우"));

        assertThat(service.check(1L, 7L).conflicts()).containsExactly("새우");
    }

    // 오탐 방지: 밀 알레르기는 밀크티와 겹치지 않습니다. 겹침이 없어도 상태는 CHECKED(안전 판정 아님)입니다.
    @Test
    void noFalsePositiveAndNoSafeVerdict() {
        given(recipe("밀크티", List.of("홍차 1팩", "우유 200ml"), List.of("우린다")), context(true, "밀"));

        MyRecipeDto.AllergyCheck result = service.check(1L, 7L);

        assertThat(result.status()).isEqualTo("CHECKED");
        assertThat(result.conflicts()).isEmpty();
    }

    // 제품마다 다른 재료(간장)는 차단하지 않고 원재료 확인 안내만 붙입니다.
    @Test
    void labelCheckIngredientAddsNoticeWithoutConflict() {
        given(recipe("달걀장", List.of("달걀 4개", "간장 3큰술"), List.of("졸인다")), context(true, "밀"));

        MyRecipeDto.AllergyCheck result = service.check(1L, 7L);

        assertThat(result.status()).isEqualTo("CHECKED");
        assertThat(result.labelCheckNotices()).anyMatch(notice -> notice.contains("간장") && notice.contains("밀"));
    }

    // 사전에 없는 알레르기는 이름 비교만 가능하다는 사실을 따로 알려 줍니다.
    @Test
    void unknownAllergyIsReportedSeparately() {
        given(recipe("먹태구이", List.of("먹태 1마리"), List.of("굽는다")), context(true, "먹태"));

        MyRecipeDto.AllergyCheck result = service.check(1L, 7L);

        assertThat(result.unrecognizedAllergies()).containsExactly("먹태");
        assertThat(result.conflicts()).containsExactly("먹태");
    }

    // 건강 정보를 못 읽으면 "알레르기 없음"이 아니라 확인 불가입니다.
    @Test
    void unreadableHealthProfileIsUnavailable() {
        given(recipe("감자구이", List.of("버터 10g"), List.of()), context(false));

        assertThat(service.check(1L, 7L).status()).isEqualTo("UNAVAILABLE");
    }

    @Test
    void contextBuildFailureIsUnavailable() {
        when(recipes.get(1L, 7L)).thenReturn(recipe("감자구이", List.of("버터 10g"), List.of()));
        when(safety.build(any(), any())).thenThrow(new IllegalStateException("db"));

        assertThat(service.check(1L, 7L).status()).isEqualTo("UNAVAILABLE");
    }

    @Test
    void noRegisteredAllergyIsNotCalledSafe() {
        given(recipe("감자구이", List.of("버터 10g"), List.of()), context(true));

        MyRecipeDto.AllergyCheck result = service.check(1L, 7L);

        assertThat(result.status()).isEqualTo("NO_ALLERGIES");
        assertThat(result.conflicts()).isEmpty();
    }

    // 남의 레시피면 404가 그대로 나가고 건강 정보는 읽지 않습니다.
    @Test
    void foreignRecipeStopsBeforeReadingHealthProfile() {
        when(recipes.get(1L, 7L)).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> service.check(1L, 7L)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(safety);
    }

    // 결과에는 실제로 검사한 버전이 실립니다. 화면은 보고 있는 버전과 다르면 이 결과를 쓰지 않습니다.
    @Test
    void resultCarriesCheckedVersion() {
        MyRecipeDto.Content content = new MyRecipeDto.Content("감자구이", null, List.of("감자 2개"), List.of(), 1, 10, null, null);
        given(detail(content, 3), context(true, "우유"));

        assertThat(service.check(1L, 7L).version()).isEqualTo(3);
    }

    // 저장 내용이 없거나 재료가 비어 있으면 비교할 대상이 없으므로 "겹침 없음"이 아니라 확인 불가입니다.
    @Test
    void partiallyUnreadableIngredientsRetainKnownConflictButNeverPass() {
        var mixed = recipe("구이", List.of("버터", " "), List.of());
        given(mixed, context(true, "새우"));
        assertThat(service.check(1L, 7L).status()).isEqualTo("UNAVAILABLE");
        given(mixed, context(true, "우유"));
        var result = service.check(1L, 7L);
        assertThat(result.status()).isEqualTo("CONFLICT");
        assertThat(result.dietReviews()).isNull();
    }

    @Test
    void missingContentIsUnavailable() {
        given(detail(null, 0), context(true, "우유"));

        assertThat(service.check(1L, 7L).status()).isEqualTo("UNAVAILABLE");
    }

    @Test
    void blankIngredientsAreUnavailableEvenIfStepsExist() {
        given(recipe("버터 감자", null, List.of("버터에 굽는다")), context(true, "새우"));
        assertThat(service.check(1L, 7L).status()).isEqualTo("UNAVAILABLE");
    }

    @Test
    void whitespaceOnlyIngredientsAreUnavailable() {
        given(recipe("감자구이", java.util.Arrays.asList(" ", null, ""), List.of("굽는다")), context(true, "새우"));
        assertThat(service.check(1L, 7L).status()).isEqualTo("UNAVAILABLE");
    }

    // 알레르기가 여럿이면 하나가 겹쳐도 다른 알레르기의 원재료 확인 안내는 함께 실립니다.
    @Test
    void conflictKeepsLabelNoticesOfOtherAllergies() {
        given(recipe("버터 달걀장", List.of("버터 10g", "간장 3큰술", "달걀 2개"), List.of("졸인다")), context(true, "우유", "밀"));

        MyRecipeDto.AllergyCheck result = service.check(1L, 7L);

        assertThat(result.status()).isEqualTo("CONFLICT");
        assertThat(result.conflicts()).containsExactly("우유");
        assertThat(result.labelCheckNotices()).anyMatch(notice -> notice.contains("간장") && notice.contains("밀"));
    }
}
