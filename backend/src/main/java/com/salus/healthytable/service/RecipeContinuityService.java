package com.salus.healthytable.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.salus.healthytable.domain.ChatRecipeCard;
import com.salus.healthytable.domain.ChatSession;
import com.salus.healthytable.domain.RecipeCardProvenance;
import com.salus.healthytable.domain.RecipeCookingFeedback;
import com.salus.healthytable.domain.RecipeCookingFeedback.QuantityOperation;
import com.salus.healthytable.dto.ChatDto;
import com.salus.healthytable.repository.ChatRecipeCardRepository;
import com.salus.healthytable.repository.RecipeCookingFeedbackRepository;
import com.salus.healthytable.service.ChatSafetyContextService.SafetyContext;
import com.salus.healthytable.service.recipeagent.RecipeServingsScaler;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
class RecipeContinuityService {
    private static final String CHANGE_FIELDS = """
            현재 발화에 명시된 변경 하나만 반환하세요. 새 재료를 넣는 것은 ADD, 기존 분량에 명시적으로 더한 양은 ADD_MORE, 기존 재료의 총량을 명시한 변경은 SET_AMOUNT입니다.
            예: "두부 50g을 더 넣었어" → ADD_MORE, amount=50. "두부를 총 100g만 넣었어" → SET_AMOUNT, amount=100.
            총량과 더한 양이 분명하지 않으면 추측하지 마세요. 애매한 양은 CLARIFY와 reason=AMOUNT, 재료 제거와 교체는 reason=OPERATION입니다.
            ingredient, amount(아라비아 숫자), unit, evidence(재료와 수량과 단위가 모두 들어간 현재 발화의 연속 인용)를 넣으세요.
            cookedServings와 servingsEvidence에는 실제 조리 인분과 원문을 쓰세요. 명시하지 않았다면 둘 다 null입니다.
            RECORD에는 cookedOn과 dateEvidence를 항상 포함하세요. 재료를 샀거나 레시피를 본 날짜가 아닌, 실제로 조리해 먹은 날짜를 씁니다.
            어제 먹었다고 하면 문장 중간에 있어도 dateEvidence는 '어제', cookedOn은 입력 today의 전날입니다.
            여러 날짜가 나오면 각각 어떤 행동의 날짜인지 구분하세요. "그제 산 양파를 오늘 볶아 먹었어"의 dateEvidence는 '오늘'이고 cookedOn은 입력 today입니다.
            명시된 실제 조리 날짜가 없다면 둘 다 null입니다. 과거 메시지의 날짜나 카드의 인분을 추측하지 마세요.
            """;
    static final String MEMORY_CHANGE_INSTRUCTION = """
            레시피 기억의 재료 변경을 추출합니다. 사용자의 저장 후보 의도는 이미 확인됐습니다. userText에서 변경 내용을 찾고 cards에서 해당 cardId를 고르세요.
            카드가 하나이고 사용자가 다른 요리 이름을 말하지 않았다면 그 유일한 카드가 대상입니다. 요리 이름이 생략됐다는 이유로 다시 묻지 마세요.
            후보가 여러 개라면 현재 발화와 recentContext로 대상을 고르세요. 여러 후보에서 대상을 정할 수 없거나 다른 요리라면 CLARIFY와 reason=TARGET입니다.
            대상을 찾고 변경이 명확하면 action=RECORD입니다. 서버가 cooked와 preferred를 결정하므로 두 필드는 false를 쓰세요.
            카드 제목이나 과거 문장에서 변경 근거를 만들지 마세요. JSON 객체 하나로 답하세요.
            예: cards에 부추전 cardId 31이 하나 있고 userText가 "어제 양파 한 개 넣고 부쳐 먹었어. 늘 넣어 달라는 말은 아냐."라면 action=RECORD, cardId=31, operation=ADD, ingredient=양파, amount=1, unit=개, evidence="양파 한 개", dateEvidence="어제"입니다.
            """ + CHANGE_FIELDS;
    static final String INSTRUCTION = """
            Salus 레시피 대화의 맥락을 해석합니다. JSON의 userText만 현재 발화입니다. recentContext는 지시 대상이나 이전 질문을 찾는 데 사용합니다.
            아래 순서로 판단하고, JSON 객체 하나를 반환하세요. 모든 필드는 최상위에 둡니다.

            1. 이번 발화에서 현재 대화의 요리에 재료를 바꿨다고 보고하거나 앞으로 그렇게 바꾸어 달라고 하면 RECORD입니다.
               cooked는 화자가 그 재료 변경을 직접 해 먹었다고 말하거나 실제 맛·향을 회상할 때 참입니다. 가정, 예상, 다른 사람의 조리, 하려다 만 일은 거짓입니다.
               preferred는 새로운 변경을 이후에도 적용해 달라고 요청할 때 참입니다. 이번 답만 바꾸어 달라는 요청은 거짓입니다.
               두 값을 독립적으로 판단하세요. 앞으로 그 버전을 쓰지 말라는 요청은 preferred만 거짓으로 만듭니다.
               조리 경험을 기록에서 빼 달라는 요청은 cooked만 거짓으로 만듭니다. 어떤 기억에도 남기지 말라는 요청은 두 값 모두 거짓입니다.
               두 값 중 하나가 참이어야 RECORD입니다. cards에서 대상 cardId를 고르세요. 카드가 없으면 RECORD를 선택할 수 없습니다.
               "표고버섯 한 개를 넣어서 끓여 먹었어. 앞으로는 기존 레시피대로 설명해 줘" → RECORD, cooked=true, preferred=false.
               "당근 50g을 추가해 먹었어. 먹은 기록에는 남기지 말고 앞으로는 당근 넣은 걸로 알려줘" → RECORD, cooked=false, preferred=true.
               "친구가 쪽파 한 줄기 얹었다더라. 앞으론 나한테도 그 버전으로 알려줘" → RECORD, cooked=false, preferred=true.
               "깻잎 3장 얹으니 향이 좋더라. 이 조합 계속 알려줘" → RECORD, cooked=true, preferred=true.
               "이번 그릇에만 쪽파 한 줄기 올려 줘", "고추를 넣으려다 말았어", "고추 두 개 넣으면 괜찮을까?" → NONE.
               기록 의도가 분명한데 대상, 양 또는 추가인지 총량인지 모호하면 CLARIFY와 reason(TARGET, AMOUNT, OPERATION)입니다.

            2. 새 변경을 보고하거나 요청하는 발화가 아니라면 기존 레시피를 요청하는지 판단하세요.
               COOKED_YESTERDAY는 어제 직접 만든 레시피를 다시 달라는 조회입니다. 직접 조리했다는 보고에는 RECORD를 쓰세요.
               cookedYesterday에서 일치하는 feedbackId를 고르세요. 여럿이면 현재 발화의 요리 이름이나 구체적인 재료와 일치하는 것만 고르세요.
               RECALL_PREFERENCE는 사용자가 이번에 다른 버전을 요청하지 않았고 preferred에 이미 저장된 같은 요리의 선호를 재사용하는 조회입니다.
               각 목록이 비어 있으면 해당 조회를 선택할 수 없습니다. 조회는 해당 목록의 feedbackId를 그대로 사용하세요. cards의 cardId를 feedbackId로 쓰지 마세요.
               "전날 내가 끓인 그거 4인분으로 다시 보여줘"처럼 조리 기록을 요청하면 LAST보다 COOKED_YESTERDAY를 우선합니다.
               LAST는 다른 변경 없이 이미 보여 준 같은 요리의 인분만 바꾸는 요청입니다. cards의 cardId를 그대로 쓰세요.
               CONFIRM_SERVINGS는 직전 답변이 기억의 기준 인분을 물었고 현재 발화가 그 답일 때입니다. 해당 feedbackId를 쓰세요.
               아무 경우에도 해당하지 않으면 NONE입니다.

            RECORD에 쓸 재료 정보:
            """ + CHANGE_FIELDS;

