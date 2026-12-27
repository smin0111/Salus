package com.salus.healthytable.service.cooking;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.salus.healthytable.dto.ChatDto;
import com.salus.healthytable.service.cooking.CookingFactCorpus.Fact;
import com.salus.healthytable.service.cooking.CookingFactCorpus.Source;
import com.salus.healthytable.service.cooking.CookingMessageClassifier.Kind;
import com.salus.healthytable.service.ingredient.OllamaEmbeddingClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.IdentityHashMap;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 보관·해동·세척·익힘·독버섯 같은 요리 상식 질문에 공공기관 자료의 원문 문장으로만 답합니다.
 *
 * 2026-11-01 평가에서 일반 대화 모델(qwen3:8b)은 이런 질문의 18%만 맞혔고, 11%는 위험한 쪽으로 안내했으며, 모른다고 한 적은 없었습니다.
 * 0. 모델이 메시지 종류를 고릅니다(CookingMessageClassifier). 먹고 아프다는 말이면 병원 안내만 바로 보여 줍니다.
 * 1. 묻는 식품과 묻는 일(씻기·보관·온도 등)이 맞는 문장 중에서 질문과 비슷한 후보 8개를 찾습니다(임베딩, 없으면 글자 겹침).
 * 2. 모델은 후보의 번호만 고릅니다(CookingFactSelector). 답 문장은 만들지 않습니다.
 * 3. 고른 문장을 원문 그대로 출처와 함께 보여 줍니다. 틀리면 해가 될 수 있는 질문인데 고른 문장이 없으면 지어내지 않고 보류합니다.
 */
@Slf4j
@Service
public class CookingInfoService {

    static final String CORPUS_RESOURCE = "cooking/ko-cooking-facts.json";
    private static final int CANDIDATES = 8;
    // 보관·세척처럼 정해진 말이 없는 질문("고기 재울 때 왜 배를 넣어?")은 이만큼 비슷한 문장이 있을 때만 모델에 묻습니다.
    private static final double RELATED_SIMILARITY = 0.60;
    private static final int EMBED_BATCH = 64;
    private static final Duration QUESTION_EMBED_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration WARMUP_EMBED_TIMEOUT = Duration.ofSeconds(60);
    private static final long WARMUP_RETRY_MILLIS = Duration.ofMinutes(5).toMillis();

    static final String NO_EVIDENCE_REPLY = "확실하지 않아요. 이 질문에 맞는 내용을 검토한 공공기관 자료에서 찾지 못했어요. "
            + "잘못 안내하면 위험할 수 있어 추측해서 답하지 않을게요.\n\n"
            + "제품이라면 포장에 적힌 보관·조리 방법을 먼저 확인해 주세요. 식품안전나라(foodsafetykorea.go.kr)에서도 찾아볼 수 있어요.";
    static final String UNAVAILABLE_REPLY = "지금은 자료를 확인하지 못했어요. 잘못 안내하면 위험할 수 있어 추측해서 답하지 않을게요. "
            + "잠시 후 다시 물어봐 주세요.";

    // 모델이 식품만 같고 답은 아닌 문장을 고를 때가 있습니다("감자 초록색 부분 깎아내면 돼?"에 감자 보관 문장). 고른 문장을 모델에
    // 다시 확인시키면 맞는 문장도 67개 중 18개를 버려(2026-12-27 실험) 쓰지 않고, 답처럼 단정하지 않습니다.
    static final String RELATED_LEAD = "질문과 관련해 찾은 공공기관 자료예요. 질문하신 상황에 꼭 맞는 답이 아닐 수 있어요.";
    static final String DO_NOT_JUDGE_NOTICE = "덜 익었거나 상했을 수 있는 음식을 이 내용만 보고 먹어도 된다고 판단하지 마세요.";

    /** info는 근거 문장이 있을 때만 채웁니다. */
    public record Answer(String reply, ChatDto.IngredientInfo info) {
    }

    private record Ranked(List<Fact> facts, double bestSimilarity) {
    }

    private record Scored(Fact fact, double score) {
    }

    private final boolean enabled;
    private final CookingFactCorpus corpus;
    private final OllamaEmbeddingClient embeddingClient;
    private final CookingFactSelector selector;
    private final CookingMessageClassifier classifier;
    private final CookingSituation.Reader situations;
    private volatile Map<Fact, List<float[]>> factVectors = Map.of();
    private final AtomicBoolean warming = new AtomicBoolean(false);
    private volatile long lastWarmupAttemptMillis = 0;

