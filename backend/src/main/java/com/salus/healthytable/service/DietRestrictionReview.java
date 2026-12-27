package com.salus.healthytable.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.salus.healthytable.service.allergen.AllergenDictionary;
import com.salus.healthytable.service.allergen.AllergenMatcher;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 등록한 식단 제한을 레시피 재료와 비교합니다. 채팅(승인·AI 생성·웹 추출)과 내 레시피가 같은 규칙을 씁니다.
 *
 * <p>제한별로 살펴볼 재료는 recipes/diet-review.json에 있고, 파생 재료(버터 → 우유)와 별칭 판정은 알레르기와 같은
 * {@link AllergenMatcher}와 사전 파일을 씁니다. 겹침이 없다는 결과는 "이 식단에 맞다"는 뜻이 아닙니다.
 */
public final class DietRestrictionReview {

    /**
     * @param supported 살펴볼 재료를 아는 제한인지. false면 확인하지 못한 것이지 문제가 없는 것이 아닙니다.
     * @param strict    겹치면 레시피를 주지 않는 제한인지(육류·동물성 재료를 먹지 않는 식단)
     * @param terms     겹친 재료 이름(가공 재료는 원재료 이름으로 나옵니다: 버터 → 우유)
     */
    public record Review(String restriction, boolean supported, boolean strict, List<String> terms) {
        public boolean conflicts() {
            return !terms.isEmpty();
        }
    }

    // 직접 입력한 표현을 규칙 이름으로 바꿉니다. 위에서부터 먼저 맞는 것을 쓰므로 "페스코 채식"이 "채식"보다 앞에 있어야 합니다.
    private static final List<Map.Entry<Pattern, String>> KEYS = List.of(
            Map.entry(Pattern.compile("페스코|페스카"), "페스코채식"),
            Map.entry(Pattern.compile("비건|완전채식|vegan"), "비건"),
            Map.entry(Pattern.compile("채식|베지테리언|육류제외"), "채식"),
            Map.entry(Pattern.compile("글루텐"), "글루텐제한"),
            Map.entry(Pattern.compile("유제품|유당|락토프리"), "유제품제한"),
            Map.entry(Pattern.compile("저염|나트륨제한"), "저염식"),
            Map.entry(Pattern.compile("저당식|저당식단|당류제한"), "저당식"));
    private static final List<String> STRICT = List.of("페스코채식", "비건", "채식");
    // 양념을 아예 빼면 요리가 되지 않으므로 제외 재료로 넘기지 않는 제한입니다.
    private static final List<String> SEASONING_RULES = List.of("저염식", "저당식");
    // "비건 버터", "아몬드 우유", "다시마 육수"처럼 동물성 재료 이름이 들어 있지만 식물성인 표현입니다. "멸치 다시마 육수"는 멸치로 잡힙니다. 알레르기 판정에는 쓰지 않습니다.
    private static final List<String> PLANT_SUBSTITUTE_RULES = List.of("비건", "채식", "페스코채식", "유제품제한");
    private static final Pattern PLANT_SUBSTITUTE = Pattern.compile(
            "(?:비건|식물성|대체육)\\s*[가-힣]+|콩고기|(?:아몬드|귀리|오트|코코넛|캐슈넛?|쌀|콩)\\s*(?:우유|밀크|크림|버터|치즈|요거트)"
                    + "|(?:다시마|채소|야채|버섯|표고버섯|표고|무)\\s*육수");

    // "육수"는 사전에서 소고기 파생어라, 해산물을 먹는 페스코에서만 해물 육수를 따로 봅니다.
    private static final Pattern SEAFOOD_STOCK = Pattern.compile("(?:멸치|해물|해산물|조개|새우|디포리|황태|북어)\\s*(?:다시마\\s*)?육수");

    // 매처는 한 글자 재료를 낱말 전체가 같을 때만 찾습니다("게"가 "넣게"에 걸리지 않게). 그래서 "꿀을", "벌꿀", "밀로"를 놓치므로
    // 식단 비교에서만 조사와 앞말을 떼어 줍니다. 꿀의 앞말은 실제 이름만 넣고("바꿀 수 있습니다"는 꿀이 아님),
    // 다른 낱말이 되는 조사("밀도")는 넣지 않습니다.
    private static final String PARTICLE = "에|에서|까지|부터|하고|만";
    private static final Pattern HONEY = Pattern.compile(
            "(?<![가-힣])(?:벌|토종|아카시아|잡화|야생화|밤|유채|마누카|천연|생)?꿀(?=물?(?:을|은|과|로|이|이나|이랑|도|" + PARTICLE + ")?(?![가-힣]))");
    private static final Pattern ONE_LETTER = Pattern.compile("(?<![가-힣])(?:밀(?=(?:을|은|과|로|이|이나|이랑|" + PARTICLE
            + ")(?![가-힣]))|게(?=(?:를|는|와|로|가|나|랑|도|" + PARTICLE + ")(?![가-힣])))");

    private static final Map<String, List<String>> TERMS = loadTerms();
    private static final AllergenDictionary DICTIONARY = dictionary();
    private static final AllergenMatcher MATCHER = new AllergenMatcher(DICTIONARY);