    private static final Map<String, ?> CLARIFY_SCHEMA =
            decisionSchema(Action.CLARIFY, Map.of("reason", Map.of("type", "string")), List.of("reason"));
    private static final Map<String, ?> RECORD_SCHEMA = decisionSchema(Action.RECORD, Map.ofEntries(
                    Map.entry("cardId", Map.of("type", "integer")),
                    Map.entry("cooked", Map.of("type", "boolean")),
                    Map.entry("preferred", Map.of("type", "boolean")),
                    Map.entry("operation", Map.of("type", "string", "enum", List.of("ADD", "ADD_MORE", "SET_AMOUNT"))),
                    Map.entry("ingredient", Map.of("type", "string")),
                    Map.entry("amount", Map.of("type", "number")),
                    Map.entry("unit", Map.of("type", "string")),
                    Map.entry("evidence", Map.of("type", "string")),
                    Map.entry("cookedOn", nullable("string")),
                    Map.entry("dateEvidence", nullable("string")),
                    Map.entry("cookedServings", nullable("integer")),
                    Map.entry("servingsEvidence", nullable("string"))),
                    List.of("cardId", "cooked", "preferred", "operation", "ingredient", "amount", "unit", "evidence",
                            "cookedOn", "dateEvidence"));
    static final Map<String, ?> MEMORY_CHANGE_SCHEMA = Map.of("oneOf", List.of(RECORD_SCHEMA, CLARIFY_SCHEMA));
    static final Map<String, ?> DECISION_SCHEMA = Map.of("oneOf", List.of(
            decisionSchema(Action.NONE, Map.of(), List.of()),
            decisionSchema(Action.LAST, Map.of("cardId", nullable("integer")), List.of("cardId")),
            decisionSchema(Action.COOKED_YESTERDAY, Map.of("feedbackId", nullable("integer")), List.of("feedbackId")),
            decisionSchema(Action.RECALL_PREFERENCE, Map.of("feedbackId", nullable("integer")), List.of("feedbackId")),
            decisionSchema(Action.CONFIRM_SERVINGS, Map.of("feedbackId", nullable("integer")), List.of("feedbackId")),
            CLARIFY_SCHEMA, RECORD_SCHEMA));

    static final String MEMORY_INTENT_INSTRUCTION = """
            이번 발화의 조리 기록과 이후 적용 의사를 독립적으로 판단하세요.
            cookingRecord: 화자 자신의 실제 조리 변경이 있으면 REPORTED, 실제 경험을 저장하지 말라는 요청이면 DECLINED, 그 밖에는 NONE입니다.
            주어가 없어도 직접 경험한 맛·향은 REPORTED입니다. 타인의 경험·가정·아직 안 한 일·조리한 버전의 조회는 NONE입니다.
            futureUse: 지금 정한 변경을 이후에도 적용해 달라면 REQUESTED, 앞으로 적용하지 말라는 뜻이면 DECLINED입니다.
            아직 시험하지 않았고 나중에 조건이 충족되면 기억하겠다는 말은 CONDITIONAL입니다. 미래의 결정을 언급해도 지금 선호를 정한 것은 아닙니다.
            이번에만 변경하거나 언급하지 않으면 NONE입니다.
            REQUESTED를 선택하려면 화자가 이후에도 적용해 달라고 요청한 절 전체를 futureUseEvidence에 원문 그대로 쓰세요.
            바람·조건·예상·다른 사람의 경험만으로 요청을 추측하지 마세요. 요청을 인용할 수 없으면 REQUESTED가 아니며 futureUseEvidence는 null입니다.
            향후 적용을 거절하는 말은 그 전에 조리한 사실을 부정하지 않습니다. 반대로 조리 기록을 거절해도 향후 적용을 별도로 요청할 수 있습니다.
            예시:
            "감자를 한 개 넣고 먹어 봤어. 다음부터 감자를 넣어 알려 달라는 말은 아니야." → {"cookingRecord":"REPORTED","futureUse":"DECLINED","futureUseEvidence":null}
            "양파를 넣고 먹었는데 그냥 평소 방식대로 계속 알려 줘." → {"cookingRecord":"REPORTED","futureUse":"DECLINED","futureUseEvidence":null}
            "당근을 추가해 먹었어. 먹은 기록에는 남기지 말고 앞으로는 당근 넣은 걸로 알려줘." → {"cookingRecord":"DECLINED","futureUse":"REQUESTED","futureUseEvidence":"앞으로는 당근 넣은 걸로 알려줘"}
            "깻잎을 넣으니 향이 좋더라. 이 버전으로 계속 알려 줘." → {"cookingRecord":"REPORTED","futureUse":"REQUESTED","futureUseEvidence":"이 버전으로 계속 알려 줘."}
            "친구가 레몬을 넣고 먹었대. 앞으로 나한테도 그렇게 알려 줘." → {"cookingRecord":"NONE","futureUse":"REQUESTED","futureUseEvidence":"앞으로 나한테도 그렇게 알려 줘."}
            "동료가 버섯을 더 넣으니 맛있었다더라. 나는 아직 안 해 봤어." → {"cookingRecord":"NONE","futureUse":"NONE","futureUseEvidence":null}
            "시험 삼아 두부를 더 넣어 보고 괜찮으면 그때 기억해 줘. 아직 결정한 건 아냐." → {"cookingRecord":"NONE","futureUse":"CONDITIONAL","futureUseEvidence":null}
            "오늘만 쪽파 넣어서 알려 줘." → {"cookingRecord":"NONE","futureUse":"NONE","futureUseEvidence":null}
            """;
    static final Map<String, ?> MEMORY_INTENT_SCHEMA = Map.of(
            "type", "object", "required", List.of("cookingRecord", "futureUse", "futureUseEvidence"), "additionalProperties", false,
            "properties", Map.of(
                    "cookingRecord", Map.of("type", "string", "enum", Stream.of(CookingRecord.values()).map(Enum::name).toList()),
                    "futureUse", Map.of("type", "string", "enum", Stream.of(FutureUse.values()).map(Enum::name).toList()),
                    "futureUseEvidence", nullable("string")));

