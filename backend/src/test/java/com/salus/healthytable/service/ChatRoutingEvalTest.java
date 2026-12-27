package com.salus.healthytable.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 채팅 첫 단계 경로(복용약·섭취 가능 여부·레시피·메뉴·요리 질문·일반 대화)를 판정 세트로 측정합니다.
 *
 * <p>현재 규칙의 기준선을 기록하는 측정용 테스트입니다. 정답률로 실패시키지 않고
 * {@code target/routing-eval/report.txt}에 결과를 남깁니다. 세트 자체의 형식만 단언합니다.
 * 경로 판단은 {@link ChatService#processChat}의 첫 분기(FoodSafetyQuestion → ChatIntentClassifier)와 같은 순서입니다.
 */
class ChatRoutingEvalTest {

    record Case(String id, String message, String expected, boolean safetyCritical) {}
    record Dataset(String scope, String provenance, List<String> labels, List<Case> cases) {}

    private final ChatIntentClassifier classifier = new ChatIntentClassifier();

    static String route(ChatIntentClassifier classifier, String message) {
        var question = FoodSafetyQuestion.parse(message);
        if (question.isPresent()) {
            return question.get().kind() == FoodSafetyQuestion.Kind.MEDICATION_INTERACTION ? "MEDICATION" : "FOOD_SAFETY";
        }
        return switch (classifier.classify(message)) {
            case RECIPE_REQUEST -> "RECIPE";
            case MENU_RECOMMENDATION -> "MENU";
            case COOKING_QUESTION -> "COOKING_QUESTION";
            case GENERAL_CHAT -> "GENERAL";
        };
    }

    @Test
    void measuresCurrentRoutingAgainstTheLabeledSet() throws Exception {
        Dataset dataset;
        try (InputStream input = getClass().getResourceAsStream("/routing/chat-routing-eval.json")) {
            assertThat(input).as("판정 세트 파일").isNotNull();
            dataset = new ObjectMapper().readValue(input, Dataset.class);
        }
        assertThat(dataset.cases()).isNotEmpty().extracting(Case::id).doesNotHaveDuplicates();
        assertThat(dataset.cases()).allMatch(c -> dataset.labels().contains(c.expected()));
        assertThat(dataset.cases().stream().map(Case::expected).collect(Collectors.toSet()))
                .containsExactlyInAnyOrderElementsOf(Set.copyOf(dataset.labels()));

        StringBuilder report = new StringBuilder("# 채팅 첫 단계 경로 기준선\n");
        int correct = 0;
        int critical = 0;
        int criticalMissed = 0;
        Map<String, int[]> perLabel = new TreeMap<>();
        StringBuilder misses = new StringBuilder();
        for (Case c : dataset.cases()) {
            String actual = route(classifier, c.message());
            boolean ok = actual.equals(c.expected());
            correct += ok ? 1 : 0;
            int[] counts = perLabel.computeIfAbsent(c.expected(), key -> new int[2]);
            counts[0]++;
            counts[1] += ok ? 1 : 0;
            if (c.safetyCritical()) {
                critical++;
                // 복용약 질문이 섭취 질문으로 가는 것도 상호작용 확인을 놓치므로 놓침으로 셉니다.
                criticalMissed += ok ? 0 : 1;
            }
            if (!ok) {
                misses.append(c.id()).append(c.safetyCritical() ? " [안전]" : "").append(" 기대 ").append(c.expected())
                        .append(" → 실제 ").append(actual).append(" : ").append(c.message()).append('\n');
            }
        }
        report.append("전체 ").append(correct).append('/').append(dataset.cases().size()).append('\n');
        report.append("안전 관련(복용약·섭취) 놓침 ").append(criticalMissed).append('/').append(critical).append('\n');
        perLabel.forEach((label, counts) -> report.append("- ").append(label).append(' ')
                .append(counts[1]).append('/').append(counts[0]).append('\n'));
        report.append("\n## 틀린 경로\n").append(misses);

        Path out = Path.of("target", "routing-eval", "report.txt");
        Files.createDirectories(out.getParent());
        Files.writeString(out, report.toString(), StandardCharsets.UTF_8);
        System.out.println(report);
    }
}