    private DietRestrictionReview() {
    }

    public static List<Review> review(List<String> restrictions, List<String> texts) {
        if (restrictions == null) {
            return List.of();
        }
        List<String> recipe = texts == null ? List.of()
                : texts.stream().filter(Objects::nonNull).filter(text -> !text.isBlank()).toList();
        return restrictions.stream().filter(value -> value != null && !value.isBlank()).map(restriction -> {
            String key = keyOf(restriction);
            List<String> terms = key == null ? null : TERMS.get(key);
            if (terms == null) {
                return new Review(restriction, false, false, List.of());
            }
            return new Review(restriction, true, STRICT.contains(key),
                    MATCHER.findConflicts(terms, comparable(key, recipe)));
        }).toList();
    }

    /** 겹친 제한마다 한 문장으로 안내합니다. */
    public static List<String> notices(List<String> restrictions, List<String> texts) {
        return review(restrictions, texts).stream().filter(Review::conflicts)
                .map(DietRestrictionReview::notice).toList();
    }

    public static String notice(Review review) {
        return "등록한 식단 제한 '" + review.restriction() + "'과 맞지 않을 수 있는 재료가 있어요: "
                + String.join(", ", review.terms()) + "(가공 재료 포함). 빼거나 바꿀 수 있는지 확인해 주세요.";
    }

    /**
     * 생성 프롬프트의 "제외 재료"에 적을 이름입니다. 작은 모델은 "비건"만 알려 주면 근거의 고기를 그대로 옮기고,
     * 규칙 전체를 길게 풀어 써도 마찬가지였습니다. 근거에 실제로 나온 이름만 짧게 적었을 때 빠졌습니다(2026-12-27 qwen3:8b 실측).
     * 근거에 겹치는 재료가 없으면 규칙의 재료 이름을 적습니다. 양념을 줄이는 제한(저염·저당)과 모르는 제한은 넣지 않습니다.
     * 요리 이름이 제한과 부딪치면(유당 제한의 "크림파스타") 빼지 않습니다. 빼면 이름만 같은 다른 요리가 됩니다.
     * 프롬프트용일 뿐이며, 결과는 {@link #review}로 다시 확인합니다.
     */
    public static List<String> promptExclusions(List<String> restrictions, String title, List<String> evidence) {
        if (restrictions == null) {
            return List.of();
        }
        List<String> texts = evidence == null ? List.of()
                : evidence.stream().filter(Objects::nonNull).filter(text -> !text.isBlank()).toList();
        Set<String> excluded = new LinkedHashSet<>();
        for (String restriction : restrictions) {
            String key = restriction == null ? null : keyOf(restriction);
            if (key == null || !TERMS.containsKey(key) || SEASONING_RULES.contains(key)
                    || !MATCHER.findConflicts(TERMS.get(key), comparable(key, title == null ? List.of() : List.of(title))).isEmpty()) {
                continue;
            }
            List<String> compared = comparable(key, texts);
            String joined = String.join("\n", compared);
            List<String> found = MATCHER.findConflicts(TERMS.get(key), compared).stream()
                    .flatMap(term -> Stream.concat(Stream.of(term), DICTIONARY.matchTermsFor(term).stream()))
                    .filter(word -> word.length() > 1 && joined.contains(word)).distinct().toList();
            excluded.addAll(found.isEmpty() ? TERMS.get(key) : found.stream()
                    .filter(word -> found.stream().noneMatch(other -> other.length() > word.length() && other.contains(word)))
                    .toList());
        }
        return List.copyOf(excluded);
    }

    private static List<String> comparable(String key, List<String> texts) {
        List<String> split = texts.stream().map(text -> HONEY.matcher(text).replaceAll(" 꿀 "))
                .map(text -> ONE_LETTER.matcher(text).replaceAll("$0 ")).toList();
        if (!PLANT_SUBSTITUTE_RULES.contains(key)) {
            return split;
        }
        return split.stream().map(text -> PLANT_SUBSTITUTE.matcher(text).replaceAll(" "))
                .map(text -> "페스코채식".equals(key) ? SEAFOOD_STOCK.matcher(text).replaceAll(" ") : text).toList();
    }

    private static String keyOf(String restriction) {
        String compact = restriction.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
        return KEYS.stream().filter(entry -> entry.getKey().matcher(compact).find())
                .map(Map.Entry::getValue).findFirst().orElse(null);
    }

    // 읽지 못하면 빈 규칙으로 넘어가지 않고 서버가 뜨지 않게 합니다. 빈 규칙은 "겹침 없음"처럼 보입니다.
    private static Map<String, List<String>> loadTerms() {
        try (var input = DietRestrictionReview.class.getResourceAsStream("/recipes/diet-review.json")) {
            return new ObjectMapper().readValue(input, new TypeReference<>() {});
        } catch (IOException | IllegalArgumentException error) {
            throw new IllegalStateException("diet-review.json을 읽지 못했습니다.", error);
        }
    }

    private static AllergenDictionary dictionary() {
        AllergenDictionary dictionary = new AllergenDictionary();
        dictionary.load();
        return dictionary;
    }
}