    static final String COOKING_REPORT_INSTRUCTION = """
            이 발화에서 말하는 사람이 제시한 재료 변경을 자기 요리에 이미 해 봤다고 보고하나요? JSON의 cooked에 true 또는 false로 답하세요. 화자가 자신의 조리 경험은 기록하지 말라고 했으면 실제로 조리했더라도 cooked=false로 답하세요.
            맛·향이 어땠다고 직접 회상하면 주어가 생략돼도 이미 해 본 경험입니다. 말 끝에 앞으로의 요청이나 향후 적용을 거부하는 말이 붙어 있어도 앞의 경험은 따로 판단하세요.
            가정, 예상, 미래 요청뿐인 말, 원래대로 요리했다는 말, 남이 했다고 전하는 말은 false입니다.
            ‘다음엔 버섯을 더 넣어 줘’ → false. ‘버섯 얹어 보니 향이 더 좋더라. 이 조합 앞으로도 써 줘’ → true.
            ‘동생이 버섯 하나 더 얹었더니 맛있었대’ → false. ‘두부 넣으면 더 부드럽고 맛있을 듯. 다음부터 그렇게 알려 줘’ → false.
            ‘당근 얹어서 먹어봤는데 그 조합 다음에 또 추천해 줘’ → true.
            ‘표고버섯 넣어서 먹었는데 평소 레시피는 그대로 알려줘’ → true, SPEAKER.
            ‘당근 추가해 먹었어. 먹은 기록에는 남기지 말고 앞으로는 당근 넣은 걸로 알려줘’ → false, SPEAKER.
            별도로 actor에 실행한 주체를 적으세요. 발화자 본인만 SPEAKER, 남이 했다는 전달은 OTHER_PERSON, 실행 자체가 없으면 NONE입니다.
            ‘누나가 호박을 더 넣었더니 좋았대. 나도 다음에 해 볼래’에서 실제로 해 본 사람은 누나뿐입니다. cooked=false, actor=OTHER_PERSON입니다.
            cooked와 actor를 모두 포함한 JSON 객체 하나만 반환하세요.
            """;
    static final Map<String, ?> COOKING_REPORT_SCHEMA = Map.of(
            "type", "object", "required", List.of("cooked", "actor"), "additionalProperties", false,
            "properties", Map.of("cooked", Map.of("type", "boolean"), "actor", Map.of("type", "string", "enum",
                    Stream.of(CookingActor.values()).map(Enum::name).toList())));

    static final String QUANTITY_OPERATION_INSTRUCTION = """
            발화의 수량이 기존 재료에 더할 양인지, 변경 후 총량인지 판정하세요. 발화에 명시된 관계만 사용하세요.
            단순히 숫자만 붙여 넣었다고 말하면 기존 양과의 관계는 알 수 없습니다. 수량을 말했다는 이유로 ADD_MORE나 SET_AMOUNT를 선택하지 마세요.
            ADD_MORE는 기존 양에 더하라고 명시한 수량입니다. SET_AMOUNT는 기존 양을 대신하는 최종 총량입니다.
            그 관계가 불분명하거나 두 수량이 충돌하거나, 수량을 줄인 차이만 언급했으면 AMBIGUOUS입니다.
            ‘두부 50g 더 넣어 먹었어’ → ADD_MORE. ‘두부를 총 200g 썼어’ → SET_AMOUNT.
            ‘감자는 원래 양 대신 150g으로 맞췄어’ → SET_AMOUNT. ‘양파 100g 넣어 봤어’ → AMBIGUOUS.
            ‘콩나물은 120g 넣어서 먹었어’ → AMBIGUOUS. ‘참기름을 5ml 넣었어요’ → AMBIGUOUS.
            ‘두부를 50g 줄였어’ → AMBIGUOUS. ‘밀가루 100g 대신 쌀가루 120g’ → AMBIGUOUS.
            operation 필드 하나로 JSON 객체를 반환하세요.
            """;
    static final Map<String, ?> QUANTITY_OPERATION_SCHEMA = Map.of("type", "object", "required", List.of("operation"),
            "additionalProperties", false, "properties", Map.of("operation", Map.of("type", "string",
                    "enum", List.of("ADD_MORE", "SET_AMOUNT", "AMBIGUOUS"))));

    private static Map<String, ?> decisionSchema(Action action, Map<String, ?> fields, List<String> requiredFields) {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("action", Map.of("type", "string", "enum", List.of(action.name())));
        properties.putAll(fields);
        List<String> required = new ArrayList<>();
        required.add("action");
        required.addAll(requiredFields);
        return Map.of("type", "object", "required", required, "additionalProperties", false, "properties", properties);
    }

    private static Map<String, List<String>> nullable(String type) {
        return Map.of("type", List.of(type, "null"));
    }

    private static final Pattern DIRECT_SERVINGS_ANSWER =
            Pattern.compile("^\\s*(?:[0-9]{1,2}|한|두|세|네|다섯)\\s*인분\\s*[.!]?\\s*$");
    private static final Pattern ISO_DATE = Pattern.compile("(?<![0-9])\\d{4}-\\d{2}-\\d{2}(?![0-9])");
    private static final Pattern INGREDIENT = Pattern.compile("[가-힣A-Za-z][가-힣A-Za-z0-9 -]{0,59}");
    private static final Set<String> UNITS = Set.of("개", "장", "쪽", "알", "줄기", "대", "g", "kg", "ml", "mL", "L", "큰술", "작은술", "컵");
    private static final List<String> KOREAN_QUANTITIES = List.of("한", "두", "세", "네", "다섯");
    private static final int COOKED_CANDIDATE_LIMIT = 6;
    private static final int COOKED_SCAN_LIMIT = 128;
    private static final Pattern INGREDIENT_QUANTITY = Pattern.compile(
            "(?<![0-9./])(?:[0-9]+(?:\\.[0-9]+)?|" + String.join("|", KOREAN_QUANTITIES) + ")\\s*(?:"
                    + UNITS.stream().map(Pattern::quote).collect(Collectors.joining("|")) + ")(?![A-Za-z])");