    @Autowired
    public CookingInfoService(
            @Value("${salus.cooking-info.enabled:false}") boolean enabled,
            ObjectMapper objectMapper,
            OllamaEmbeddingClient embeddingClient,
            CookingFactSelector selector,
            CookingMessageClassifier classifier,
            CookingSituation.Reader situations) {
        this(enabled, enabled ? loadCorpus(objectMapper) : null, embeddingClient, selector, classifier, situations);
    }

    CookingInfoService(boolean enabled, CookingFactCorpus corpus, OllamaEmbeddingClient embeddingClient,
            CookingFactSelector selector, CookingMessageClassifier classifier, CookingSituation.Reader situations) {
        this.enabled = enabled;
        this.corpus = corpus;
        this.embeddingClient = embeddingClient;
        this.selector = selector;
        this.classifier = classifier;
        this.situations = situations;
    }

    // 켜져 있는데 자료를 못 읽으면 서버 시작을 멈춥니다. 자료 파일은 jar 안에 있으므로 이 실패는 배포 결함입니다.
    private static CookingFactCorpus loadCorpus(ObjectMapper objectMapper) {
        try (InputStream in = new ClassPathResource(CORPUS_RESOURCE).getInputStream()) {
            return CookingFactCorpus.load(in, objectMapper);
        } catch (IOException error) {
            throw new UncheckedIOException("cooking fact corpus could not be loaded", error);
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void warmUpOnStartup() {
        if (enabled) {
            warmUpAsync();
        }
    }

    private void warmUpAsync() {
        long now = System.currentTimeMillis();
        if (!factVectors.isEmpty() || now - lastWarmupAttemptMillis < WARMUP_RETRY_MILLIS
                || !warming.compareAndSet(false, true)) {
            return;
        }
        lastWarmupAttemptMillis = now;
        CompletableFuture.runAsync(() -> {
            try {
                warmUp();
            } finally {
                warming.set(false);
            }
        });
    }

    /** 문장마다 주제 이름만의 벡터와 전체 글의 벡터를 둡니다. 짧은 질문은 주제 이름과, 긴 질문은 전체 글과 더 가깝습니다. */
    void warmUp() {
        List<String> texts = new ArrayList<>();
        for (Fact fact : corpus.facts()) {
            texts.add(fact.topic());
            texts.add(fact.searchText());
        }
        List<float[]> vectors = new ArrayList<>();
        for (int start = 0; start < texts.size(); start += EMBED_BATCH) {
            Optional<List<float[]>> embedded = embeddingClient.embed(
                    texts.subList(start, Math.min(start + EMBED_BATCH, texts.size())), WARMUP_EMBED_TIMEOUT);
            if (embedded.isEmpty()) {
                log.warn("[CookingInfo] fact embedding warm-up stopped at {}/{}", start, texts.size());
                return;
            }
            vectors.addAll(embedded.get());
        }
        Map<Fact, List<float[]>> result = new IdentityHashMap<>();
        for (int i = 0; i < corpus.facts().size(); i++) {
            result.put(corpus.facts().get(i), List.of(vectors.get(2 * i), vectors.get(2 * i + 1)));
        }
        factVectors = result;
        log.info("[CookingInfo] fact embeddings ready: {}", corpus.facts().size());
    }

    /**
     * 먹고 나서 아프다는 말이면 병원 안내를 돌려줍니다. 레시피·추천·섭취 여부 판단보다 먼저 불러야 합니다.
     * "추천해준 국 먹고 설사해", "레시피대로 먹었는데 배가 아파"를 다른 경로가 먼저 가져가면 안내가 빠집니다.
     * 임베딩은 쓰지 않습니다. 모델이 멈춰 있으면 낱말 규칙만으로 판단합니다.
     */
    public Optional<Answer> illnessHelp(String userMessage) {
        String message = singleLine(userMessage);
        if (!enabled || !CookingQuestion.mentionsEating(message)) {
            return Optional.empty();
        }
        return CookingQuestion.illAfterEating(message) || classifier.classify(message).filter(Kind.ILL::equals).isPresent()
                ? Optional.of(medicalHelp(message)) : Optional.empty();
    }

    private Answer medicalHelp(String message) {
        // 그 식품을 말하는 문장(독버섯·독초)이 일반 문장보다, 그중에서는 질문과 글자가 더 겹치는 문장이 먼저 옵니다.
        List<Fact> facts = corpus.facts().stream()
                .filter(fact -> fact.appliesTo(message) && CookingQuestion.advisesMedicalHelp(fact.text()))
                .sorted(Comparator.comparing((Fact fact) -> fact.only() == null)
                        .thenComparing(Comparator.comparingDouble((Fact fact) -> sharedLetters(message, fact)).reversed()))
                .limit(2).toList();
        return compose(CookingQuestion.EMERGENCY_NOTICE + "\n\n공공기관 자료에 이렇게 나와 있어요.", facts, "");
    }

    /** 요리 상식 질문이면 답을 만듭니다. 이 기능이 다룰 질문이 아니면 빈 값이고, 기존 일반 대화가 답합니다. */
    public Optional<Answer> answer(String userMessage) {
        String message = singleLine(userMessage);
        // 앞에서 말한 것을 가리키는 질문은 이 문장만으로 자료를 찾을 수 없어 기존 대화에 맡깁니다.
        if (!enabled || message == null || message.isEmpty() || CookingQuestion.refersToEarlierMessage(message)) {
            return Optional.empty();
        }
        Optional<Kind> classified = classifier.classify(message);
        Kind kind = classified.orElseGet(() -> CookingQuestion.kindByWords(message));
        if (kind == Kind.ILL) {
            return Optional.of(medicalHelp(message));
        }
        boolean mustNotGuess = kind == Kind.FOOD_SAFETY;
        if (classified.isEmpty()) {
            // 문장을 고르는 모델도 같은 모델이라, 멈춰 있으면 또 기다리지 않습니다.
            return mustNotGuess ? Optional.of(new Answer(UNAVAILABLE_REPLY, null)) : Optional.empty();
        }
        if (!mustNotGuess && CookingQuestion.asksForDish(message)) {
            return Optional.empty();
        }
        Ranked ranked = rank(message);
        boolean related = CookingQuestion.isCandidate(message) && ranked.bestSimilarity() >= RELATED_SIMILARITY;
        if (!mustNotGuess && !related && !CookingQuestion.mentionsEating(message)) {
            return Optional.empty();
        }
        Optional<CookingSituation> situation = ranked.facts().isEmpty() ? Optional.empty() : situations.read(message);
        // 종류를 놓쳤어도 상온에 두었거나 상하거나 덜 익은 식품을 먹는다는 말이면 일반 대화가 지어내지 않게 합니다
        // ("어제 만든 잡채 식탁 위에 그냥 뒀는데 볶아서 먹을까").
        mustNotGuess |= situation.filter(read -> read.state() != CookingSituation.State.METHOD).isPresent();
        if (!mustNotGuess && !related) {
            return Optional.empty();
        }
        Optional<List<Fact>> evidence = evidence(message, ranked.facts(), situation);
        if (evidence.isPresent() && !evidence.get().isEmpty()) {
            return Optional.of(compose(mustNotGuess ? RELATED_LEAD : "공공기관 자료에 이렇게 나와 있어요.",
                    evidence.get(), mustNotGuess ? DO_NOT_JUDGE_NOTICE : ""));
        }
        if (!mustNotGuess) {
            return Optional.empty();
        }
        return Optional.of(new Answer(evidence.isPresent() ? NO_EVIDENCE_REPLY : UNAVAILABLE_REPLY, null));
    }

    /**
     * "상온에 둔 치킨 먹어도 돼?"처럼 섭취 여부를 묻는 질문에 덧붙일 자료입니다. 먹어도 되는지 판단은 하지 않으며,
     * 근거 문장이 없으면 빈 값입니다(기존 답변만 나갑니다).
     */
    public Optional<Answer> reference(String userMessage) {
        String message = singleLine(userMessage);
        if (!enabled || message == null || CookingQuestion.refersToEarlierMessage(message)) {
            return Optional.empty();
        }
        // "속이 빨간데 먹어도 될까"처럼 낱말 규칙에 없는 말도 모델이 알아보면 자료를 덧붙입니다.
        if (!CookingQuestion.asksHandling(message)
                && classifier.classify(message).filter(Kind.FOOD_SAFETY::equals).isEmpty()) {
            return Optional.empty();
        }
        List<Fact> ranked = rank(message).facts();
        return evidence(message, ranked, ranked.isEmpty() ? Optional.empty() : situations.read(message))
                .filter(facts -> !facts.isEmpty())
                .map(facts -> compose(RELATED_LEAD, facts, DO_NOT_JUDGE_NOTICE));
    }

    // "버섯 먹고\n호흡곤란이 와요"처럼 여러 줄로 쓴 말도 한 문장으로 봅니다.
    private static String singleLine(String message) {
        return message == null ? null : message.strip().replaceAll("[\\s\\h]+", " ");
    }

    /** 질문의 상황에 맞는 문장만 모델에 보입니다. 상황을 읽지 못하면 거르지 않고 쓰는 대신 '쓸 수 없음'으로 봅니다. */
    private Optional<List<Fact>> evidence(String message, List<Fact> ranked, Optional<CookingSituation> read) {
        if (ranked.isEmpty()) {
            return Optional.of(List.of());
        }
        return read.flatMap(situation -> {
            // 모델은 "남은 찌개 보관 어떻게 해"를 '오래됨', "생닭 어디에 둬"를 '날것'으로 읽기도 합니다. 보관 방법을 물은 말이면
            // 방법으로 봅니다. 식품에 이상이 보인다는 말(ABNORMAL)과 덜 익었다는 말은 그대로 둡니다.
            boolean storing = CookingQuestion.asksHowToStore(message)
                    && situation.state() != CookingSituation.State.ABNORMAL
                    && situation.state() != CookingSituation.State.UNDERCOOKED;
            CookingSituation asked = storing
                    ? new CookingSituation(CookingSituation.State.METHOD, situation.cookedDish()) : situation;
            List<Fact> candidates = ranked.stream().filter(fact -> fact.fits(asked)).limit(CANDIDATES).toList();
            return candidates.isEmpty() ? Optional.of(List.of()) : selector.select(message, candidates);
        });
    }

    /** 질문의 식품과 묻는 일에 맞는 문장을 질문과 비슷한 순서로 늘어놓습니다. */
    private Ranked rank(String message) {
        float[] question = questionVector(message);
        List<Scored> scored = corpus.facts().stream()
                .filter(fact -> fact.appliesTo(message) && CookingQuestion.matchesAspect(message, fact.searchText()))
                .map(fact -> new Scored(fact, question == null ? sharedLetters(message, fact) : similarity(question, fact)))
                .sorted(Comparator.comparingDouble(Scored::score).reversed()).toList();
        // 글자 겹침 점수는 임베딩 점수와 견줄 수 없으므로, 임베딩이 없을 때는 틀리면 해가 되는 질문만 다룹니다.
        return new Ranked(scored.stream().map(Scored::fact).toList(),
                question == null || scored.isEmpty() ? 0 : scored.get(0).score());
    }

    private float[] questionVector(String message) {
        if (factVectors.isEmpty()) {
            warmUpAsync();
            return null;
        }
        return embeddingClient.embed(List.of(message), QUESTION_EMBED_TIMEOUT)
                .map(vectors -> vectors.get(0))
                .orElse(null);
    }

    private double similarity(float[] question, Fact fact) {
        return factVectors.get(fact).stream()
                .mapToDouble(vector -> OllamaEmbeddingClient.cosine(question, vector))
                .max().orElse(0);
    }

    // 두 글자씩 겹치는 수. 주제 이름에 겹치면 두 배로 봅니다.
    private static double sharedLetters(String message, Fact fact) {
        Set<String> asked = letterPairs(message);
        return 2 * asked.stream().filter(letterPairs(fact.topic())::contains).count()
                + asked.stream().filter(letterPairs(fact.text())::contains).count();
    }

    private static Set<String> letterPairs(String text) {
        Set<String> pairs = new HashSet<>();
        for (String word : text.split("[^가-힣0-9]+")) {
            for (int i = 0; i + 2 <= word.length(); i++) {
                pairs.add(word.substring(i, i + 2));
            }
        }
        return pairs;
    }

    private Answer compose(String lead, List<Fact> facts, String notice) {
        StringBuilder reply = new StringBuilder(lead).append('\n');
        for (Fact fact : facts) {
            reply.append("\n- ").append(fact.text())
                    .append(" (").append(fact.source().publisher()).append(", ").append(fact.source().year()).append("년)");
        }
        List<Source> sources = facts.stream().map(Fact::source).distinct().toList();
        if (!notice.isEmpty()) {
            reply.append("\n\n").append(notice);
        }
        reply.append("\n\n출처: ")
                .append(String.join(", ", sources.stream()
                        .map(source -> source.publisher() + " 「" + source.title() + "」").toList()))
                .append(" 일부 발췌 (").append(corpus.license()).append(")");
        sources.forEach(source -> reply.append('\n').append(source.url()));
        List<ChatDto.IngredientInfoItem> items = sources.stream()
                .map(source -> new ChatDto.IngredientInfoItem(null, source.title(), source.url(), "PUBLIC_DATA",
                        source.publisher()))
                .toList();
        return new Answer(reply.toString(), new ChatDto.IngredientInfo(items, corpus.license()));
    }
}
