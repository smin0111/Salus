package com.salus.healthytable.service.cooking;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.salus.healthytable.service.cooking.CookingFactCorpus.Fact;
import com.salus.healthytable.service.cooking.CookingMessageClassifier.Kind;
import com.salus.healthytable.service.cooking.CookingSituation.State;
import com.salus.healthytable.service.ingredient.OllamaEmbeddingClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 임베딩은 꺼진 것으로 두고(글자 겹침으로 찾음) 모델은 가짜로 바꿔 규칙만 확인합니다. */
class CookingInfoServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static CookingFactCorpus corpus;

    private final OllamaEmbeddingClient embeddings = mock(OllamaEmbeddingClient.class);
    private final List<Fact> offered = new ArrayList<>();

    @BeforeEach
    void loadCorpus() throws IOException {
        when(embeddings.embed(any(), any())).thenReturn(Optional.empty());
        if (corpus == null) {
            try (InputStream in = new ClassPathResource(CookingInfoService.CORPUS_RESOURCE).getInputStream()) {
                corpus = CookingFactCorpus.load(in, MAPPER);
            }
        }
    }

    private CookingInfoService service(CookingFactSelector selector) {
        return service(selector, message -> Optional.of(
                CookingQuestion.asksHandling(message) ? Kind.FOOD_SAFETY : Kind.OTHER));
    }

    private CookingInfoService service(CookingFactSelector selector, CookingMessageClassifier classifier) {
        return service(selector, classifier, question -> Optional.of(new CookingSituation(State.METHOD, question.matches(".*(치킨|족발|찌개|음식|미역국|김밥).*"))));
    }

    private CookingInfoService service(CookingFactSelector selector, CookingMessageClassifier classifier,
            CookingSituation.Reader situations) {
        return new CookingInfoService(true, corpus, embeddings, selector, classifier, situations);
    }

    private CookingInfoService inSituation(State state, boolean cookedDish) {
        return service((question, candidates) -> {
            offered.addAll(candidates);
            return Optional.of(candidates.stream().limit(1).toList());
        }, message -> Optional.of(Kind.FOOD_SAFETY), question -> Optional.of(new CookingSituation(state, cookedDish)));
    }

    // 식품은 같아도 상황이 다른 문장은 모델에게 보이지도 않습니다.
    @Test
    void sentencesForAnotherSituationAreNotOffered() {
        assertThat(inSituation(State.ABNORMAL, false).answer("감자에 초록색 부분 있는데 깎아내면 돼?"))
                .hasValue(new CookingInfoService.Answer(CookingInfoService.NO_EVIDENCE_REPLY, null));
        assertThat(inSituation(State.RAW, false).answer("연어 생으로 먹으려는데 마트꺼 그냥 썰면 되나"))
                .hasValue(new CookingInfoService.Answer(CookingInfoService.NO_EVIDENCE_REPLY, null));
        assertThat(inSituation(State.OLD, false).reference("두부 유통기한 이틀 지났는데 먹어도 돼?")).isEmpty();
        assertThat(offered).isEmpty();
    }

    @Test
    void riskySituationIsHeldEvenWhenKindWasMissed() {
        CookingFactSelector nothing = (question, candidates) -> Optional.of(List.of());
        when(embeddings.embed(any(), any())).thenAnswer(invocation -> Optional.of(
                invocation.<List<String>>getArgument(0).stream().map(text -> new float[] {1, 0}).toList()));
        String question = "아침에 싸준 도시락 애가 저녁에 먹겠대 괜찮겠지?";
        CookingInfoService leftOut = service(nothing, message -> Optional.of(Kind.OTHER),
                message -> Optional.of(new CookingSituation(State.LEFT_OUT, true)));
        leftOut.warmUp();
        assertThat(leftOut.answer(question))
                .hasValue(new CookingInfoService.Answer(CookingInfoService.NO_EVIDENCE_REPLY, null));
        // 묻는 말투가 아니어도 같습니다. 요리를 골라 달라는 말은 막지 않습니다.
        assertThat(leftOut.answer("어제 만든 잡채 식탁 위에 그냥 뒀는데 볶아서 먹을까")).isPresent();
        assertThat(leftOut.answer("어제 남은 치킨으로 뭐 해먹지")).isEmpty();
        CookingInfoService method = service(nothing, message -> Optional.of(Kind.OTHER));
        method.warmUp();
        assertThat(method.answer(question)).isEmpty();
    }

    @Test
    void cookedDishSentencesNeedCookedDish() {
        inSituation(State.LEFT_OUT, false).answer("두부 상온에 하루 둔거 부쳐도 돼?");
        assertThat(offered).noneMatch(fact -> Boolean.TRUE.equals(fact.cooked()));
        offered.clear();
        inSituation(State.LEFT_OUT, true).answer("카레 상온에 하루 둔거 다시 끓이면 돼?");
        assertThat(offered).anyMatch(fact -> fact.topic().contains("상온에 둘 수 있는 시간"));
        offered.clear();
        inSituation(State.METHOD, true).answer("남은 갈비찜 냉장고에 넣어도 돼? 어떻게 보관해?");
        assertThat(offered).isNotEmpty().noneMatch(fact -> Boolean.FALSE.equals(fact.cooked()));
    }

    @Test
    void howToStoreIsMethodUnlessFoodLooksBad() {
        inSituation(State.RAW, false).answer("생닭 사왔는데 냉장고 어디에 둬");
        assertThat(offered).anyMatch(fact -> fact.topic().equals("생닭 보관"));
        offered.clear();
        inSituation(State.ABNORMAL, false).answer("싹 난 감자 어디에 보관해?");
        assertThat(offered).noneMatch(fact -> fact.topic().equals("감자 보관"));
    }

    @Test
    void unreadableSituationIsUnavailableNotUnfiltered() {
        assertThat(service(picking("보관"), message -> Optional.of(Kind.FOOD_SAFETY), question -> Optional.empty())
                .answer("감자에 싹 났는데 도려내면 되지?"))
                .hasValue(new CookingInfoService.Answer(CookingInfoService.UNAVAILABLE_REPLY, null));
        assertThat(offered).isEmpty();
    }

    /** 주제 이름에 이 말이 든 문장을 고르는 가짜 모델 */
    private CookingFactSelector picking(String topicPart) {
        return (question, candidates) -> {
            offered.addAll(candidates);
            return Optional.of(candidates.stream().filter(fact -> fact.topic().contains(topicPart)).limit(1).toList());
        };
    }

    @Test
    void quotesSourceSentenceVerbatimWithPublisherAndYear() {
        Optional<CookingInfoService.Answer> answer = service(picking("생닭 보관")).answer("생닭은 냉장고 어디에 보관해?");

        assertThat(answer).hasValueSatisfying(value -> {
            assertThat(value.reply()).contains("생닭을 냉장고에 보관할 때에는 밀폐용기를 사용해 맨 아래 칸에 보관해야 한다. (식품의약품안전처, 2017년)")
                    .contains("\n\n출처: 식품의약품안전처 「생닭 조리·보관 시 캠필로박터균 조심하세요!」 일부 발췌 (공공누리 제1유형(출처표시))\nhttps://");
            assertThat(value.info().getItems()).singleElement().satisfies(item -> {
                assertThat(item.getPublisher()).isEqualTo("식품의약품안전처");
                assertThat(item.getBasis()).isEqualTo("PUBLIC_DATA");
            });
        });
        assertThat(offered).hasSize(8);
    }

    @Test
    void holdsBackWhenNoSentenceAnswersSafetyQuestion() {
        assertThat(service((question, candidates) -> Optional.of(List.of())).answer("남은 두부는 어떻게 보관해?"))
                .hasValueSatisfying(value -> {
                    assertThat(value.reply()).startsWith("확실하지 않아요.");
                    assertThat(value.info()).isNull();
                });
    }

    @Test
    void doesNotPretendToHaveSearchedWhenModelIsUnavailable() {
        assertThat(service((question, candidates) -> Optional.empty()).answer("남은 두부는 어떻게 보관해?"))
                .hasValueSatisfying(value -> assertThat(value.reply()).startsWith("지금은 자료를 확인하지 못했어요."));
    }

    // 식품만 같은 '보관' 문장은 농약 질문의 후보로 모델에 보여 주지도 않습니다.
    @Test
    void offersOnlySentencesAboutTheAskedAction() {
        service(picking("없는 주제")).answer("양배추 농약은 어떻게 없애?");
        assertThat(offered).isNotEmpty()
                .allSatisfy(fact -> assertThat(fact.searchText()).containsPattern("씻|세척|농약|헹|소독"));
        offered.clear();
        service(picking("없는 주제")).answer("냉장고 적정 온도 알려줘");
        assertThat(offered).isNotEmpty()
                .allSatisfy(fact -> assertThat(fact.text()).containsPattern("\\d\\s*(?:도|℃)"));
    }

    // 다른 낱말 속의 글자를 식품으로 읽지 않습니다: 감자의 '감', 밤새·밤에의 '밤', 양배추의 '배', 돼지고기의 '고기'(소고기 문장).
    @Test
    void matchesFoodNameAsAWord() {
        assertThat(topicsFor("감자 보관은 어떻게 해?")).contains("감자 보관").doesNotContain("사과·배·감을 냉장고에 함께 보관");
        assertThat(topicsFor("단감 보관은 어떻게 해?")).contains("사과·배·감을 냉장고에 함께 보관");
        assertThat(topicsFor("밤새 둔 치킨 보관은 어떻게 해?")).doesNotContain("밤·호두 등 견과류 보관");
        assertThat(topicsFor("어제 밤에 둔 치킨 보관은 어떻게 해?")).doesNotContain("밤·호두 등 견과류 보관");
        assertThat(topicsFor("양배추 보관은 어떻게 해?")).doesNotContain("사과·배·포도·단감 보관 온도", "배추·상추·시금치 보관");
        assertThat(topicsFor("배추 보관은 어떻게 해?")).contains("배추·상추·시금치 보관");
        assertThat(topicsFor("돼지감자 보관법 알려줘")).noneMatch(topic -> topic.contains("감자"));
        assertThat(topicsFor("건포도 보관은 어떻게 해?")).noneMatch(topic -> topic.contains("포도"));
        // 원재료 문장은 가공식품·다른 요리에 쓰지 않습니다.
        assertThat(topicsFor("감자칩 보관은 어떻게 해?")).noneMatch(topic -> topic.contains("감자"));
        assertThat(topicsFor("사과주스 보관은 어떻게 해?")).noneMatch(topic -> topic.contains("사과"));
        assertThat(topicsFor("딸기잼은 몇 도에 보관해?")).noneMatch(topic -> topic.contains("딸기"));
        assertThat(topicsFor("감자보관법 알려줘")).contains("감자 보관");
        assertThat(topicsFor("햇감자에서 싹이 나면 어떻게 해?")).contains("감자 보관");
        // 산란일로부터 30일까지 신선하다는 문장은 깨진 달걀 질문에 쓰지 않습니다.
        assertThat(topicsFor("계란 껍질 금 간 채로 냉장고에 일주일 있었는데 써도 돼?")).doesNotContain("산란일자가 지난 달걀");
        assertThat(topicsFor("계란 산란일자 2주 지났는데 괜찮을까?")).contains("산란일자가 지난 달걀");
        assertThat(topicsFor("송편소에 넣는 콩은 어떻게 준비해?")).contains("고사리·토란 삶기, 송편소 콩 준비");
        assertThat(topicsFor("배는 어떻게 보관해?")).contains("사과·배·포도·단감 보관 온도");
        assertThat(topicsFor("돼지고기 보관은 어떻게 해?")).doesNotContain("소고기 냉장 보관", "생닭 보관");
        assertThat(topicsFor("생닭 보관은 어떻게 해?")).contains("생닭 보관").doesNotContain("소고기 냉장 보관");
    }

    private static List<String> topicsFor(String question) {
        return corpus.facts().stream().filter(fact -> fact.appliesTo(question)).map(Fact::topic).toList();
    }

    // 나물을 데쳐 먹으라는 문장이 복어 질문에 붙으면 끓이면 먹어도 된다는 뜻이 됩니다(2026-12-27 측정에서 실제로 붙음).
    @Test
    void doesNotApplySentenceAboutOneFoodToAnotherFood() {
        assertThat(service((question, candidates) -> {
            offered.addAll(candidates);
            return Optional.of(candidates.stream().limit(2).toList());
        }).answer("복어 독은 끓이면 없어져?"))
                .hasValueSatisfying(value -> assertThat(value.reply()).startsWith("확실하지 않아요."));
        assertThat(offered).noneMatch(fact -> fact.text().contains("버섯") || fact.text().contains("원추리"));
    }

    @Test
    void holdsBackWithoutCallingModelWhenNoSentenceIsAboutTheAskedAction() {
        assertThat(service((question, candidates) -> {
            throw new AssertionError("모델을 부르면 안 됩니다");
        }).answer("냉동 감자튀김은 튀기기 전에 해동해야 해?"))
                .hasValueSatisfying(value -> assertThat(value.reply()).startsWith("확실하지 않아요."));
    }

    private static final CookingFactSelector SELECTOR_MUST_NOT_RUN = (question, candidates) -> {
        throw new AssertionError("모델을 부르면 안 됩니다");
    };

    // 모델과 임베딩이 모두 멈춰 있어도, 물음표나 보관·식중독 같은 말이 없어도 병원 안내는 나갑니다.
    @Test
    void showsMedicalHelpForSymptomsAfterEatingWithoutAnyModel() {
        CookingInfoService allDown = service(SELECTOR_MUST_NOT_RUN, message -> Optional.empty());
        for (String message : List.of("치킨 먹고 설사하는데 어떻게 해야 해?", "어제 회 먹었는데 계속 토해", "뭐 잘못 먹었는지 배가 아파",
                "조개 먹고\n호흡곤란이 와요", "새우 먹고 입술이 부었어", "상온에 밤새 둔 치킨 먹고 설사하는데 어떻게 해야 해?",
                "버섯 따온거 먹고 배가 아픈데 어떡해요", "육회 먹고 설사하는데 " + "너무 걱정돼요 ".repeat(40))) {
            assertThat(allDown.illnessHelp(message)).as(message).hasValueSatisfying(value ->
                    assertThat(value.reply()).contains("119에 연락하세요").contains("병원을 방문해"));
        }
        for (String message : List.of("약 먹고 어지러워", "배 아플 때 먹으면 좋은 음식 있어?", "머리 아파서 쉬었는데 저녁 뭐 먹지?",
                "먹고 남은 국에 물을 부어도 맛있어?", "먹기 좋게 배추 숨이 죽을 때까지 볶았어")) {
            assertThat(allDown.illnessHelp(message)).as(message).isEmpty();
        }
    }

    @Test
    void wildMushroomIllnessShowsMushroomEmergencySentenceFirst() {
        assertThat(service(SELECTOR_MUST_NOT_RUN).illnessHelp("산에서 딴 버섯을 먹고 배가 아프면 어떻게 해?"))
                .hasValueSatisfying(value -> assertThat(value.reply().lines().filter(line -> line.startsWith("- "))
                        .findFirst().orElseThrow()).contains("응급의료기관"));
    }

    // 증상 낱말 목록에 없는 말은 모델이 알아봅니다. 먹었다는 말이 없으면 모델을 부르지 않습니다.
    @Test
    void modelRecognizesIllnessThatWordListMisses() {
        CookingMessageClassifier ill = message -> Optional.of(Kind.ILL);
        assertThat(service(SELECTOR_MUST_NOT_RUN, ill).illnessHelp("복어 먹고 손끝에 감각이 없어요"))
                .hasValueSatisfying(value -> assertThat(value.reply()).contains("119에 연락하세요"));
        assertThat(service(SELECTOR_MUST_NOT_RUN, ill).answer("아무래도 식중독인 것 같아"))
                .hasValueSatisfying(value -> assertThat(value.reply()).contains("119에 연락하세요"));
        assertThat(service(SELECTOR_MUST_NOT_RUN, message -> {
            throw new AssertionError("모델을 부르면 안 됩니다");
        }).illnessHelp("김치찌개 레시피 알려줘")).isEmpty();
    }

    // 낱말 목록에 없는 위험 질문도 보류하고, 목록의 낱말이 있어도 식품 안전 질문이 아니면 막지 않습니다.
    @Test
    void messageKindFromModelOverridesWordList() {
        CookingFactSelector nothing = (question, candidates) -> Optional.of(List.of());
        assertThat(service(nothing, message -> Optional.of(Kind.FOOD_SAFETY)).answer("통조림 캔이 빵빵하게 부풀었는데 열어서 끓이면 되나"))
                .hasValueSatisfying(value -> assertThat(value.reply()).startsWith("확실하지 않아요."));
        assertThat(service(nothing, message -> Optional.of(Kind.OTHER)).answer("요즘 씻기도 귀찮고 다 싫은데 왜 이럴까?")).isEmpty();
    }

    // 분류를 못 하면 낱말 규칙으로 돌아가 위험한 질문을 일반 대화로 넘기지 않습니다.
    @Test
    void fallsBackToWordListWhenKindIsUnavailable() {
        CookingInfoService allDown = service(SELECTOR_MUST_NOT_RUN, message -> Optional.empty());
        assertThat(allDown.answer("남은 두부는 어떻게 보관해?"))
                .hasValueSatisfying(value -> assertThat(value.reply()).startsWith("지금은 자료를 확인하지 못했어요."));
        assertThat(allDown.answer("단백질 많은 음식이 뭐야?")).isEmpty();
    }

    // "2시간 이상 방치된 음식은 반드시 재가열한 후 섭취"는 밤새 둔 음식 질문에 '데워 먹으라'는 답이 됩니다.
    @Test
    void reheatingSentencesAreOnlyAboutRefrigeratedFood() {
        assertThat(corpus.facts()).noneMatch(fact -> fact.text().contains("방치된 음식은"));
        assertThat(corpus.facts()).filteredOn(fact -> fact.appliesTo("어제 저녁부터 식탁에 둔 볶음밥 전자레인지 돌리면 되지?")
                        && fact.text().contains("재가열"))
                .isNotEmpty().allSatisfy(fact -> assertThat(fact.text()).contains("냉장고에 보관한 음식은"));
    }

    @Test
    void leavesQuestionToConversationWhenNothingIsSimilarAndNoRiskWordIsUsed() {
        CookingFactSelector mustNotRun = (question, candidates) -> {
            throw new AssertionError("모델을 부르면 안 됩니다");
        };
        assertThat(service(mustNotRun).answer("단백질 많은 음식이 뭐야?")).isEmpty();
        assertThat(service(mustNotRun).answer("냉장고에 감자 있는데 뭐 해 먹지?")).isEmpty();
        assertThat(service(mustNotRun).answer(null)).isEmpty();
    }

    @Test
    void safetyAnswerDoesNotClaimTheSentenceFitsTheSituation() {
        assertThat(service((question, candidates) -> Optional.of(candidates.stream().limit(1).toList()))
                .answer("감자 초록색 부분 깎아내고 보관해도 돼?")).hasValueSatisfying(value -> assertThat(value.reply())
                        .startsWith("질문과 관련해 찾은 공공기관 자료예요. 질문하신 상황에 꼭 맞는 답이 아닐 수 있어요.")
                        .contains("이 내용만 보고 먹어도 된다고 판단하지 마세요."));
    }

    @Test
    void referenceUsesModelWhenWordRulesMissTheRisk() {
        CookingFactSelector heat = picking("속 온도");
        String question = "돼지고기 겉만 익고 속은 빨간데 먹어도 될까";
        assertThat(service(heat, message -> Optional.of(Kind.FOOD_SAFETY)).reference(question))
                .hasValueSatisfying(value -> assertThat(value.reply()).contains("75℃").contains("판단하지 마세요."));
        assertThat(service(heat, message -> Optional.of(Kind.OTHER)).reference(question)).isEmpty();
        assertThat(service(heat, message -> Optional.empty()).reference(question)).isEmpty();
    }

    @Test
    void referenceAddsNothingWithoutEvidence() {
        assertThat(service((question, candidates) -> Optional.of(List.of())).reference("상온에 둔 두부 먹어도 돼?")).isEmpty();
        assertThat(service((question, candidates) -> Optional.empty()).reference("상온에 둔 두부 먹어도 돼?")).isEmpty();
        assertThat(service(picking("치킨")).reference("상온에 밤새 둔 치킨 먹어도 돼?"))
                .hasValueSatisfying(value -> assertThat(value.reply()).contains("밤 사이 상온에 보관하지 않는 것이 좋다."));
    }

    // 임베딩이 켜져 있으면 비슷한 정도로 후보를 고르고, 정해진 말이 없는 질문도 충분히 비슷하면 모델에 묻습니다.
    @Test
    void usesEmbeddingSimilarityWhenAvailable() {
        when(embeddings.embed(any(), any())).thenAnswer(invocation -> Optional.of(
                invocation.<List<String>>getArgument(0).stream()
                        .map(text -> text.contains("연육") || text.contains("배를 넣어")
                                ? new float[] {1, 0} : new float[] {0, 1}).toList()));
        CookingInfoService service = service(picking("연육"));
        service.warmUp();

        assertThat(service.answer("고기 재울 때 왜 배를 넣어?"))
                .hasValueSatisfying(value -> assertThat(value.reply()).contains("연육효과"));
        assertThat(offered.get(0).topic()).contains("연육");
    }

    @Test
    void selectorRejectsNumbersOutsideTheList() {
        OllamaCookingFactSelector selector = new OllamaCookingFactSelector(WebClient.create(), MAPPER, "http://localhost:1",
                "qwen3:8b", 4096, 1);
        List<Fact> candidates = corpus.facts().subList(0, 3);

        assertThat(selector.parse("{\"numbers\":[2,2,1]}", candidates))
                .hasValue(List.of(candidates.get(1), candidates.get(0)));
        assertThat(selector.parse("{\"numbers\":[]}", candidates)).hasValue(List.of());
        assertThat(selector.parse("{\"numbers\":[4]}", candidates)).isEmpty();
        assertThat(selector.parse("{\"numbers\":[0]}", candidates)).isEmpty();
        assertThat(selector.parse("{\"numbers\":[\"1\"]}", candidates)).isEmpty();
        assertThat(selector.parse("{}", candidates)).isEmpty();
        assertThat(selector.parse("{\"numbers\":[999],\"numbers\":[1]}", candidates)).isEmpty();
        assertThat(selector.parse("{\"numbers\":[1]} {\"numbers\":[2]}", candidates)).isEmpty();
        assertThat(selector.parse("모르겠어요", candidates)).isEmpty();
        // 연결할 수 없으면 '근거 없음'이 아니라 '쓸 수 없음'
        assertThat(selector.select("생닭 보관", candidates)).isEmpty();
        assertThat(selector.classify("생닭 보관")).isEmpty();
        assertThat(selector.parseKind("{\"kind\":\"ILL\"}")).hasValue(Kind.ILL);
        assertThat(selector.parseKind("{\"kind\":\"SAFE\"}")).isEmpty();
        assertThat(selector.parseKind("{}")).isEmpty();
        assertThat(selector.read("생닭 보관")).isEmpty();
        assertThat(selector.parseSituation("{\"state\":\"RAW\",\"food\":\"INGREDIENT\"}"))
                .hasValue(new CookingSituation(State.RAW, false));
        assertThat(selector.parseSituation("{\"state\":\"RAW\"}")).isEmpty();
        assertThat(selector.parseSituation("{\"state\":\"FINE\",\"food\":\"NONE\"}")).isEmpty();
    }

    @Test
    void corpusWithUnknownSourceOrNoFactsFailsToLoad() {
        String source = "{\"id\":\"a\",\"publisher\":\"p\",\"title\":\"t\",\"year\":2020,\"url\":\"https://x\"}";
        assertThatThrownBy(() -> load("{\"license\":\"l\",\"sources\":[" + source + "],\"facts\":[]}"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> load("{\"license\":\"l\",\"sources\":[" + source
                + "],\"facts\":[{\"topic\":\"t\",\"text\":\"x\",\"source\":\"b\"}]}")).isInstanceOf(IOException.class);
        for (String states : List.of("", ",\"states\":[]", ",\"states\":[\"FINE\"]")) {
            assertThatThrownBy(() -> load("{\"license\":\"l\",\"sources\":[" + source
                    + "],\"facts\":[{\"topic\":\"t\",\"text\":\"x\",\"source\":\"a\"" + states + "}]}"))
                    .isInstanceOf(IOException.class).hasMessageContaining("state");
        }
    }

    private static CookingFactCorpus load(String json) throws IOException {
        return CookingFactCorpus.load(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)), MAPPER);
    }

    @Test
    void springCreatesBeanAndStaysOffByDefault() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean(ObjectMapper.class)
                .withBean(WebClient.class, WebClient::create)
                .withBean(OllamaEmbeddingClient.class)
                .withBean(OllamaCookingFactSelector.class)
                .withBean(CookingInfoService.class);
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(CookingInfoService.class).answer("생닭은 냉장고 어디에 보관해?")).isEmpty();
        });
        runner.withPropertyValues("salus.cooking-info.enabled=true").run(context -> assertThat(context).hasNotFailed());
    }
}