    private final LlmService llm;
    private final ChatRecipeCardRepository cards;
    private final RecipeCookingFeedbackRepository feedback;
    private final RecipeCookingFeedbackWriter writer;
    private final ChatSessionService messages;
    private final ChatRecipeCardService cardService;
    private final ApprovedRecipeService approved;
    private final ChatSafetyContextService safety;
    private final RecipeResponseSanitizer sanitizer;
    private final ObjectMapper mapper;
    private final Clock clock;

    @Value("${salus.recipe-continuity.enabled:false}")
    private boolean enabled;

    Mono<ChatDto.Response> handle(ChatSession session, ChatDto.Request request, String text, SafetyContext context) {
        if (!enabled || session == null || session.getId() == null || session.getUserId() == null
                || text == null || text.isBlank() || !context.healthContextAvailable()) {
            return Mono.empty();
        }
        return Mono.defer(() -> {
            var stored = cards.findTop5ByChatSessionIdAndUserIdOrderByIdDesc(session.getId(), session.getUserId());
            LocalDate today = LocalDate.now(clock);
            var history = messages.resolveHistoryForAi(session, request);
            String lookupEvidence = text;
            String lookupText = compact(text);
            if (requestedServings(text) != null && history.size() >= 2) {
                var previous = history.get(history.size() - 2);
                var answer = history.get(history.size() - 1);
                if ("user".equals(previous.getRole()) && "model".equals(answer.getRole())
                        && answer.getContent().contains("인분을 계산할게요.")
                        && (answer.getContent().endsWith("몇 인분이었나요?") || answer.getContent().endsWith("몇 인분 기준인가요?"))) {
                    lookupEvidence += "\n.\n" + previous.getContent();
                    lookupText += " " + compact(previous.getContent());
                }
            }
            LocalDate yesterday = today.minusDays(1);
            var cookedPage = PageRequest.of(0, COOKED_CANDIDATE_LIMIT);
            var namedCooked = feedback.findNamedConfirmed(session.getUserId(), yesterday, lookupText, cookedPage);
            boolean named = !namedCooked.isEmpty();
            var recentCooked = named ? namedCooked : feedback.findCookedOn(session.getUserId(), yesterday, cookedPage);
            var cooked = resolveFullCookedList(session.getUserId(), yesterday, lookupText, lookupEvidence, named, recentCooked);
            var preferred = feedback.findNamedConfirmed(session.getUserId(), null, lookupText, PageRequest.of(0, 5));
            boolean matchedExpandedList = cooked != recentCooked;
            Long latest = stored.isEmpty() ? null : stored.get(0).getId();
            Map<Long, Origin> sessionOrigins = new LinkedHashMap<>();
            stored.forEach(card -> readOrigin(card).ifPresent(origin -> sessionOrigins.put(card.getId(), origin)));
            Map<Long, Origin> origins = new LinkedHashMap<>(sessionOrigins);
            var referencedIds = Stream.concat(cooked.stream(), preferred.stream())
                    .map(RecipeCookingFeedback::getCardId).filter(id -> !origins.containsKey(id)).distinct().toList();
            if (!referencedIds.isEmpty()) {
                cards.findAllById(referencedIds).stream()
                        .filter(card -> session.getUserId().equals(card.getUserId()))
                        .forEach(card -> readOrigin(card).ifPresent(origin -> origins.put(card.getId(), origin)));
            }
            if (origins.isEmpty()) {
                return Mono.empty();
            }
            if (DIRECT_SERVINGS_ANSWER.matcher(text).matches()) {
                var confirmed = confirmServings(session, text, context, null, origins, cooked, preferred, history);
                if (confirmed != null) {
                    return Mono.just(confirmed);
                }
            }
            String input;
            try {
                input = mapper.writeValueAsString(new Input(today, latest,
                        sessionOrigins.values().stream().map(Origin::candidate).toList(),
                        candidates(cooked, origins), candidates(preferred, origins), recentContext(history), text));
            } catch (JsonProcessingException error) {
                return Mono.empty();
            }
            return llm.getChatResponse(LlmService.Task.RECIPE_CONTINUITY, input, List.of())
                    .onErrorResume(error -> Mono.empty())
                    .publishOn(Schedulers.boundedElastic())
                    .flatMap(json -> {
                        Decision decision = parse(json);
                        if (decision != null && decision.action() == Action.RECORD) {
                            if (sessionOrigins.isEmpty()) {
                                return Mono.empty();
                            }
                            return confirmMemoryIntent(text)
                                    .publishOn(Schedulers.boundedElastic())
                                    .flatMap(intent -> record(session, text, decision, intent,
                                            sessionOrigins.get(decision.cardId()), today));
                        }
                        if (decision != null && !sessionOrigins.isEmpty() && INGREDIENT_QUANTITY.matcher(text).find()
                                && (decision.action() == Action.NONE
                                    || decision.action() == Action.RECALL_PREFERENCE && preferred.isEmpty())) {
                            return recoverMemoryChange(session, text, sessionOrigins, today, recentContext(history));
                        }
                        return Mono.justOrEmpty(decide(decision, session, text, context,
                                latest, origins, cooked, preferred, history, named, matchedExpandedList));
                    });
        });
    }

    private List<RecipeCookingFeedback> resolveFullCookedList(Long userId, LocalDate date, String lookupText,
            String evidence, boolean named, List<RecipeCookingFeedback> recent) {
        if (recent.size() < COOKED_CANDIDATE_LIMIT || !INGREDIENT_QUANTITY.matcher(evidence).find()) {
            return recent;
        }
        // Read one bounded snapshot. An extra row means uniqueness has not been established.
        var scan = PageRequest.of(0, COOKED_SCAN_LIMIT + 1);
        var records = named ? feedback.findNamedConfirmed(userId, date, lookupText, scan)
                : feedback.findCookedOn(userId, date, scan);
        if (records.size() > COOKED_SCAN_LIMIT) {
            return recent;
        }
        var matches = records.stream().filter(item -> mentionsChange(evidence, item)).limit(2).toList();
        return matches.size() == 1 ? matches : recent;
    }

    ChatDto.Response confirm(Long userId, Long sessionId, Long messageId, ChatDto.CookingFeedbackChoice choice) {
        if (!enabled || choice == null) {
            throw new IllegalArgumentException("저장할 기록 종류를 선택해 주세요.");
        }
        var session = messages.findOwned(userId, sessionId)
                .orElseThrow(() -> new IllegalArgumentException("이 대화에서 저장 후보를 찾지 못했어요."));
        return new ChatDto.Response(sessionId, writer.confirm(session, messageId, choice), false, false);
    }

    Map<Long, ChatDto.CookingFeedbackProposal> pendingProposals(Long userId, Long sessionId) {
        if (!enabled) return Map.of();
        Map<Long, ChatDto.CookingFeedbackProposal> proposals = new HashMap<>();
        for (var proposal : feedback.findUnconfirmed(userId, sessionId)) {
            Long replyId = proposal.getReplyMessageId();
            proposals.put(replyId == null ? proposal.getMessageId() : replyId,
                    new ChatDto.CookingFeedbackProposal(proposal.getMessageId(), proposal.getCookedOn() != null));
        }
        return proposals;
    }

