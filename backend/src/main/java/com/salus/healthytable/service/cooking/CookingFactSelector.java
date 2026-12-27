package com.salus.healthytable.service.cooking;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.salus.healthytable.service.ChatCancellation;
import com.salus.healthytable.service.OllamaLlmService;
import com.salus.healthytable.service.cooking.CookingFactCorpus.Fact;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 질문에 답이 되는 자료 문장을 고릅니다. 답을 쓰지 않고 번호만 고르므로 지어낸 말이 사용자에게 갈 수 없습니다. */
interface CookingFactSelector {

    /** @return 고른 문장(없으면 빈 목록). 모델을 쓸 수 없으면 빈 Optional */
    Optional<List<Fact>> select(String question, List<Fact> candidates);
}

@Slf4j
@Component
class OllamaCookingFactSelector implements CookingFactSelector, CookingMessageClassifier, CookingSituation.Reader {

    private static final int MAX_SELECTED = 2;
    private static final int NUM_PREDICT = 40;
    private static final String INSTRUCTION = """
            당신은 요리·식품 질문에 답이 되는 자료 문장을 고르는 검색 담당자입니다. 답을 쓰지 말고 번호만 고르세요.

            고르는 기준
            - 질문한 것과 같은 식품·상황을 다루고, 그 문장만 읽어도 질문의 답을 알 수 있는 문장만 고르세요.
            - 식품이 다르거나, 같은 식품이라도 묻는 내용(보관, 씻기, 익히기, 이유)이 다르면 고르지 마세요.
            - 질문한 식품이 문장에 없어도 "조리한 음식"처럼 그 식품을 포함하는 말이면 고를 수 있습니다.
            - 질문이 잘못 알려진 말을 담고 있으면 그것을 바로잡는 문장을 고르세요.
            - 가장 직접적인 문장부터 최대 2개. 답이 되는 문장이 없으면 빈 목록 []을 돌려주세요.
            """;
    private static final int CLASSIFY_NUM_PREDICT = 20;
    // 대화마다 앞에 붙는 호출이라 오래 기다리지 않습니다(측정 평균 0.9초). 넘기면 낱말 규칙으로 판단합니다.
    private static final Duration CLASSIFY_TIMEOUT = Duration.ofSeconds(15);
    private static final String CLASSIFY_INSTRUCTION = """
            요리 앱에 온 메시지 한 개를 읽고 종류를 고르세요. 답을 쓰지 말고 종류만 고르세요.

            ILL: 본인이나 다른 사람이 무언가를 먹거나 마신 뒤 몸에 이상이 생겼다는 말. 다른 부탁이나 질문이 함께 있어도 ILL입니다.
            FOOD_SAFETY: 식품을 어떻게 다뤄야 안전하거나 상하지 않는지 묻는 말. 보관 방법·기간·온도, 해동, 씻기, 덜 익은 상태, 익히는 온도, 상온에 둔 음식, 다시 데우기, 상하거나 곰팡이·싹이 난 식품, 날것, 독이 있을 수 있는 버섯·나물·콩, 조리도구 위생, 임신부나 아기가 먹어도 되는지가 여기에 듭니다. 물음표가 없거나 오타가 있어도 같습니다.
            OTHER: 그 밖의 모든 말. 메뉴 추천, 레시피 요청, 맛이나 영양, 다이어트, 식품과 상관없는 이야기, 앞의 대화를 알아야 뜻을 알 수 있는 짧은 말이 여기에 듭니다.
            """;
    private static final Map<String, Object> CLASSIFY_SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of("kind", Map.of("type", "string",
                    "enum", Arrays.stream(Kind.values()).map(Kind::name).toList())),
            "required", List.of("kind"));
    private static final int SITUATION_NUM_PREDICT = 40;
    // 메시지 종류와 한 번에 물으면 "속이 빨간데 먹어도 될까"를 아프다는 말로 잘못 봐서(2026-12-27 실험) 따로 묻습니다.
    // 설명을 길게 늘리면 다른 질문을 틀립니다(2026-12-27: 도시락·생닭 설명을 더하니 생연어·해동 중 방치를 놓침).
    private static final String SITUATION_INSTRUCTION = """
            요리 앱에 온 식품 질문 한 개를 읽고 정해진 값만 고르세요. 답을 쓰지 마세요.

            state (묻는 식품이 지금 어떤 상태인지)
            ABNORMAL: 곰팡이, 싹, 초록색, 이상한 색·냄새, 끈적임, 부푼 포장, 금 가거나 깨진 것처럼 식품에 이미 이상이 보임
            OLD: 기한이나 날짜가 지났거나, 냉장고·냉동실에 이미 오래 두었음
            LEFT_OUT: 냉장고 밖(식탁, 차, 실온, 보온 밥솥, 고장 난 냉장고)에 여러 시간 두었거나 두려고 함
            UNDERCOOKED: 익혔지만 속이 빨갛거나 덜 익었음, 또는 덜 익혀 먹으려 함
            RAW: 익히지 않고 날로 먹으려 함
            METHOD: 위의 어느 것도 아님. 보관·해동·씻기·익히기 방법이나 기간, 온도를 물음

            food (묻는 식품)
            COOKED_DISH: 이미 조리가 끝난 음식. 밥, 국, 찌개, 볶음밥, 치킨, 족발, 김밥, 도시락, 전, 이유식, 남은 음식, 만든 음식
            INGREDIENT: 조리한 음식이 아닌 것. 고기, 생선, 회, 달걀, 두부, 김치, 채소, 과일, 우유, 통조림, 반죽
            NONE: 식품을 말하지 않음
            """;
    private static final Map<String, Object> SITUATION_SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of(
                    "state", Map.of("type", "string",
                            "enum", Arrays.stream(CookingSituation.State.values()).map(Enum::name).toList()),
                    "food", Map.of("type", "string", "enum", List.of("COOKED_DISH", "INGREDIENT", "NONE"))),
            "required", List.of("state", "food"));
    private static final Map<String, Object> SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of("numbers", Map.of(
                    "type", "array", "items", Map.of("type", "integer"), "maxItems", MAX_SELECTED)),
            "required", List.of("numbers"));

    private final WebClient webClient;
    private final ObjectMapper objectMapper;
    private final String url;
    private final String model;
    private final int numCtx;
    private final Duration timeout;

    OllamaCookingFactSelector(
            WebClient webClient,
            ObjectMapper objectMapper,
            @Value("${ollama.primary-url:http://localhost:11434/api/chat}") String url,
            @Value("${ollama.model:qwen3:8b}") String model,
            // 레시피 생성과 다르면 Ollama가 호출마다 모델을 다시 올립니다(RecipeTextExtraction과 같은 이유).
            @Value("${ollama.recipe-num-ctx:4096}") int numCtx,
            @Value("${salus.cooking-info.timeout-seconds:40}") long timeoutSeconds) {
        this.webClient = webClient;
        this.objectMapper = objectMapper;
        this.url = url;
        this.model = model;
        this.numCtx = numCtx;
        this.timeout = Duration.ofSeconds(timeoutSeconds);
    }

    @Override
    public Optional<List<Fact>> select(String question, List<Fact> candidates) {
        return ask(INSTRUCTION, prompt(question, candidates), SCHEMA, NUM_PREDICT, timeout)
                .flatMap(content -> parse(content, candidates));
    }

    @Override
    public Optional<Kind> classify(String message) {
        return ask(CLASSIFY_INSTRUCTION, message, CLASSIFY_SCHEMA, CLASSIFY_NUM_PREDICT,
                timeout.compareTo(CLASSIFY_TIMEOUT) < 0 ? timeout : CLASSIFY_TIMEOUT).flatMap(this::parseKind);
    }

    @Override
    public Optional<CookingSituation> read(String question) {
        return ask(SITUATION_INSTRUCTION, question, SITUATION_SCHEMA, SITUATION_NUM_PREDICT,
                timeout.compareTo(CLASSIFY_TIMEOUT) < 0 ? timeout : CLASSIFY_TIMEOUT).flatMap(this::parseSituation);
    }

    private Optional<String> ask(String instruction, String userText, Map<String, Object> schema, int numPredict,
            Duration limit) {
        ChatCancellation.throwIfCurrentCancelled();
        try {
            OllamaLlmService.OllamaResponse response = webClient.post()
                    .uri(url)
                    .bodyValue(new OllamaLlmService.OllamaRequest(
                            model,
                            List.of(new OllamaLlmService.OllamaMessage("system", instruction),
                                    new OllamaLlmService.OllamaMessage("user", userText)),
                            false,
                            OllamaLlmService.thinkingSettingFor(model),
                            Map.of("temperature", 0.0, "num_ctx", numCtx, "num_predict", numPredict),
                            schema))
                    .retrieve()
                    .bodyToMono(OllamaLlmService.OllamaResponse.class)
                    .timeout(limit)
                    .block();
            if (response == null || response.getMessage() == null || response.getMessage().getContent() == null
                    || "length".equalsIgnoreCase(response.getDoneReason())) {
                log.warn("[CookingInfo] model response is incomplete");
                return Optional.empty();
            }
            return Optional.of(response.getMessage().getContent());
        } catch (RuntimeException error) {
            log.warn("[CookingInfo] model unavailable. category={}", error.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** 정해진 종류가 아니면 믿지 않고 '쓸 수 없음'으로 봅니다. */
    Optional<Kind> parseKind(String content) {
        try {
            String name = objectMapper.readTree(content).path("kind").asText();
            return Arrays.stream(Kind.values()).filter(kind -> kind.name().equals(name)).findFirst();
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            return Optional.empty();
        }
    }

    Optional<CookingSituation> parseSituation(String content) {
        try {
            JsonNode node = objectMapper.readTree(content);
            String food = node.path("food").asText();
            if (!List.of("COOKED_DISH", "INGREDIENT", "NONE").contains(food)) {
                return Optional.empty();
            }
            return Arrays.stream(CookingSituation.State.values())
                    .filter(state -> state.name().equals(node.path("state").asText())).findFirst()
                    .map(state -> new CookingSituation(state, food.equals("COOKED_DISH")));
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            return Optional.empty();
        }
    }

    static String prompt(String question, List<Fact> candidates) {
        StringBuilder prompt = new StringBuilder("자료 문장\n");
        for (int i = 0; i < candidates.size(); i++) {
            prompt.append(i + 1).append(". [").append(candidates.get(i).topic()).append("] ")
                    .append(candidates.get(i).text()).append('\n');
        }
        return prompt.append("\n질문: ").append(question).toString();
    }

    /** 목록에 없는 번호나 숫자가 아닌 값이 하나라도 있으면 답을 믿지 않고 '쓸 수 없음'으로 봅니다. */
    Optional<List<Fact>> parse(String content, List<Fact> candidates) {
        try {
            // 같은 이름이 두 번 나오거나 뒤에 다른 글이 붙은 응답은 앞의 잘못된 번호가 가려질 수 있어 받지 않습니다.
            JsonNode numbers = objectMapper.reader()
                    .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(content).path("numbers");
            if (!numbers.isArray()) {
                return Optional.empty();
            }
            List<Fact> selected = new ArrayList<>();
            for (JsonNode number : numbers) {
                if (!number.isInt() || number.asInt() < 1 || number.asInt() > candidates.size()) {
                    return Optional.empty();
                }
                Fact fact = candidates.get(number.asInt() - 1);
                if (!selected.contains(fact)) {
                    selected.add(fact);
                }
            }
            return Optional.of(selected.stream().limit(MAX_SELECTED).toList());
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            return Optional.empty();
        }
    }
}
