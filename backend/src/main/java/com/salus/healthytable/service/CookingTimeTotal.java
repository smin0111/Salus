package com.salus.healthytable.service;

import java.util.regex.Pattern;

/**
 * 총 조리 시간이 단계별 시간 합계보다 짧은 초안의 총 시간을 합계로 맞춥니다. 예) 총 25분, 단계 합계 40분 → 총 40분
 *
 * <p>작은 모델이 가장 자주 내는 덧셈 실수입니다(2026-12-27 qwen3:8b 첫 초안 12건 중 5건). 이것 때문에 레시피 전체를
 * 다시 써도 결과는 총 시간을 합계로 바꾸는 것뿐이라, 같은 일을 다시 묻지 않고 계산으로 합니다. 단계별 시간은 바꾸지 않습니다.
 * 아래에서는 어느 쪽이 틀렸는지 알 수 없으므로 그대로 두어 검증기가 TIME_CONFLICT로 거절합니다.
 * <ul>
 *   <li>합계가 총 시간의 두 배를 넘는다(단계 시간의 단위를 잘못 적었을 수 있다).</li>
 *   <li>사용자가 시간을 말했거나, 제목·설명에 시간이 적혀 있다(총 시간만 바꾸면 요청이나 설명과 어긋난다).</li>
 * </ul>
 */
public final class CookingTimeTotal {

    private static final int MAX_MINUTES = 1440;
    // 하나라도 있으면 사용자가 시간을 정했다고 보고 맞추지 않습니다. 놓치는 것보다 넓게 잡는 편이 안전합니다("2인분", "전분만으로"는 시간이 아님).
    // 분과 초가 같은 숫자 목록을 쓰게 합니다. "초간장", "초무침"처럼 음식 이름으로 이어지는 초만 뺍니다.
    private static final String NUMBER = "(?:[\\p{Nd}일이삼사오육칠팔구십백반몇여]|한|두|세|네|다섯|여섯|일곱|여덟|아홉|열|스무|스물|서른|마흔|쉰|예순)";
    private static final Pattern TIME_WORDS = Pattern.compile(
            "시간|" + NUMBER + "\\s*분|" + NUMBER + "\\s*초(?!간장|고추|무침|절임|밥|장|회|계|벌|록|콩|코|당|란|생강)"
                    + "|(?<![인전성부기수당염충여철양])분\\s*(?:안|이내|만|컷|완성|정도|미만|이하|요리|레시피)|하루|나절|밤새"
                    + "|\\p{Nd}\\s*[hms](?![a-z])|min|hour|hr|sec|quick|fast|빨리|빠르|빠른|금방|후딱|얼른|급하|스피드",
            Pattern.CASE_INSENSITIVE);

    private CookingTimeTotal() {
    }

    public static GeneratedRecipeDraft align(RecipeGenerationRequest request, GeneratedRecipeDraft draft) {
        if (draft == null || !RecipeDraftValidator.stepMinutesExceedTotal(draft)) {
            return draft;
        }
        int sum = RecipeDraftValidator.stepMinuteSum(draft);
        if (sum > Math.min(MAX_MINUTES, draft.cookingTimeMinutes() * 2)
                || mentionsTime(request == null ? null : request.userMessage())
                || mentionsTime(draft.title()) || mentionsTime(draft.description())) {
            return draft;
        }
        return new GeneratedRecipeDraft(draft.title(), draft.description(), draft.servings(), sum, draft.caloriesKcal(),
                draft.difficulty(), draft.ingredients(), draft.steps(), draft.adjustments(), draft.safetyNotes());
    }

    private static boolean mentionsTime(String text) {
        return text != null && TIME_WORDS.matcher(text).find();
    }
}
