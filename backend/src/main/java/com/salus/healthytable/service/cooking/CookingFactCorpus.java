package com.salus.healthytable.service.cooking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 공공기관 자료에서 고른 요리·보관·위생 문장(cooking/ko-cooking-facts.json)을 메모리에 올린 것입니다.
 *
 * 자료는 backend/tools/cooking/build_corpus.py로 만들고 사람이 검토해 커밋합니다. 문장은 원문 그대로이고,
 * topic은 무엇에 대한 문장인지 찾기 쉽게 붙인 이름입니다. 서버는 실행 중에 원문 사이트를 부르지 않습니다.
 */
public record CookingFactCorpus(String license, List<Fact> facts) {

    public record Source(String id, String publisher, String title, int year, String url) {
    }

    // 식품 이름은 앞뒤에 다른 말이 붙지 않은 낱말이어야 맞습니다. "감자"는 "감자를"·"햇감자"·"감자보관"에 맞고
    // "감자칩"·"돼지감자"에는 맞지 않습니다. 뜻이 바뀌지 않는 앞말만 허용합니다("건포도"의 '건'은 아님).
    // "="로 시작하면 앞말과 붙여 쓴 뒷말도 허용하지 않습니다("감", "배" 같은 한 글자 이름).
    // "~"로 시작하면 부분만 같아도 됩니다("얼린", "끓여" 같은 말이나 "버섯"처럼 넓게 볼 이름).
    private static final String PLAIN_PREFIX = "(?<![가-힣])(?:햇|생|날|통|흰|왕|꿀|국산|유기농|친환경|제철)?";
    private static final String PARTICLES = "(?:은|는|이|가|을|를|도|의|만|랑|이랑|와|과|나|이나|하고|처럼|으로|로|야|이야|요|인데|인지)";
    // "밤에", "전에"는 식품이 아니므로 "=" 이름에는 조사 '에'를 허용하지 않습니다.
    private static final String PLACE_PARTICLES = "(?:에|에서|에는|엔|에도|에다|까지)";
    private static final String HANDLING_WORDS = "보관|저장|냉장|냉동|해동|세척|씻|손질|농약|껍질|싹|데치|데친|삶|익히";

    private static String namePattern(String name) {
        String word = Pattern.quote(name.replaceFirst("^[=~]", ""));
        return switch (name.charAt(0)) {
            case '~' -> word;
            case '=' -> "(?<![가-힣])" + word + PARTICLES + "?(?![가-힣])";
            default -> PLAIN_PREFIX + word + "(?:" + PARTICLES + "|" + PLACE_PARTICLES + "){0,2}(?:(?![가-힣])|(?=" + HANDLING_WORDS + "))";
        };
    }

    /** @param only 이 문장이 맞는 식품 이름. null이면 어느 식품에나 맞는 문장입니다.
     * @param states 이 문장이 답이 되는 상황
     * @param cooked true면 이미 조리한 음식에만, false면 조리하지 않은 식품에만 맞는 문장. null이면 둘 다 */
    public record Fact(String topic, String text, Pattern only, Set<CookingSituation.State> states, Boolean cooked,
            Source source) {
        /** 검색용 글자. 주제 이름과 원문을 함께 봅니다. */
        String searchText() {
            return topic + ". " + text;
        }

        /** 특정 식품에만 맞는 문장이면 질문이 그 식품을 말했을 때만 씁니다(나물 데치는 문장을 복어 질문에 쓰지 않게). */
        boolean appliesTo(String question) {
            return only == null || only.matcher(question).find();
        }

        boolean fits(CookingSituation situation) {
            return states.contains(situation.state()) && (cooked == null || cooked == situation.cookedDish());
        }
    }

    /** 형식이 틀리면 예외를 던집니다(빈 자료로 바꾸면 모든 질문이 '근거 없음'이 되므로). */
    public static CookingFactCorpus load(InputStream json, ObjectMapper objectMapper) throws IOException {
        JsonNode root = objectMapper.readTree(json);
        Map<String, Source> sources = new LinkedHashMap<>();
        for (JsonNode node : root.path("sources")) {
            Source source = new Source(text(node, "id"), text(node, "publisher"), text(node, "title"),
                    node.path("year").asInt(), text(node, "url"));
            if (source.year() < 2000 || !source.url().startsWith("https://")) {
                throw new IOException("cooking fact source is invalid: " + source.id());
            }
            sources.put(source.id(), source);
        }
        List<Fact> facts = new ArrayList<>();
        for (JsonNode node : root.path("facts")) {
            Source source = sources.get(text(node, "source"));
            if (source == null) {
                throw new IOException("cooking fact has unknown source: " + text(node, "topic"));
            }
            List<String> names = new ArrayList<>();
            for (JsonNode name : node.path("only")) {
                if (!name.isTextual() || name.asText().replaceFirst("^[=~]", "").isBlank()) {
                    throw new IOException("cooking fact has invalid food name: " + text(node, "topic"));
                }
                names.add(namePattern(name.asText()));
            }
            Pattern only = names.isEmpty() ? null : Pattern.compile(String.join("|", names));
            facts.add(new Fact(text(node, "topic"), text(node, "text"), only, states(node),
                    node.has("cooked") ? node.path("cooked").asBoolean() : null, source));
        }
        if (facts.isEmpty()) {
            throw new IOException("cooking fact corpus is empty");
        }
        return new CookingFactCorpus(text(root, "license"), List.copyOf(facts));
    }

    // 상황이 빠진 문장을 '모든 상황에 맞음'으로 보면 엉뚱한 문장이 다시 나가므로 읽기를 멈춥니다.
    private static Set<CookingSituation.State> states(JsonNode node) throws IOException {
        Set<CookingSituation.State> states = EnumSet.noneOf(CookingSituation.State.class);
        for (JsonNode state : node.path("states")) {
            try {
                states.add(CookingSituation.State.valueOf(state.asText()));
            } catch (IllegalArgumentException error) {
                throw new IOException("cooking fact has unknown state: " + text(node, "topic"), error);
            }
        }
        if (states.isEmpty()) {
            throw new IOException("cooking fact has no state: " + text(node, "topic"));
        }
        return Set.copyOf(states);
    }

    private static String text(JsonNode node, String field) throws IOException {
        JsonNode value = node.path(field);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new IOException("cooking fact corpus field missing: " + field);
        }
        return value.asText();
    }
}
