package com.salus.healthytable.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.salus.healthytable.dto.ChatDto;
import com.salus.healthytable.repository.ChatRecipeCardRepository;
import com.salus.healthytable.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class VoiceCookingService {
    public static final int MAX_TRANSCRIPT_LENGTH = 500;

    static final String INSTRUCTION = """
            사용자의 한국어 음성 발화를 현재 레시피에서 실행할 동작 하나로 해석하세요.
            steps, ingredients, step은 참고 데이터이고 utterance만 사용자의 현재 발화입니다.
            action은 NEXT, PREVIOUS, REPEAT, INGREDIENT, TIMER, STOP, CLARIFY 중 하나입니다.
            NEXT는 다음 단계나 현재 단계가 끝났다는 명확한 보고, PREVIOUS는 이전 단계 요청입니다.
            REPEAT는 현재 조리 설명을 다시 듣거나 중단된 설명을 계속해 달라는 요청입니다.
            INGREDIENT는 레시피에 있는 재료의 양이나 해당 재료를 묻는 경우입니다.
            이때 value는 일치하는 ingredients의 0부터 시작하는 인덱스입니다. 일치가 불명확하면 CLARIFY입니다.
            TIMER는 타이머를 시작해 달라는 명확한 명령입니다. 시간은 앱에서 계산하므로 value는 null입니다.
            단순히 시간을 묻거나, 빠진 숫자·단위를 추정해야 하면 TIMER를 선택하지 마세요.
            STOP은 요리 음성 모드를 명확히 끝내 달라는 요청입니다. 머리말이나 말 끊는 표현 뒤에도 이어지는 실제 질문을 해석하세요.
            예: ingredients가 ["감자 두 개", "대파 반 대"]이고 "잠시만, 대파는 얼마 넣어?"면 {"action":"INGREDIENT","value":1}.
            예: "아까 설명 이어 줘"는 {"action":"REPEAT","value":null}. "2분만 재 줘"는 {"action":"TIMER","value":null}.
            다른 질문이나 명령이 불명확하면 CLARIFY입니다. value가 필요 없는 동작이면 null을 반환하세요.
            action과 value 외에 아무것도 출력하지 마세요.
            """;
    static final Map<String, ?> SCHEMA = Map.of("type", "object", "required", List.of("action", "value"),
            "additionalProperties", false, "properties", Map.of(
                    "action", Map.of("type", "string", "enum", List.of(
                            "NEXT", "PREVIOUS", "REPEAT", "INGREDIENT", "TIMER", "STOP", "CLARIFY")),
                    "value", Map.of("type", List.of("integer", "null"))));
    private static final String CLARIFICATION =
            "잘 이해하지 못했어요. 다음 단계, 다시 설명, 재료의 양, 또는 타이머 시간을 말씀해 주세요.";
    private static final Pattern SPOKEN_DURATION = Pattern.compile(
            "(?<![\\p{L}\\p{N}.,/~～∼〜+−–—-])([0-9]{1,4}|[가-힣]{1,8}?)\\s*(시간|분|초)(?![량씩])");
    private static final Pattern TIMER_DURATION_TAIL = Pattern.compile(
            "^(?:만|으로|을|를)?[\\s,]*(?:[.!?。！？\\s]*$|"
                    + "(?:(?:좀|한번|한 번|일단|먼저|지금)\\s+)*"
                    + "(?:타이머|타\\s+이|재(?:\\s|줘|주|봐|세요|요|$)|맞춰|설정|시작|부탁|해\\s*줘|켜|걸어|알려|카운트다운))");
    private static final Map<String, Integer> SPOKEN_NUMBERS = Map.ofEntries(
            Map.entry("일", 1), Map.entry("한", 1), Map.entry("이", 2), Map.entry("두", 2),
            Map.entry("삼", 3), Map.entry("세", 3), Map.entry("사", 4), Map.entry("네", 4),
            Map.entry("오", 5), Map.entry("다섯", 5), Map.entry("육", 6), Map.entry("여섯", 6),
            Map.entry("칠", 7), Map.entry("일곱", 7), Map.entry("팔", 8), Map.entry("여덟", 8),
            Map.entry("구", 9), Map.entry("아홉", 9), Map.entry("십", 10), Map.entry("열", 10),
            Map.entry("이십", 20), Map.entry("스무", 20), Map.entry("삼십", 30), Map.entry("서른", 30),
            Map.entry("사십", 40), Map.entry("마흔", 40), Map.entry("오십", 50), Map.entry("쉰", 50));

    private final UserRepository users;
    private final ConsentService consents;
    private final ChatSafetyContextService safety;
    private final ChatRecipeCardRepository cards;
    private final VoiceService voice;
    private final LlmService llm;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Semaphore transcriptionCapacity = new Semaphore(2);
    private final Semaphore cookingCapacity = new Semaphore(2);
    private final Map<VoiceTurn, Sinks.One<Boolean>> activeTurns = new ConcurrentHashMap<>();

    @Value("${salus.voice-cooking.enabled:false}")
    private boolean enabled;

    public boolean available(Long userId) {
        return enabled && users.findById(userId)
                .filter(user -> user.hasActivePlus(LocalDateTime.now(clock))).isPresent();
    }

    public void requireVoiceAccess(Long userId) {
        if (!enabled) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "음성 모드를 아직 열지 않았어요.");
        if (!available(userId)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "유효한 PLUS 이용권이 필요해요.");
        consents.requireConsent(userId);
    }

    public void prepare(Long userId) {
        requireVoiceAccess(userId);
        llm.prepareVoiceModel().subscribe();
    }

    public CookingRecipe open(Long userId, String cardId) {
        requireVoiceAccess(userId);
        var record = cards.findByPublicIdAndUserId(cardId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "레시피를 찾을 수 없어요."));
        try {
            var card = mapper.readValue(record.getCardJson(), ChatDto.RecipeCard.class);
            if (card == null || card.getSteps() == null || card.getSteps().isEmpty()) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "조리 순서가 있는 레시피가 필요해요.");
            }
            var ingredients = card.getIngredients() == null ? List.<String>of() : card.getIngredients();
            var relevant = new ArrayList<>(ingredients);
            relevant.addAll(card.getSteps());
            if (card.getTitle() != null) relevant.add(card.getTitle());
            var context = safety.build(Optional.of(userId), null);
            safety.blockFollowUpIfAllergyConflict(context, card.getTitle(), relevant).ifPresent(message -> {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, message);
            });
            return new CookingRecipe(card.getTitle(), card.getSteps(),
                    ingredients,
                    card.getSafetyNotes() == null ? List.of() : card.getSafetyNotes());
        } catch (JsonProcessingException error) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "이 레시피를 읽을 수 없어요.");
        }
    }

    public Mono<Turn> respond(Long userId, UUID requestId, CookingRecipe recipe, int step, byte[] audio) {
        requireStep(recipe, step);
        return withActiveTurn(userId, requestId, () -> transcribeAudio(audio)
                .flatMap(text -> answer(recipe, step, text))
                .defaultIfEmpty(clarify(step)));
    }

    public Mono<Turn> respondToTranscript(Long userId, UUID requestId, CookingRecipe recipe, int step, String text) {
        requireStep(recipe, step);
        return withActiveTurn(userId, requestId, () -> answer(recipe, step, text));
    }

    private static void requireStep(CookingRecipe recipe, int step) {
        if (step < 0 || step >= recipe.steps().size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "조리 단계를 확인해 주세요.");
        }
    }

    private Mono<Turn> answer(CookingRecipe recipe, int step, String text) {
        if (text.isBlank() || text.length() > MAX_TRANSCRIPT_LENGTH) return Mono.just(clarify(step));
        return withinCapacity(cookingCapacity, () -> llm.getChatResponse(LlmService.Task.VOICE_COOKING, input(recipe, step, text), List.of())
                .map(reply -> apply(recipe, step, text, reply))
                .timeout(Duration.ofSeconds(15))
                .onErrorReturn(clarify(step))
                .defaultIfEmpty(clarify(step))
                .map(turn -> new Turn(turn.speech(), turn.step(), turn.timerSeconds(), turn.stop(), text)));
    }

    public Mono<String> transcribe(Long userId, UUID requestId, byte[] audio) {
        return withActiveTurn(userId, requestId, () -> transcribeAudio(audio)
                .filter(text -> text.length() <= MAX_TRANSCRIPT_LENGTH)
                .defaultIfEmpty(""));
    }

    private Mono<String> transcribeAudio(byte[] audio) {
        return withinCapacity(transcriptionCapacity, () -> voice.transcribe(audio));
    }

    private static <T> Mono<T> withinCapacity(Semaphore capacity, Supplier<Mono<T>> action) {
        return Mono.using(() -> {
            if (!capacity.tryAcquire()) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "음성 요청이 많아요. 다시 말씀해 주세요.");
            }
            return capacity;
        }, permit -> Mono.defer(action), Semaphore::release);
    }

    private <T> Mono<T> withActiveTurn(Long userId, UUID requestId, Supplier<Mono<T>> action) {
        return Mono.defer(() -> {
            var key = new VoiceTurn(userId, requestId);
            Sinks.One<Boolean> cancellation = Sinks.one();
            if (activeTurns.putIfAbsent(key, cancellation) != null) {
                return Mono.error(new ResponseStatusException(HttpStatus.CONFLICT, "이미 처리 중인 음성 요청이에요."));
            }
            return Mono.defer(action)
                    .takeUntilOther(cancellation.asMono())
                    .doFinally(signal -> activeTurns.remove(key, cancellation));
        });
    }

    public void cancel(Long userId, UUID requestId) {
        var cancellation = activeTurns.get(new VoiceTurn(userId, requestId));
        if (cancellation != null) cancellation.tryEmitValue(true);
    }

    private String input(CookingRecipe recipe, int step, String text) {
        try {
            return mapper.writeValueAsString(Map.of("step", step, "ingredients", recipe.ingredients(),
                    "steps", recipe.steps(), "utterance", text));
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not serialize voice turn", error);
        }
    }

    Turn apply(CookingRecipe recipe, int step, String transcript, String reply) {
        try {
            var json = mapper.readTree(reply);
            if (json == null || !json.path("action").isTextual()) return clarify(step);
            var number = json.path("value");
            Integer value = number.isIntegralNumber() && number.canConvertToInt() ? number.intValue() : null;
            return switch (Action.valueOf(json.path("action").textValue())) {
                case NEXT -> step + 1 < recipe.steps().size()
                        ? stepReply(recipe, step + 1) : new Turn("마지막 단계예요. 요리를 마쳤다면 종료라고 말씀해 주세요.", step, null, false);
                case PREVIOUS -> stepReply(recipe, Math.max(0, step - 1));
                case REPEAT -> stepReply(recipe, step);
                case INGREDIENT -> value != null && value >= 0 && value < recipe.ingredients().size()
                        ? new Turn(recipe.ingredients().get(value), step, null, false) : clarify(step);
                case TIMER -> timer(step, transcript);
                case STOP -> new Turn("음성 안내를 종료했어요.", step, null, true);
                case CLARIFY -> clarify(step);
            };
        } catch (JsonProcessingException | IllegalArgumentException error) {
            return clarify(step);
        }
    }

    private static Turn timer(int step, String transcript) {
        var duration = SPOKEN_DURATION.matcher(transcript);
        if (!duration.find()) return clarify(step);
        int seconds = 0;
        int previousUnit = Integer.MAX_VALUE;
        int end;
        do {
            String spoken = duration.group(1);
            Integer count = SPOKEN_NUMBERS.get(spoken);
            if (Character.isDigit(spoken.charAt(0))) count = Integer.valueOf(spoken);
            int unit = switch (duration.group(2)) {
                case "시간" -> 3600;
                case "분" -> 60;
                default -> 1;
            };
            if (count == null || count <= 0 || previousUnit <= unit) {
                return clarify(step);
            }
            seconds += count * unit;
            previousUnit = unit;
            end = duration.end();
            int next = end;
            while (next < transcript.length()
                    && (Character.isWhitespace(transcript.charAt(next)) || transcript.charAt(next) == ',')) {
                next++;
            }
            duration.region(next, transcript.length());
        } while (duration.lookingAt());
        // An unrecognized word after a unit can be part of the amount, such as a misheard half minute.
        String tail = transcript.substring(end);
        if (seconds < 1 || seconds > 7200 || !TIMER_DURATION_TAIL.matcher(tail).find()
                || SPOKEN_DURATION.matcher(tail).find()) return clarify(step);
        String length = (seconds >= 60 ? (seconds / 60) + "분 " : "") + (seconds % 60 > 0 ? seconds % 60 + "초 " : "");
        return new Turn(length + "타이머를 시작할게요.", step, seconds, false);
    }

    private static Turn stepReply(CookingRecipe recipe, int step) {
        return new Turn((step + 1) + "단계예요. " + recipe.steps().get(step), step, null, false);
    }

    private static Turn clarify(int step) {
        return new Turn(CLARIFICATION, step, null, false);
    }

    enum Action { NEXT, PREVIOUS, REPEAT, INGREDIENT, TIMER, STOP, CLARIFY }
    private record VoiceTurn(Long userId, UUID requestId) {}
    public record CookingRecipe(String title, List<String> steps, List<String> ingredients, List<String> safetyNotes) {}
    public record Turn(String speech, int step, Integer timerSeconds, boolean stop, String transcript) {
        private Turn(String speech, int step, Integer timerSeconds, boolean stop) {
            this(speech, step, timerSeconds, stop, "");
        }
    }
}