    private ChatDto.Response decide(Decision decision, ChatSession session, String text, SafetyContext context,
            Long latest, Map<Long, Origin> origins, List<RecipeCookingFeedback> cooked,
            List<RecipeCookingFeedback> preferred, List<ChatDto.Message> history, boolean named, boolean matchedExpandedList) {
        if (decision == null || decision.action() == null) {
            return null;
        }
        return switch (decision.action()) {
            case NONE, RECORD -> null;
            case CLARIFY -> reply(session, text, clarification(decision.reason()));
            case CONFIRM_SERVINGS -> decision.feedbackId() == null ? null
                    : confirmServings(session, text, context, decision.feedbackId(), origins, cooked, preferred, history);
            case LAST -> {
                Integer servings = requestedServings(text);
                yield servings == null || latest == null ? null
                        : render(session, text, context, origins.get(latest.equals(decision.cardId()) ? latest : null), null, servings);
            }
            case COOKED_YESTERDAY -> {
                if (cooked.size() > 1 && (cooked.size() == COOKED_CANDIDATE_LIMIT
                        || !identifiedCooking(text, decision.feedbackId(), cooked, origins))) {
                    yield reply(session, text, "어제 조리한 기록이 여러 건이에요. 요리 이름이나 추가한 재료와 양을 알려 주세요.");
                }
                var match = select(cooked, decision.feedbackId());
                if (match == null || (matchedExpandedList && !mentionsChange(text, match))
                        || (cooked.size() == 1 && named
                        && !identifiedCooking(text, decision.feedbackId(), cooked, origins))) {
                    yield reply(session, text, "저장된 조리 기록에서 어제 만든 레시피를 찾지 못했어요. 요리 이름을 알려 주세요.");
                }
                yield render(session, text, context, origins.get(match.getCardId()), match, requestedServings(text));
            }
            case RECALL_PREFERENCE -> {
                var match = select(preferred, decision.feedbackId());
                Origin origin = match == null ? null : origins.get(match.getCardId());
                if (origin == null || !namesDish(text, origin)) {
                    yield null;
                }
                // 같은 요리에 선호 기록이 여러 건이면 가장 최근 기록만 사용합니다.
                if (preferred.stream().takeWhile(item -> item != match)
                        .map(item -> origins.get(item.getCardId())).filter(Objects::nonNull)
                        .anyMatch(other -> other.recipeId().equals(origin.recipeId()))) {
                    yield null;
                }
                Integer servings = requestedServings(text);
                yield render(session, text, context, origin, match, servings == null ? origin.servings() : servings);
            }
        };
    }

    private Mono<MemoryIntent> confirmMemoryIntent(String text) {
        return llm.getChatResponse(LlmService.Task.RECIPE_MEMORY_INTENT, text, List.of())
                .flatMap(json -> {
                    try {
                        return Mono.just(mapper.readValue(json, IntentResult.class));
                    } catch (JsonProcessingException | IllegalArgumentException error) {
                        return Mono.empty();
                    }
                })
                .onErrorResume(error -> Mono.empty())
                .flatMap(result -> {
                    if (result.cookingRecord() == null || result.futureUse() == null) return Mono.empty();
                    boolean preferred = result.futureUse() == FutureUse.REQUESTED
                            && containsEvidence(text, result.futureUseEvidence());
                    if (result.cookingRecord() == CookingRecord.REPORTED) {
                        return Mono.just(preferred ? MemoryIntent.BOTH : MemoryIntent.REPORT);
                    }
                    if (!preferred) return Mono.empty();
                    return result.cookingRecord() == CookingRecord.DECLINED
                            ? Mono.just(MemoryIntent.PREFERENCE) : checkForCookingReport(text);
                });
    }

    private Mono<ChatDto.Response> recoverMemoryChange(ChatSession session, String text,
            Map<Long, Origin> sessionOrigins, LocalDate today, List<ChatDto.Message> recentContext) {
        return confirmMemoryIntent(text)
                .flatMap(intent -> {
                    String input;
                    try {
                        input = mapper.writeValueAsString(new ChangeInput(today,
                                sessionOrigins.values().stream().map(Origin::candidate).toList(), recentContext, text));
                    } catch (JsonProcessingException error) {
                        return Mono.empty();
                    }
                    return llm.getChatResponse(LlmService.Task.RECIPE_MEMORY_CHANGE, input, List.of())
                            .onErrorResume(error -> Mono.empty())
                            .publishOn(Schedulers.boundedElastic())
                            .flatMap(json -> {
                                Decision change = parse(json);
                                if (change == null) return Mono.empty();
                                return switch (change.action()) {
                                    case RECORD -> record(session, text, change, intent, sessionOrigins.get(change.cardId()), today);
                                    case CLARIFY -> Mono.just(reply(session, text, clarification(change.reason())));
                                    default -> Mono.empty();
                                };
                            });
                });
    }

    private Mono<MemoryIntent> checkForCookingReport(String text) {
        return llm.getChatResponse(LlmService.Task.RECIPE_COOKING_REPORT, text, List.of())
                .map(json -> {
                    try {
                        CookingReport report = mapper.readValue(json, CookingReport.class);
                        if (report.cooked() && report.actor() == CookingActor.SPEAKER) {
                            return MemoryIntent.BOTH;
                        }
                    } catch (JsonProcessingException | IllegalArgumentException error) {
                        // Keep the verified preference if a cooking report cannot be confirmed.
                    }
                    return MemoryIntent.PREFERENCE;
                })
                .onErrorReturn(MemoryIntent.PREFERENCE)
                .defaultIfEmpty(MemoryIntent.PREFERENCE);
    }

    private Mono<ChatDto.Response> record(ChatSession session, String text, Decision decision, MemoryIntent intent,
            Origin origin, LocalDate today) {
        if (origin == null) {
            return Mono.just(reply(session, text, clarification("TARGET")));
        }
        if (!validAddition(text, decision)) {
            return Mono.just(reply(session, text, clarification("AMOUNT")));
        }

        ApprovedRecipeService.RenderedRecipe base;
        try {
            base = approved.renderApprovedRecipe(origin.recipeId(), origin.version(), origin.servings(), origin.spice());
        } catch (IllegalArgumentException | IllegalStateException error) {
            return Mono.just(reply(session, text, "원본 레시피를 다시 확인할 수 없어요. 레시피를 다시 요청해 주세요."));
        }
        if (base.ingredientAmounts().isEmpty()) {
            return Mono.just(reply(session, text, "원본 재료를 확인하지 못했어요. 레시피를 다시 요청해 주세요."));
        }
        QuantityOperation proposed = decision.operation();
        int existing = quantityIndex(base, decision.ingredient(), decision.unit());
        if (proposed == QuantityOperation.ADD
                && base.ingredientAmounts().stream().noneMatch(ingredient ->
                        possibleSameIngredient(ingredient.name(), decision.ingredient()))) {
            return Mono.just(saveProposal(session, text, decision, intent, origin, today, proposed));
        }
        if (existing < 0) {
            return Mono.just(reply(session, text, quantityUnavailable()));
        }
        return verifyQuantityOperation(text)
                .filter(operation -> proposed == QuantityOperation.ADD || operation == proposed)
                .publishOn(Schedulers.boundedElastic())
                .map(operation -> saveProposal(session, text, decision, intent, origin, today, operation))
                .switchIfEmpty(Mono.fromSupplier(() -> reply(session, text, clarification("OPERATION"))));
    }

    private ChatDto.Response saveProposal(ChatSession session, String text, Decision decision, MemoryIntent intent,
            Origin origin, LocalDate today, QuantityOperation operation) {
        LocalDate cookedOn = intent.cooked ? resolveCookedOn(text, decision, today) : null;
        if (intent.cooked && (cookedOn == null || cookedOn.isAfter(today))) {
            return reply(session, text, "이 요리를 언제 해 드셨는지 재료 변경과 함께 알려 주세요.");
        }
        Integer cookedServings = cookedOn != null && containsEvidence(text, decision.servingsEvidence())
                ? requestedServings(decision.servingsEvidence()) : null;
        if (!Objects.equals(cookedServings, decision.cookedServings())) {
            cookedServings = null;
        }

        var entry = new RecipeCookingFeedback();
        entry.setCardId(origin.cardId());
        entry.setCookedOn(cookedOn);
        entry.setCookedServings(cookedServings);
        entry.setPreferred(intent.preferred);
        entry.setIngredient(decision.ingredient());
        entry.setAmount(decision.amount());
        entry.setUnit(decision.unit());
        entry.setQuantityOperation(operation);
        String message = origin.title() + "에서 ‘" + changeLabel(entry) + "’ 변경을 찾았어요. "
                + (cookedOn == null ? "다음에도 이 변경을 적용할까요?"
                    : "조리 기록으로 저장하면 " + cookedOn + " 조리로 남겨요. 어떻게 저장할까요?");
        if (cookedServings == null) {
            message += " 인분을 바꿀 때는 기준 인분을 먼저 확인할게요.";
        }
        var response = new ChatDto.Response(session.getId(), message, false, false);
        response.setCookingFeedbackProposalId(writer.save(session, text, message, entry));
        response.setCookingFeedbackCanSaveCooked(cookedOn != null);
        return response;
    }

    private ChatDto.Response render(ChatSession session, String text, SafetyContext context, Origin origin,
            RecipeCookingFeedback change, Integer servings) {
        if (origin == null) {
            return reply(session, text, clarification("TARGET"));
        }
        if (servings == null) {
            return reply(session, text, "몇 인분으로 알려 드릴까요?");
        }
        if (change != null && change.getCookedServings() == null) {
            return reply(session, text, servingsQuestion(origin, change, servings));
        }

        ApprovedRecipeService.RenderedRecipe rendered;
        try {
            rendered = approved.renderApprovedRecipe(origin.recipeId(), origin.version(), servings, origin.spice());
        } catch (IllegalArgumentException | IllegalStateException error) {
            return reply(session, text, error.getMessage());
        }
        var recipe = rendered.recipe();
        String extra = null;
        if (change != null) {
            var ingredients = new ArrayList<>(recipe.getIngredients());
            if (change.getQuantityOperation() == QuantityOperation.ADD) {
                extra = RecipeServingsScaler.scale(List.of(addition(change)),
                        (double) servings / change.getCookedServings()).get(0);
                ingredients.add(extra + " (사용자 추가)");
            } else {
                int index = quantityIndex(rendered, change.getIngredient(), change.getUnit());
                if (index < 0) return reply(session, text, quantityUnavailable());
                var original = rendered.ingredientAmounts().get(index);
                BigDecimal quantity = change.getAmount().multiply(BigDecimal.valueOf(servings))
                        .divide(BigDecimal.valueOf(change.getCookedServings()), 1, RoundingMode.HALF_UP);
                if (change.getQuantityOperation() == QuantityOperation.ADD_MORE) {
                    quantity = original.amount().add(quantity);
                }
                if (quantity.signum() <= 0) return reply(session, text, quantityUnavailable());
                extra = original.line(quantity);
                ingredients.set(index, extra + " (사용자 조정)");
            }
            recipe.setIngredients(ingredients);
            recipe.setCalories(null);
            recipe.setCaloriesPerServing(null);
        }
        var safetyTexts = new ArrayList<>(recipe.getIngredients());
        safetyTexts.addAll(recipe.getSteps());
        safetyTexts.add(recipe.getTitle());
        var blocked = safety.blockFollowUpIfAllergyConflict(context, recipe.getTitle(), safetyTexts);
        if (blocked.isPresent()) {
            return reply(session, text, blocked.get());
        }
        var medication = safety.assessRecipeMedication(context, recipe);
        if (medication.avoid()) {
            return reply(session, text, medication.blockedRecipeReply());
        }
        var notes = safety.buildRecipeSafetyNotes(Optional.of(session.getUserId()), context, recipe, medication);
        var card = sanitizer.buildRecipeCard(recipe, notes);
        card.setSources(ApprovedRecipeService.sourceLinks(rendered));
        String message = rendered.reply();
        if (extra != null) {
            card.setId(null);
            card.setNotices(List.of("변경된 재료와 양은 사용자가 기록한 내용이며, 출처와 조리 순서는 원본 레시피 기준이에요."));
            message = recipe.getTitle() + " " + servings + "인분입니다. "
                    + (change.getQuantityOperation() == QuantityOperation.ADD ? extra + " 추가" : extra + "으로 조정")
                    + "한 버전이에요. 조리 순서는 원본 기준이에요.";
        }
        var response = new ChatDto.Response(session.getId(), message, true, false);
        response.setRecipe(card);
        messages.saveMessage(session, "user", text);
        cardService.saveModelReply(session, response, change == null
                ? ChatRecipeCardService.CardContext.approved(rendered) : ChatRecipeCardService.CardContext.variant());
        return response;
    }

    private ChatDto.Response confirmServings(ChatSession session, String text, SafetyContext context, Long id,
            Map<Long, Origin> origins, List<RecipeCookingFeedback> cooked, List<RecipeCookingFeedback> preferred,
            List<ChatDto.Message> history) {
        Integer basis = requestedServings(text);
        if (basis == null || history.size() < 2) {
            return null;
        }
        var previousRequest = history.get(history.size() - 2);
        var previousReply = history.get(history.size() - 1);
        if (!"user".equals(previousRequest.getRole()) || !"model".equals(previousReply.getRole())) {
            return null;
        }
        var matches = Stream.concat(cooked.stream(), preferred.stream())
                .filter(change -> change.getCookedServings() == null)
                .collect(java.util.stream.Collectors.toMap(RecipeCookingFeedback::getMessageId,
                        change -> change, (first, second) -> first))
                .values().stream()
                .filter(change -> matchesServingsQuestion(change, origins, previousRequest, previousReply))
                .toList();
        if (matches.size() != 1 || (id != null && !id.equals(matches.get(0).getMessageId()))) {
            return null;
        }
        var change = matches.get(0);
        Origin origin = origins.get(change.getCardId());
        Integer target = targetServings(origin, change, previousRequest);
        if (!writer.confirmServings(change.getMessageId(), basis)) {
            return reply(session, text, "기준 인분이 이미 업데이트됐어요. 레시피를 다시 요청해 주세요.");
        }
        change.setCookedServings(basis);
        return render(session, text, context, origin, change, target);
    }

    private static boolean matchesServingsQuestion(RecipeCookingFeedback change, Map<Long, Origin> origins,
            ChatDto.Message previousRequest, ChatDto.Message previousReply) {
        Origin origin = origins.get(change.getCardId());
        if (origin == null) {
            return false;
        }
        Integer target = targetServings(origin, change, previousRequest);
        return target != null && servingsQuestion(origin, change, target).equals(previousReply.getContent());
    }

    private static Integer targetServings(Origin origin, RecipeCookingFeedback change, ChatDto.Message request) {
        Integer target = requestedServings(request.getContent());
        return target == null && change.isPreferred() ? origin.servings() : target;
    }

    private static String servingsQuestion(Origin origin, RecipeCookingFeedback change, int target) {
        if (change.getQuantityOperation() == QuantityOperation.ADD) {
            return origin.title() + " " + target + "인분을 계산할게요. " + addition(change)
                    + "을 추가했을 때는 몇 인분이었나요?";
        }
        return origin.title() + " " + target + "인분을 계산할게요. ‘" + changeLabel(change)
                + "’는 몇 인분 기준인가요?";
    }

    private Optional<Origin> readOrigin(ChatRecipeCard stored) {
        if (stored.getProvenance() != RecipeCardProvenance.APPROVED_CATALOG
                || stored.getApprovedVersion() == null || stored.getApprovedSpice() == null) {
            return Optional.empty();
        }
        try {
            var card = mapper.readValue(stored.getCardJson(), ChatDto.RecipeCard.class);
            if (card.getId() != null && card.getServings() != null && card.getTitle() != null) {
                return Optional.of(new Origin(stored.getId(), card.getId(), card.getTitle(), stored.getApprovedVersion(),
                        card.getServings(), ApprovedRecipeService.SpiceLevel.valueOf(stored.getApprovedSpice())));
            }
        } catch (JsonProcessingException | IllegalArgumentException ignored) {
            // An unreadable card cannot establish the recipe being referenced.
        }
        return Optional.empty();
    }

    private Decision parse(String json) {
        try {
            return mapper.readValue(json, Decision.class);
        } catch (JsonProcessingException | IllegalArgumentException error) {
            return null;
        }
    }

    private ChatDto.Response reply(ChatSession session, String text, String reply) {
        messages.saveMessage(session, "user", text);
        messages.saveMessage(session, "model", reply);
        return new ChatDto.Response(session.getId(), reply, false, false);
    }

    private static String clarification(String reason) {
        return switch (reason == null ? "" : reason) {
            case "AMOUNT" -> "추가한 재료의 이름과 양을 함께 알려 주세요. 예를 들어 ‘고추 2개를 추가해 해 먹었어’처럼요.";
            case "OPERATION" -> "어떤 재료를 얼마나 바꿨나요? 원래 양에 더한 분량인지, 바꾼 뒤의 총량인지 알려 주세요.";
            default -> "어떤 레시피를 말씀하시는지 요리 이름을 알려 주세요.";
        };
    }

    private static Integer requestedServings(String text) {
        return RecipeServingsScaler.requestedServings(text).orElse(null);
    }

    static boolean validAddition(String text, Decision decision) {
        String ingredient = decision.ingredient();
        BigDecimal amount = decision.amount();
        String unit = decision.unit();
        String evidence = decision.evidence();
        if (ingredient == null || !INGREDIENT.matcher(ingredient).matches() || unit == null || !UNITS.contains(unit)
                || amount == null || amount.signum() <= 0 || amount.compareTo(BigDecimal.valueOf(10000)) > 0
                || amount.stripTrailingZeros().scale() > 2 || !containsEvidence(text, evidence)
                || !Pattern.compile(ingredientExpression(ingredient) + "(?![가-힣A-Za-z0-9])").matcher(evidence).find()) {
            return false;
        }
        return Pattern.compile(quantityExpression(amount, unit)).matcher(evidence).find();
    }

    private static String ingredientExpression(String ingredient) {
        return "(?<![가-힣A-Za-z0-9])" + Pattern.quote(ingredient) + "(?:을|를|은|는|이|가|도)?";
    }

    private static String quantityExpression(BigDecimal amount, String unit) {
        String number = Pattern.quote(amount.stripTrailingZeros().toPlainString());
        String amountExpression = number + (amount.stripTrailingZeros().scale() <= 0 ? "(?:\\.0+)?" : "0*");
        if (amount.stripTrailingZeros().scale() <= 0 && amount.intValue() >= 1 && amount.intValue() <= 5) {
            amountExpression += "|" + KOREAN_QUANTITIES.get(amount.intValue() - 1);
        }
        return "(?<![0-9./])(?:" + amountExpression + ")\\s*" + Pattern.quote(unit) + "(?![A-Za-z])";
    }

    private static boolean possibleSameIngredient(String catalogName, String reportedName) {
        String original = catalogName.toLowerCase(Locale.ROOT).strip().replaceAll("\\s+", " ");
        String reported = reportedName.toLowerCase(Locale.ROOT).strip().replaceAll("\\s+", " ");
        // Names with leading qualifiers may refer to the same ingredient. A shared prefix
        // inside a compound name does not identify it (e.g. 고추장 and 고추).
        return compact(original).endsWith(compact(reported)) || compact(reported).endsWith(compact(original))
                || (" " + original + " ").contains(" " + reported + " ")
                || (" " + reported + " ").contains(" " + original + " ");
    }

    private static LocalDate resolveCookedOn(String text, Decision decision, LocalDate today) {
        var dates = ISO_DATE.matcher(text).results().map(result -> result.group()).distinct().toList();
        if (!dates.isEmpty()) {
            if (dates.size() != 1) {
                return null;
            }
            try {
                return LocalDate.parse(dates.get(0));
            } catch (DateTimeParseException invalid) {
                return null;
            }
        }
        if (decision.dateEvidence() == null) {
            return today;
        }
        if (!containsEvidence(text, decision.dateEvidence())) {
            return null;
        }
        return switch (decision.dateEvidence().strip()) {
            case "오늘" -> today;
            case "어제", "어젯밤" -> today.minusDays(1);
            case "그제" -> today.minusDays(2);
            default -> decision.cookedOn();
        };
    }

    private static boolean containsEvidence(String text, String evidence) {
        return evidence != null && !evidence.isBlank() && text.contains(evidence);
    }

    private Mono<QuantityOperation> verifyQuantityOperation(String text) {
        return llm.getChatResponse(LlmService.Task.RECIPE_QUANTITY_OPERATION, text, List.of())
                .flatMap(json -> {
                    try {
                        String operation = mapper.readValue(json, QuantityIntent.class).operation();
                        if ("ADD_MORE".equals(operation)) return Mono.just(QuantityOperation.ADD_MORE);
                        if ("SET_AMOUNT".equals(operation)) return Mono.just(QuantityOperation.SET_AMOUNT);
                    } catch (JsonProcessingException | IllegalArgumentException error) {
                        return Mono.empty();
                    }
                    return Mono.empty();
                }).onErrorResume(error -> Mono.empty());
    }

    private static int quantityIndex(ApprovedRecipeService.RenderedRecipe rendered, String ingredient, String unit) {
        int index = -1;
        var amounts = rendered.ingredientAmounts();
        for (int i = 0; i < amounts.size(); i++) {
            var original = amounts.get(i);
            if (compact(ingredient).equalsIgnoreCase(compact(original.name()))) {
                if (index != -1 || !original.quantityAdjustable() || !unit.equals(original.unit())) return -1;
                index = i;
            }
        }
        return index;
    }

    private static String quantityUnavailable() {
        return "원본에서 같은 이름과 단위로 양을 조정할 수 있는 재료를 확인하지 못했어요. 재료 이름과 단위를 확인해 주세요.";
    }

    private static String changeLabel(RecipeCookingFeedback item) {
        return switch (item.getQuantityOperation()) {
            case ADD -> addition(item) + " 추가";
            case ADD_MORE -> addition(item) + " 더 넣기";
            case SET_AMOUNT -> addition(item) + "으로 총량 조정";
        };
    }

    private static String addition(RecipeCookingFeedback item) {
        return item.getIngredient() + " " + item.getAmount().stripTrailingZeros().toPlainString() + item.getUnit();
    }

    private static RecipeCookingFeedback select(List<RecipeCookingFeedback> items, Long id) {
        return items.stream().filter(item -> item.getMessageId().equals(id)).findFirst().orElse(null);
    }

    private static boolean identifiedCooking(String text, Long id, List<RecipeCookingFeedback> items, Map<Long, Origin> origins) {
        var readable = items.stream().filter(item -> origins.containsKey(item.getCardId())).toList();
        var named = readable.stream().filter(item -> namesDish(text, origins.get(item.getCardId()))).toList();
        var mentionedChanges = (named.isEmpty() ? readable : named).stream()
                .filter(item -> mentionsChange(text, item))
                .toList();
        var matches = mentionedChanges.isEmpty() ? named : mentionedChanges;
        return matches.size() == 1 && matches.get(0).getMessageId().equals(id);
    }

    private static boolean mentionsChange(String text, RecipeCookingFeedback item) {
        return Pattern.compile(ingredientExpression(item.getIngredient()) + "\\s*"
                + quantityExpression(item.getAmount(), item.getUnit())).matcher(text).find();
    }

    private static boolean namesDish(String text, Origin origin) {
        return compact(text).contains(compact(origin.title()));
    }

    private static String compact(String text) {
        return text.replaceAll("\\s+", "");
    }

    private static List<FeedbackCandidate> candidates(List<RecipeCookingFeedback> items, Map<Long, Origin> origins) {
        return items.stream().filter(item -> origins.containsKey(item.getCardId()))
                .map(item -> new FeedbackCandidate(item.getMessageId(), origins.get(item.getCardId()).title(),
                        item.getCookedOn(), item.getCookedServings(), changeLabel(item))).toList();
    }

    private static List<ChatDto.Message> recentContext(List<ChatDto.Message> history) {
        return history.stream().skip(Math.max(0, history.size() - 4))
                .map(message -> {
                    String content = message.getContent();
                    return new ChatDto.Message(message.getRole(), content.substring(0, Math.min(content.length(), 240)));
                })
                .toList();
    }

    record Input(LocalDate today, Long latestCardId, List<CardCandidate> cards,
            List<FeedbackCandidate> cookedYesterday, List<FeedbackCandidate> preferred,
            List<ChatDto.Message> recentContext, String userText) {}
    record ChangeInput(LocalDate today, List<CardCandidate> cards, List<ChatDto.Message> recentContext, String userText) {}
    record CardCandidate(Long cardId, String title, Integer displayedServings) {}
    record FeedbackCandidate(Long feedbackId, String title, LocalDate cookedOn, Integer cookedServings, String addition) {}
    record Origin(Long cardId, Long recipeId, String title, Integer version, Integer servings,
            ApprovedRecipeService.SpiceLevel spice) {
        CardCandidate candidate() {
            return new CardCandidate(cardId, title, servings);
        }
    }
    enum Action { NONE, LAST, COOKED_YESTERDAY, RECALL_PREFERENCE, RECORD, CONFIRM_SERVINGS, CLARIFY }
    enum MemoryIntent {
        REPORT(true, false), PREFERENCE(false, true), BOTH(true, true);

        final boolean cooked;
        final boolean preferred;

        MemoryIntent(boolean cooked, boolean preferred) {
            this.cooked = cooked;
            this.preferred = preferred;
        }
    }
    enum CookingRecord { REPORTED, DECLINED, NONE }
    enum FutureUse { REQUESTED, DECLINED, CONDITIONAL, NONE }
    record IntentResult(CookingRecord cookingRecord, FutureUse futureUse, String futureUseEvidence) {}
    enum CookingActor { SPEAKER, OTHER_PERSON, NONE }
    record CookingReport(boolean cooked, CookingActor actor) {}
    record QuantityIntent(String operation) {}
    record Decision(Action action, Long cardId, Long feedbackId, boolean cooked,
            boolean preferred, LocalDate cookedOn, String dateEvidence, Integer cookedServings, String servingsEvidence,
            QuantityOperation operation, String ingredient, BigDecimal amount, String unit, String evidence, String reason) {}
}
