package com.salus.healthytable.service;

import com.salus.healthytable.service.recipeagent.MedicationSafetyService;
import com.salus.healthytable.domain.Recipe;
import com.salus.healthytable.domain.ChatSession;
import com.salus.healthytable.domain.HealthProfile;
import com.salus.healthytable.domain.SearchCache;
import com.salus.healthytable.domain.ChatMessage;
import com.salus.healthytable.domain.User;
import com.salus.healthytable.domain.RecipeCardProvenance;
import com.salus.healthytable.dto.ChatDto;
import com.salus.healthytable.dto.MealLogDTO;
import com.salus.healthytable.dto.RecipeWorkSessionDTO;
import com.salus.healthytable.repository.ChatMessageRepository;
import com.salus.healthytable.repository.ChatSessionRepository;
import com.salus.healthytable.repository.GeneratedRecipeRepository;
import com.salus.healthytable.repository.HealthCheckupRepository;
import com.salus.healthytable.repository.HealthProfileRepository;
import com.salus.healthytable.repository.RecipeRepository;
import com.salus.healthytable.repository.SearchCacheRepository;
import com.salus.healthytable.repository.UserRepository;
import com.salus.healthytable.service.cooking.CookingInfoService;
import com.salus.healthytable.service.ingredient.IngredientInfoService;
import com.salus.healthytable.service.recipeagent.KnownWebDishLookup;
import com.salus.healthytable.service.recipeagent.RecipeAgentOrchestrator;
import com.salus.healthytable.service.allergen.AllergenDictionary;
import com.salus.healthytable.service.allergen.AllergenRegistry;
import com.salus.healthytable.service.allergen.ProfileResolutionShadowObserver;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link ChatService}의 안전 관련 동작 통합 테스트입니다(의존성은 Mock, 알레르겐 판정은 실제 사전 사용).
 * 알레르기 차단, 건강 정보 조회 실패 시 거부, 복구 횟수, 제외 재료, 근거 검색, 개인정보 로그를 확인합니다.
 */
class ChatServiceSafetyTest {
    // 실제 알레르겐 사전으로 Matcher를 만듭니다.
    private static com.salus.healthytable.service.allergen.AllergenMatcher allergenMatcher() {
        com.salus.healthytable.service.allergen.AllergenDictionary dictionary =
                new com.salus.healthytable.service.allergen.AllergenDictionary();
        dictionary.load();
        return new com.salus.healthytable.service.allergen.AllergenMatcher(dictionary);
    }


    private final LlmService llmService = mock(LlmService.class);
    private final HealthProfileRepository healthProfileRepository = mock(HealthProfileRepository.class);
    private final HealthCheckupRepository healthCheckupRepository = mock(HealthCheckupRepository.class);
    private final HealthCheckupAnalysisService healthCheckupAnalysisService = mock(HealthCheckupAnalysisService.class);
    private final ChatSessionRepository chatSessionRepository = mock(ChatSessionRepository.class);
    private final ChatMessageRepository chatMessageRepository = mock(ChatMessageRepository.class);
    private final RecipeWorkSessionService recipeWorkSessionService = mock(RecipeWorkSessionService.class);
    private final MealLogService mealLogService = mock(MealLogService.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final RecipeRepository recipeRepository = mock(RecipeRepository.class);
    private final SearchEngine searchEngine = mock(SearchEngine.class);
    private final MfdsRecipeSearchClient mfdsRecipeSearchClient = mock(MfdsRecipeSearchClient.class);
    private final ChatIntentClassifier chatIntentClassifier = mock(ChatIntentClassifier.class);
    private final RecipeNormalizer recipeNormalizer = mock(RecipeNormalizer.class);
    private final RecipeValidator recipeValidator = mock(RecipeValidator.class);
    private final SearchCacheRepository searchCacheRepository = mock(SearchCacheRepository.class);
    private final GeneratedRecipeRepository generatedRecipeRepository = mock(GeneratedRecipeRepository.class);
    private final RecipeGenerationClient recipeGenerationClient = mock(RecipeGenerationClient.class);
    private final RecipeDraftValidator recipeDraftValidator = new RecipeDraftValidator();
    private final RecipeDraftMapper recipeDraftMapper = new RecipeDraftMapper();
    private final RecipeReplyFormatter recipeReplyFormatter = new RecipeReplyFormatter(recipeDraftMapper);
    private final RecipeAgentOrchestrator recipeAgentOrchestrator = mock(RecipeAgentOrchestrator.class);
    private final ApprovedRecipeService approvedRecipeService = mock(ApprovedRecipeService.class);
    private final KnownWebDishLookup knownWebDishLookup = mock(KnownWebDishLookup.class);
    private final IngredientInfoService ingredientInfoService = mock(IngredientInfoService.class);
    private final CookingInfoService cookingInfoService = mock(CookingInfoService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-07-05T15:30:00Z"), ZoneId.of("Asia/Seoul"));

    private final RecipeResponseSanitizer recipeResponseSanitizer = new RecipeResponseSanitizer();
    private final ChatRequestParser chatRequestParser = new ChatRequestParser();
    private final RecipeReplyParser recipeReplyParser = new RecipeReplyParser(recipeResponseSanitizer);
    private final ChatSessionService chatSessionService = new ChatSessionService(
            chatSessionRepository, chatMessageRepository);
    private final MedicationSafetyService medicationSafetyService = mock(MedicationSafetyService.class);
    private final ChatSafetyContextService chatSafetyContextService = new ChatSafetyContextService(
            healthProfileRepository, healthCheckupRepository, healthCheckupAnalysisService, allergenMatcher(), allergenRegistry(),
            mock(ProfileResolutionShadowObserver.class), medicationSafetyService);

    private static AllergenRegistry allergenRegistry() {
        AllergenDictionary dictionary = new AllergenDictionary();
        dictionary.load();
        return new AllergenRegistry(dictionary);
    }
    private final GeneratedRecipeLifecycleService generatedRecipeLifecycleService =
            new GeneratedRecipeLifecycleService(generatedRecipeRepository, recipeRepository, clock);
    private final RecipeEvidenceService recipeEvidenceService = new RecipeEvidenceService(
            recipeRepository,
            searchCacheRepository,
            searchEngine,
            mfdsRecipeSearchClient,
            chatRequestParser,
            recipeResponseSanitizer,
            clock);
    private final RecipeGenerationCoordinator recipeGenerationCoordinator = new RecipeGenerationCoordinator(
            recipeGenerationClient,
            recipeDraftValidator,
            recipeDraftMapper,
            recipeReplyFormatter,
            recipeValidator,
            recipeWorkSessionService,
            chatSafetyContextService,
            recipeResponseSanitizer,
            generatedRecipeLifecycleService,
            chatRequestParser);
    private final com.fasterxml.jackson.databind.ObjectMapper cardMapper =
            new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
    // 카드 저장은 ChatReplyWriter(DB)를 흉내 내고, 직렬화·폴백 로직은 실제 ChatRecipeCardService로 돌립니다.
    private final ChatReplyWriter chatReplyWriter = mock(ChatReplyWriter.class);
    private final com.salus.healthytable.repository.ChatRecipeCardRepository storedCards =
            mock(com.salus.healthytable.repository.ChatRecipeCardRepository.class);
    private final ChatRecipeCardService chatRecipeCardService = new ChatRecipeCardService(
            chatReplyWriter,
            chatSessionService,
            storedCards,
            cardMapper,
            new io.micrometer.core.instrument.simple.SimpleMeterRegistry(),
            clock);

    private final ChatFollowUpService chatFollowUpService = new ChatFollowUpService(
            llmService,
            recipeWorkSessionService,
            mealLogService,
            userRepository,
            chatSessionService,
            recipeGenerationCoordinator,
            recipeResponseSanitizer,
            chatRequestParser,
            recipeReplyParser,
            chatSafetyContextService,
            approvedRecipeService,
            chatRecipeCardService,
            clock);

    private final RecipeContinuityService recipeContinuityService = mock(RecipeContinuityService.class, invocation -> Mono.empty());

    private final ChatService chatService = new ChatService(
            llmService,
            chatSafetyContextService,
            recipeResponseSanitizer,
            recipeEvidenceService,
            recipeGenerationCoordinator,
            chatFollowUpService,
            chatSessionService,
            chatIntentClassifier,
            recipeNormalizer,
            recipeAgentOrchestrator,
            approvedRecipeService,
            knownWebDishLookup,
            chatRecipeCardService,
            ingredientInfoService,
            cookingInfoService,
            recipeContinuityService);

    // 기본 설정: 식약처 공식 레시피 검색은 결과 없음으로 두어 웹 검색 경로를 타게 합니다.
    @BeforeEach
    void useWebSearchWhenOfficialRecipeIsUnavailable() {
        when(medicationSafetyService.assess(any(), any())).thenReturn(new MedicationSafetyService.Assessment(
                false, List.of("복용약과 음식의 상호작용을 조회하지 않았어요.")));
        when(chatReplyWriter.saveWithCard(any(), any(), any()))
                .thenAnswer(invocation -> new ChatReplyWriter.SavedReply(
                        1L, ((ChatReplyWriter.PreparedCard) invocation.getArgument(2)).publicId()));
        when(mfdsRecipeSearchClient.search(anyString())).thenReturn(Mono.just(new SearchEngine.SearchResponse(
                SearchEngine.SearchStatus.EMPTY,
                List.of(),
                "식품의약품안전처 레시피 DB")));
    }

    // Agent 세션이 있는 후속 요청은 의도 분류 결과와 상관없이 Recipe Agent로 보내야 합니다.
    @Test
    void structuredAgentSessionRoutesFollowUpToRecipeAgentRegardlessOfIntentClassification() {
        ChatSession session = new ChatSession();
        session.setId(41L);
        session.setUserId(1L);
        session.setTitle("참치김밥");
        RecipeWorkSessionDTO workSession = RecipeWorkSessionDTO.builder()
                .userId(1L)
                .chatSessionId(41L)
                .status("RECIPE_AGENT")
                .agentSession(Map.of("originalRecipe", Map.of("title", "참치김밥")))
                .build();

        when(chatSessionRepository.findByIdAndUserId(41L, 1L)).thenReturn(Optional.of(session));
        when(chatSessionRepository.save(any(ChatSession.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(chatMessageRepository.findTop12BySessionOrderByCreatedAtDescIdDesc(session)).thenReturn(List.of());
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.empty());
        when(healthCheckupRepository.findTopByUserIdOrderByCheckupDateDescIdDesc(1L)).thenReturn(Optional.empty());
        when(recipeWorkSessionService.find(1L, 41L)).thenReturn(Optional.of(workSession));
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(llmService.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just("legacy path"));
        when(recipeAgentOrchestrator.handle(eq(1L), eq(41L), any(ChatDto.Request.class),
                any(ChatSafetyContextService.SafetyContext.class)))
                .thenReturn(Mono.just(new ChatDto.Response(41L, "structured path", true, false)));
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);

        for (String message : List.of(
                "좀 더 자세히 설명해줘",
                "원래 레시피 보여줘",
                "왜 이 재료를 제외했어?",
                "양파는 빼줘",
                "다른 재료로 바꿔줘",
                "당뇨에 맞게 다시 바꿔줘",
                "냉장고에 있는 두부를 사용해줘")) {
            ChatDto.Request request = new ChatDto.Request();
            request.setSessionId(41L);
            request.setMessage(message);

            ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

            assertThat(response).isNotNull();
            assertThat(response.getReply()).isEqualTo("structured path");
        }

        verify(recipeAgentOrchestrator, times(7)).handle(eq(1L), eq(41L), any(ChatDto.Request.class),
                any(ChatSafetyContextService.SafetyContext.class));
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    @Test
    void initialAgentRequestReceivesGuestProfileAndConversationAllergies() {
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);
        ReflectionTestUtils.setField(chatService, "recipeAgentInitialRoutingEnabled", true);
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        when(recipeAgentOrchestrator.handle(any(), any(), any(), any()))
                .thenReturn(Mono.just(new ChatDto.Response("agent response")));

        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("두쫀쿠 레시피 알려줘");
        ChatDto.HealthProfileContext profile = new ChatDto.HealthProfileContext();
        profile.setAllergies(List.of("우유"));
        request.setHealthProfile(profile);
        request.setHistory(List.of(new ChatDto.Message("user", "땅콩 알레르기가 있어요")));

        assertThat(chatService.processChat(Optional.empty(), request).block()).isNotNull();

        ArgumentCaptor<ChatSafetyContextService.SafetyContext> context =
                ArgumentCaptor.forClass(ChatSafetyContextService.SafetyContext.class);
        verify(recipeAgentOrchestrator).handle(eq(null), eq(null), eq(request), context.capture());
        assertThat(context.getValue().allergies()).contains("우유", "땅콩");
        verify(recipeGenerationClient, never()).generate(any());
    }

    private static final String PREVIOUS_KIMCHI_STEW = """
            김치찌개 레시피입니다.

            [재료]
            - 김치 300g
            - 돼지고기 200g
            - 양파 1/2개
            - 대파 1대

            [조리 순서]
            1. 냄비에 돼지고기와 김치를 넣고 중불에서 5분 볶습니다.
            2. 물 500ml를 붓고 10분 끓입니다.
            3. 양파를 썰어 넣습니다.
            4. 대파를 넣고 2분 더 끓여 완성합니다.
            """;

    private ChatDto.Request editFollowUp(String message, List<String> allergies) {
        ChatSession chatSession = new ChatSession();
        chatSession.setId(10L);
        chatSession.setUserId(1L);
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(chatSessionRepository.findByIdAndUserId(10L, 1L)).thenReturn(Optional.of(chatSession));
        when(chatMessageRepository.findTop12BySessionOrderByCreatedAtDescIdDesc(chatSession)).thenReturn(List.of());
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.empty());
        when(healthCheckupRepository.findTopByUserIdOrderByCheckupDateDescIdDesc(1L)).thenReturn(Optional.empty());
        when(recipeWorkSessionService.find(1L, 10L)).thenReturn(Optional.of(RecipeWorkSessionDTO.builder()
                .userId(1L).chatSessionId(10L).lastRecommendation(PREVIOUS_KIMCHI_STEW).build()));
        ChatDto.Request request = new ChatDto.Request();
        request.setSessionId(10L);
        request.setMessage(message);
        request.setHealthProfile(new ChatDto.HealthProfileContext(allergies, List.of(), List.of(), List.of(), List.of()));
        return request;
    }

    // "양파 빼줘"는 LLM 없이 직전 레시피에서 양파만 빼서 카드로 답합니다(2026-10-09 실전 평가: 일반 대화로 가서 79초 후 카드 없음).
    @Test
    void removalFollowUpEditsPreviousRecipeWithoutLlm() throws Exception {
        ChatDto.Response response = chatService.processChat(Optional.of(1L), editFollowUp("양파 빼줘", List.of())).block();

        assertThat(response.getRecipe()).isNotNull();
        assertThat(String.join(" ", response.getRecipe().getIngredients())).contains("김치 300g").doesNotContain("양파");
        assertThat(String.join(" ", response.getRecipe().getSteps())).doesNotContain("양파").contains("대파를 넣고");
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
        verify(recipeGenerationClient, never()).generate(any());
        // 변형 카드임은 기록하지만 실제 수정 대상의 카드 ID 없이 부모를 추측하지 않습니다.
        assertCardPersisted(response, RecipeCardProvenance.VARIANT);
    }

    @Test
    void missingWorkSessionUsesTheStoredCardForIngredientAndServingChanges() {
        var request = editFollowUp("양파 빼고 3인분으로 바꿔줘", List.of());
        storedRecipeAfterRestart();

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response.getRecipe()).isNotNull();
        assertThat(response.getRecipe().getTitle()).isEqualTo("김치찌개");
        assertThat(response.getRecipe().getServings()).isEqualTo(3);
        assertThat(response.getRecipe().getIngredients()).contains("김치 450g").noneMatch(line -> line.contains("양파"));
        assertThat(response.getRecipe().getSources()).extracting(ChatDto.SourceLink::getTitle).containsExactly("원문");
        verify(recipeGenerationClient, never()).generate(any());
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    @Test
    void afterRestartCookingQuestionsStillCheckTheStoredCardAgainstRegisteredAllergies() {
        var request = editFollowUp("불세기는 어떻게해?", List.of());
        storedRecipeAfterRestart();
        var profile = new HealthProfile();
        profile.setUserId(1L);
        profile.setAllergies(List.of("돼지고기"));
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.of(profile));

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response.getRecipe()).isNull();
        assertThat(response.getReply()).contains("돼지고기", "추천할 수 없습니다").doesNotContain("중약불");
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    @Test
    void storedIngredientAmountAnswersInTheSameChatWithoutCallingTheModel() {
        var request = editFollowUp("고마워요. 양파는 얼마나 넣어요?", List.of());
        storedRecipeAfterRestart();

        var response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response.getReply()).isEqualTo("2인분 기준 양파 1개 넣어요.");
        assertThat(response.getSessionId()).isEqualTo(10L);
        assertThat(response.getRecipe()).isNull();
        verify(chatMessageRepository, times(2)).save(any());
        verifyNoInteractions(recipeContinuityService, llmService, searchEngine);
    }

    @Test
    void storedIngredientAmountStillChecksTheEntireCardForAllergies() {
        var request = editFollowUp("양파는 얼마나 넣어?", List.of());
        storedRecipeAfterRestart();
        var profile = new HealthProfile();
        profile.setUserId(1L);
        profile.setAllergies(List.of("돼지고기"));
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.of(profile));

        var response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response.getReply()).contains("돼지고기", "추천할 수 없습니다").doesNotContain("양파 1개");
        verifyNoInteractions(recipeContinuityService, llmService);
    }

    @Test
    void retryInSameSessionReloadsRestrictionsBeforeReusingStoredCard() {
        var request = editFollowUp("양파는 얼마나 넣어?", List.of());
        storedRecipeAfterRestart();
        var profile = new HealthProfile();
        profile.setUserId(1L);
        profile.setAllergies(List.of("돼지고기"));
        when(healthProfileRepository.findByUserId(1L))
                .thenThrow(new IllegalStateException("profile unreadable"))
                .thenReturn(Optional.of(profile))
                .thenReturn(Optional.empty());

        var blocked = chatService.processChat(Optional.of(1L), request).block();
        assertThat(blocked.getReply()).contains("건강 정보를 안전하게 확인하지 못해").doesNotContain("양파 1개");
        assertThat(blocked.getRecipe()).isNull();
        verifyNoInteractions(storedCards);

        var retry = chatService.processChat(Optional.of(1L), request).block();
        assertThat(retry.getReply()).contains("돼지고기", "추천할 수 없습니다").doesNotContain("양파 1개");
        assertThat(retry.getRecipe()).isNull();

        var restored = chatService.processChat(Optional.of(1L), request).block();
        assertThat(restored.getReply()).contains("양파 1개");
        verifyNoInteractions(llmService, recipeGenerationClient);
    }

    @Test
    void storedIngredientAmountDoesNotTreatUnavailableHealthContextAsSafe() {
        var request = editFollowUp("양파는 얼마나 넣어요?", List.of());
        storedRecipeAfterRestart();
        when(healthProfileRepository.findByUserId(1L)).thenThrow(new IllegalStateException("database unavailable"));

        var response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response.getReply()).contains("건강 정보를 안전하게 확인하지 못해").doesNotContain("양파 1개");
        verifyNoInteractions(storedCards, recipeContinuityService, llmService);
    }

    @Test
    void storedIngredientAmountRetainsMedicationWarnings() {
        var request = editFollowUp("양파는 얼마나 넣어요?", List.of());
        request.getHealthProfile().setMedications(List.of("시험약"));
        storedRecipeAfterRestart();
        when(medicationSafetyService.assess(any(), any())).thenReturn(new MedicationSafetyService.Assessment(
                true, List.of("이 레시피의 특정 재료와 함께 먹지 말라는 안내가 있어요.")));

        var response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response.getReply()).contains("복용약의 공식 정보").doesNotContain("양파 1개");
        verifyNoInteractions(recipeContinuityService, llmService);
    }

    @Test
    void compoundQuestionsAndUnclearQuantitiesStayWithChatRouting() {
        var stored = storedRecipeAfterRestart();
        var session = new ChatSession();
        session.setId(10L);
        assertThat(chatFollowUpService.buildStoredIngredientAmountAnswer(
                1L, session, "양파 한 개 더 넣어 먹었어. 양파는 얼마나 넣어요?", null)).isEmpty();
        assertThat(chatFollowUpService.buildStoredIngredientAmountAnswer(
                1L, session, "파는 얼마나 넣어요?", null)).isEmpty();
        stored.setCardJson(stored.getCardJson().replace("\"양파 1개\"", "\"양파 1개\",\"양파 2개\""));
        assertThat(chatFollowUpService.buildStoredIngredientAmountAnswer(
                1L, session, "양파는 얼마나 넣어요?", null)).isEmpty();
    }

    private com.salus.healthytable.domain.ChatRecipeCard storedRecipeAfterRestart() {
        when(recipeWorkSessionService.find(1L, 10L)).thenReturn(Optional.empty());
        var stored = new com.salus.healthytable.domain.ChatRecipeCard();
        stored.setCreatedAt(LocalDateTime.now(clock).minusMinutes(10));
        stored.setCardJson("""
                {"id":92,"title":"김치찌개","servings":2,"ingredients":["김치 300g","돼지고기 200g","양파 1개"],
                 "steps":["돼지고기와 김치를 중약불에서 볶아요.","양파를 썰어 넣어요.","물을 붓고 10분 끓여요."],
                 "sources":[{"title":"원문","url":"https://example.com/recipe"}]}
                """);
        when(storedCards.findFirstByChatSessionIdAndUserIdOrderByIdDesc(10L, 1L)).thenReturn(Optional.of(stored));
        return stored;
    }

    @ParameterizedTest
    @ValueSource(strings = {"양파 빼줘", "돼지고기 말고 참치 넣어줘", "양파 없는 다른 볶음밥 레시피로 바꿔줘"})
    void followUpPersistenceFailureDoesNotStartAnotherGeneration(String message) {
        ChatDto.Request request = editFollowUp(message, List.of());
        RuntimeException failure = new org.springframework.dao.DataAccessResourceFailureException("database unavailable");
        org.mockito.Mockito.doThrow(failure).when(chatReplyWriter).saveWithCard(any(), any(), any());

        assertThatThrownBy(() -> chatService.processChat(Optional.of(1L), request).block()).isSameAs(failure);

        verify(chatReplyWriter, times(1)).saveWithCard(any(), any(), any());
        verify(chatMessageRepository, times(1)).save(any());
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
        verify(recipeGenerationClient, never()).generate(any());
        verify(searchEngine, never()).search(anyString());
    }

    @Test
    void unknownCommitFailureDoesNotStartAnotherGeneration() {
        ChatDto.Request request = editFollowUp("양파 빼줘", List.of());
        RuntimeException failure = new IllegalStateException("commit failed");
        org.mockito.Mockito.doThrow(failure).when(chatReplyWriter).saveWithCard(any(), any(), any());

        assertThatThrownBy(() -> chatService.processChat(Optional.of(1L), request).block()).isSameAs(failure);
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
        verify(recipeGenerationClient, never()).generate(any());
        verify(chatMessageRepository, times(1)).save(any());
    }

    @Test
    void followUpCardConstraintFailureStillSavesMessageWithoutRegeneration() {
        ChatDto.Request request = editFollowUp("양파 빼줘", List.of());
        org.mockito.Mockito.doThrow(new CardInsertFailedException(
                new org.springframework.dao.DataIntegrityViolationException("duplicate card")))
                .when(chatReplyWriter).saveWithCard(any(), any(), any());

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response.getRecipe()).isNotNull();
        assertThat(response.getRecipe().getCardId()).isNull();
        ArgumentCaptor<com.salus.healthytable.domain.ChatMessage> messages =
                ArgumentCaptor.forClass(com.salus.healthytable.domain.ChatMessage.class);
        verify(chatMessageRepository, times(2)).save(messages.capture());
        assertThat(messages.getAllValues()).extracting(com.salus.healthytable.domain.ChatMessage::getRole)
                .containsExactly("user", "model");
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
        verify(recipeGenerationClient, never()).generate(any());
    }

    @Test
    void userMessageFailureDoesNotStartGeneration() {
        ChatDto.Request request = editFollowUp("양파 빼줘", List.of());
        RuntimeException failure = new org.springframework.dao.DataAccessResourceFailureException("insert failed");
        when(chatMessageRepository.save(any())).thenThrow(failure);

        assertThatThrownBy(() -> chatService.processChat(Optional.of(1L), request).block()).isSameAs(failure);
        verify(chatReplyWriter, never()).saveWithCard(any(), any(), any());
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
        verify(recipeGenerationClient, never()).generate(any());
    }

    // 식단 저장(DB) 실패는 오류로 올려 보냅니다. 예전처럼 삼키고 LLM 답변으로 넘어가면 사용자는 저장된 줄 알 수 있습니다.
    // 사용자 메시지만 남고, 모델 답변·카드 저장과 레시피 생성은 하지 않으며, 작업 세션도 지우지 않습니다.
    @Test
    void calendarSaveFailurePropagatesWithoutFallbackReply() {
        ChatDto.Request request = editFollowUp("내일 점심 식단으로 저장해줘", List.of());
        User user = new User();
        user.setId(1L);
        when(userRepository.findById(1L)).thenReturn(Optional.of(user));
        RuntimeException failure = new org.springframework.dao.DataAccessResourceFailureException("meal log insert failed");
        when(mealLogService.saveOrUpdateMealLog(any(User.class), any(MealLogDTO.class))).thenThrow(failure);

        assertThatThrownBy(() -> chatService.processChat(Optional.of(1L), request).block()).isSameAs(failure);

        verify(mealLogService).saveOrUpdateMealLog(any(User.class), any(MealLogDTO.class));
        ArgumentCaptor<ChatMessage> saved = ArgumentCaptor.forClass(ChatMessage.class);
        verify(chatMessageRepository, times(1)).save(saved.capture());
        assertThat(saved.getValue().getRole()).isEqualTo("user");
        verify(chatReplyWriter, never()).saveWithCard(any(), any(), any());
        verify(recipeWorkSessionService, never()).clearAfterCommit(any(), any());
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
        verify(recipeGenerationClient, never()).generate(any());
    }

    @Test
    void missingWorkSessionCanSaveTheStoredCardToTheRequestedMeal() throws Exception {
        ChatDto.Request request = editFollowUp("이 레시피를 내일 점심으로 저장해줘", List.of());
        var stored = storedRecipeAfterRestart();
        var card = cardMapper.readValue(stored.getCardJson(), ChatDto.RecipeCard.class);
        card.setSteps(List.of("아침에 준비한 김치를 냄비에 넣고 10분 끓여요."));
        card.setSafetyNotes(List.of("김치의 원재료 표시를 확인해 주세요."));
        card.setCaloriesPerServing(340);
        stored.setCardJson(cardMapper.writeValueAsString(card));
        var user = new User();
        user.setId(1L);
        when(userRepository.findById(1L)).thenReturn(Optional.of(user));

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        var meal = ArgumentCaptor.forClass(MealLogDTO.class);
        verify(mealLogService).saveOrUpdateMealLog(eq(user), meal.capture());
        assertThat(meal.getValue().getRecordDate()).isEqualTo(LocalDate.of(2026, 7, 7));
        assertThat(meal.getValue().getLunch()).isEqualTo("김치찌개");
        assertThat(meal.getValue().getLunchCalories()).isEqualTo(340);
        assertThat(meal.getValue().getBreakfast()).isNull();
        assertThat(cardMapper.readTree(meal.getValue().getMealDetails()).at("/lunch/fullText").asText())
                .contains("김치 300g", "아침에 준비한 김치", "10분 끓여요", "김치의 원재료 표시를 확인해 주세요.");
        assertThat(response.isMealSaved()).isTrue();
        verifyNoInteractions(recipeContinuityService);
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    @Test
    void aRequestNotToSaveIsNotTreatedAsAMealSave() {
        assertThat(chatRequestParser.isSaveToCalendarRequest("내일 점심 식단에 저장하지 마")).isFalse();
        assertThat(chatRequestParser.isSaveToCalendarRequest("내 레시피에 저장해줘")).isFalse();
        assertThat(chatRequestParser.isSaveToCalendarRequest("조리 기록으로 저장해줘")).isFalse();
        assertThat(chatRequestParser.isSaveToCalendarRequest("이 식단 저장할 수 있어?")).isFalse();
    }

    // "돼지고기 말고 참치 넣어줘"는 같은 자리에 같은 분량으로 바꿉니다.
    @Test
    void substitutionFollowUpReplacesIngredientInPlace() {
        ChatDto.Response response = chatService.processChat(Optional.of(1L), editFollowUp("돼지고기 말고 참치 넣어줘", List.of())).block();

        assertThat(response.getRecipe().getIngredients()).contains("참치 200g").noneMatch(line -> line.contains("돼지고기"));
        assertThat(String.join(" ", response.getRecipe().getSteps())).contains("참치와 김치").doesNotContain("돼지고기");
    }

    // 더한 재료가 등록 알레르기와 맞으면 요청 문구와 상관없이 차단합니다(우유 알레르기 + "치즈 넣어줘").
    @Test
    void additionFollowUpIsRecheckedAgainstRegisteredAllergy() {
        ChatDto.Response blocked = chatService.processChat(Optional.of(1L), editFollowUp("치즈 넣어줘", List.of("우유"))).block();

        assertThat(blocked.getRecipe()).isNull();
        assertThat(blocked.getReply()).contains("우유");

        ChatDto.Response added = chatService.processChat(Optional.of(1L), editFollowUp("치즈 넣어줘", List.of())).block();
        assertThat(added.getRecipe().getIngredients()).anyMatch(line -> line.startsWith("치즈"));
        assertThat(added.getReply()).contains("넣는 시점은 취향에 맞게");
    }

    // 직전 답이 Recipe Agent 답이면 답변 글이 아니라 저장된 구조화 레시피를 고칩니다
    // (2026-10-09 실전 평가: 답변 글을 파싱해 카드 제목이 "[원본 레시피"로 나옴).
    @Test
    void editFollowUpUsesStoredAgentRecipeInsteadOfReplyText() {
        ChatDto.Request request = editFollowUp("치즈 넣어줘", List.of());
        when(recipeWorkSessionService.find(1L, 10L)).thenReturn(Optional.of(RecipeWorkSessionDTO.builder()
                .userId(1L).chatSessionId(10L)
                .lastRecommendation("[원본 레시피 기준]\n- 요리명: 계란말이")
                .agentSession(new java.util.LinkedHashMap<>(Map.of("personalizedRecipe", Map.of(
                        "title", "계란말이",
                        "ingredients", List.of("계란 3개", "소금 약간"),
                        "steps", List.of("계란을 풀고 소금으로 간합니다", "팬에 부어 돌돌 말아 익힙니다")))))
                .build()));

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response.getRecipe().getTitle()).isEqualTo("계란말이");
        assertThat(response.getRecipe().getIngredients()).contains("계란 3개").anyMatch(line -> line.startsWith("치즈"));
    }

    // "로제떡볶이로 바꿔줘"는 승인 레시피 변형이면 "로제떡볶이 레시피 알려줘"로 읽어 레시피 요청 경로로 보냅니다.
    @Test
    void dishSwitchRequestIsReadAsNewDishRequest() {
        when(approvedRecipeService.namesApprovedDishOrVariant("로제떡볶이")).thenReturn(true);
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("로제떡볶이로 바꿔줘");

        ReflectionTestUtils.invokeMethod(chatService, "rewriteDishSwitchRequest", request);
        assertThat(request.getMessage()).isEqualTo("로제떡볶이 레시피 알려줘");

        ChatDto.Request ingredientSwap = new ChatDto.Request();
        ingredientSwap.setMessage("간장을 굴소스로 바꿔줘");
        ReflectionTestUtils.invokeMethod(chatService, "rewriteDishSwitchRequest", ingredientSwap);
        assertThat(ingredientSwap.getMessage()).isEqualTo("간장을 굴소스로 바꿔줘");
    }

    // 게스트의 재료 수정도 앱이 보낸 대화 기록의 직전 레시피에 규칙으로 적용합니다(2026-11-12 베타: 일반 대화로 가서 안내 문구만 받음).
    @Test
    void guestRemovalFollowUpEditsRecipeFromHistoryWithoutLlm() {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("돼지고기 빼고 2인분으로 바꿔줘");
        request.setHistory(List.of(
                new ChatDto.Message("user", "김치찌개 레시피 알려줘"),
                new ChatDto.Message("model", PREVIOUS_KIMCHI_STEW.replace("김치찌개 레시피입니다.", "김치찌개 2인분 레시피입니다."))));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getRecipe()).isNotNull();
        assertThat(response.getRecipe().getTitle()).isEqualTo("김치찌개");
        assertThat(String.join(" ", response.getRecipe().getIngredients())).contains("김치 300g").doesNotContain("돼지고기");
        assertThat(String.join(" ", response.getRecipe().getSteps())).doesNotContain("돼지고기").contains("대파를 넣고");
        assertThat(response.getSessionId()).isNull();
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
        verify(recipeGenerationClient, never()).generate(any());
        verify(recipeWorkSessionService, never()).saveRecommendation(any(), any(), anyString());
        verify(chatReplyWriter, never()).saveWithCard(any(), any(), any());
    }

    // 게스트가 대화에서 말한 알레르기 재료를 더해 달라고 하면 고친 레시피로 다시 판정해 막습니다.
    @Test
    void guestAdditionFollowUpIsBlockedByAllergyStatedInHistory() {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("땅콩 넣어줘");
        request.setHistory(List.of(
                new ChatDto.Message("user", "땅콩 알레르기가 있어요"),
                new ChatDto.Message("user", "김치찌개 레시피 알려줘"),
                new ChatDto.Message("model", PREVIOUS_KIMCHI_STEW)));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getRecipe()).isNull();
        assertThat(response.getReply()).contains("땅콩");
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    // 승인 레시피 답변 형식(첫 줄 인분, [재료 - N인분], 단계 뒤 [불/시간/완료 기준]).
    private static final String PREVIOUS_APPROVED_STEW = """
            김치찌개 2인분 레시피입니다.

            [재료 - 2인분]
            - 돼지고기 목살 200g
            - 익은 배추김치 300g
            - 양파 100g
            - 식용유 5ml

            [조리 순서]
            1. 두꺼운 냄비에 식용유와 돼지고기를 넣어 볶는다. [불: 중강불 / 시간: 4~5분 / 완료 기준: 고기 겉면의 붉은색이 사라진 상태]
            2. 김치와 양파를 넣고 바닥이 타지 않게 볶는다. [불: 중불 / 시간: 3분 / 완료 기준: 김치 숨이 죽은 상태]
            3. 물을 붓고 뚜껑을 반쯤 덮어 끓인다. [불: 중약불 / 시간: 20분 / 완료 기준: 국물 맛이 우러난 상태]
            """;

    // 핵심 재료(돼지고기)를 빼 달라는 후속 요청은 규칙으로 지우지 않고 레시피 요청으로 바꿔 출처에서 다시 찾게 합니다.
    // 2026-11-12 베타: 지우면 "식용유 넣어 볶는다 / 완료 기준: 고기 겉면…" 단계와 원래 열량이 남음.
    @Test
    void coreIngredientRemovalIsRewrittenAsRecipeRequest() {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(llmService.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just("답변"));
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("돼지고기 빼고 2인분으로 바꿔줘");
        request.setHistory(List.of(
                new ChatDto.Message("user", "김치찌개 레시피 알려줘"),
                new ChatDto.Message("model", PREVIOUS_APPROVED_STEW)));

        chatService.processChat(Optional.empty(), request).block();

        verify(chatIntentClassifier).classify("돼지고기 빼고 김치찌개 2인분 레시피 알려줘");
    }

    // 핵심 재료를 다른 재료로 바꾸면 같은 자리에 끼워 넣지 않고 그 재료가 들어간 레시피를 다시 찾게 합니다
    // (2026-11-12 사용자: "돼지고기 말고 참치 넣어줘"에 맛이 달라질 수 있다는 안내만 붙어 쓸모없음).
    @Test
    void coreIngredientSubstitutionIsRewrittenAsRecipeRequest() {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(llmService.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just("답변"));
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("돼지고기 말고 참치 넣어줘");
        request.setHistory(List.of(
                new ChatDto.Message("user", "김치찌개 레시피 알려줘"),
                new ChatDto.Message("model", PREVIOUS_APPROVED_STEW)));

        chatService.processChat(Optional.empty(), request).block();

        verify(chatIntentClassifier).classify("돼지고기 빼고 참치 김치찌개 레시피 알려줘");
    }

    // 바꿔 넣는 재료가 대화에서 말한 알레르기 재료면, 바뀐 레시피 요청도 출처를 찾기 전에 막습니다(Recipe Agent를 쓰지 않는 경로).
    @Test
    void coreSubstitutionToAllergenIsBlockedBeforeSearch() {
        RecipeNormalizer realNormalizer = new RecipeNormalizer();
        when(recipeNormalizer.normalize(anyString()))
                .thenAnswer(invocation -> realNormalizer.normalize(invocation.getArgument(0)));
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("돼지고기 말고 새우 넣어줘");
        request.setHistory(List.of(
                new ChatDto.Message("user", "새우 알레르기가 있어요"),
                new ChatDto.Message("user", "김치찌개 레시피 알려줘"),
                new ChatDto.Message("model", PREVIOUS_APPROVED_STEW)));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(request.getMessage()).isEqualTo("돼지고기 빼고 새우 김치찌개 레시피 알려줘");
        assertThat(response.getRecipe()).isNull();
        assertThat(response.getReply()).contains("새우");
        verify(searchEngine, never()).search(anyString());
        verify(recipeGenerationClient, never()).generate(any());
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    // Recipe Agent 경로로 가도 대화에서 말한 알레르기는 원문에서 읽혀 Agent의 안전 판정에 전달됩니다.
    @Test
    void coreSubstitutionKeepsHistoryAllergyForRecipeAgent() {
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);
        ReflectionTestUtils.setField(chatService, "recipeAgentInitialRoutingEnabled", true);
        RecipeNormalizer realNormalizer = new RecipeNormalizer();
        when(recipeNormalizer.normalize(anyString()))
                .thenAnswer(invocation -> realNormalizer.normalize(invocation.getArgument(0)));
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        when(recipeAgentOrchestrator.handle(any(), any(), any(), any()))
                .thenReturn(Mono.just(new ChatDto.Response("agent response")));
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("돼지고기 말고 참치 넣어줘");
        request.setHistory(List.of(
                new ChatDto.Message("user", "우유 알레르기가 있어요"),
                new ChatDto.Message("user", "김치찌개 레시피 알려줘"),
                new ChatDto.Message("model", PREVIOUS_APPROVED_STEW)));

        chatService.processChat(Optional.empty(), request).block();

        ArgumentCaptor<ChatSafetyContextService.SafetyContext> safety =
                ArgumentCaptor.forClass(ChatSafetyContextService.SafetyContext.class);
        verify(recipeAgentOrchestrator).handle(any(), any(), eq(request), safety.capture());
        assertThat(request.getMessage()).isEqualTo("돼지고기 빼고 참치 김치찌개 레시피 알려줘");
        assertThat(safety.getValue().allergies()).contains("우유");
    }

    // 핵심이 아닌 재료끼리 바꾸는 요청(양파 → 대파)은 기존처럼 규칙으로 바꿉니다.
    @Test
    void nonCoreSubstitutionStaysRuleBased() {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("양파 말고 대파 넣어줘");
        request.setHistory(List.of(
                new ChatDto.Message("user", "김치찌개 레시피 알려줘"),
                new ChatDto.Message("model", PREVIOUS_APPROVED_STEW)));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        verify(chatIntentClassifier).classify("양파 말고 대파 넣어줘");
        assertThat(response.getRecipe()).isNotNull();
        assertThat(String.join(" ", response.getRecipe().getIngredients())).contains("대파 100g").doesNotContain("양파");
    }

    // 한 번 고친 레시피(요약 줄 "인분: 1인분")를 다시 고치며 인분을 바꾸면, 그 인분을 기준으로 분량을 바꿉니다.
    @Test
    void secondEditKeepsServingsFromEditedReply() {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("대파 빼고 2인분으로 바꿔줘");
        request.setHistory(List.of(
                new ChatDto.Message("user", "양파 빼고 1인분으로 바꿔줘"),
                new ChatDto.Message("model", """
                        김치찌개 레시피입니다.

                        조리 시간: 40분 / 인분: 1인분 / 난이도: 2

                        [재료]
                        - 김치 150g
                        - 대파 1/2대

                        [조리 순서]
                        1. 김치를 중불에서 5분 볶는다.
                        2. 물 250ml를 붓고 10분 끓인다.
                        3. 대파를 넣고 2분 더 끓여 완성한다.
                        """)));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getRecipe()).isNotNull();
        assertThat(response.getRecipe().getServings()).isEqualTo(2);
        assertThat(String.join(" ", response.getRecipe().getIngredients())).contains("김치 300g").doesNotContain("대파");
        assertThat(String.join(" ", response.getRecipe().getSteps())).contains("물 500ml");
        assertThat(response.getRecipe().getDescription()).doesNotContain("인분을 알 수 없어");
    }

    // 핵심이 아닌 재료(양파)는 규칙으로 빼고, 같은 문장의 인분 변경은 원래 인분(2인분)을 알면 분량을 비율대로 바꿉니다.
    // 재료가 바뀌었으므로 열량은 보여 주지 않습니다.
    @Test
    void nonCoreRemovalWithServingsScalesIngredientsAndHidesCalories() {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("양파 빼고 1인분으로 바꿔줘");
        request.setHistory(List.of(
                new ChatDto.Message("user", "김치찌개 레시피 알려줘"),
                new ChatDto.Message("model", PREVIOUS_APPROVED_STEW + "\n[검증 정보]\n- 열량: 1인분당 약 360kcal\n")));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getRecipe()).isNotNull();
        assertThat(response.getRecipe().getServings()).isEqualTo(1);
        assertThat(String.join(" ", response.getRecipe().getIngredients()))
                .contains("돼지고기 목살 100g").contains("익은 배추김치 150g").doesNotContain("양파");
        assertThat(response.getRecipe().getCalories()).isNull();
        assertThat(response.getRecipe().getCaloriesPerServing()).isNull();
        assertThat(response.getRecipe().getDescription()).contains("열량은 표시하지 않았어요");
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    // 직전 답변에 "요리명:"이 있어도(Recipe Agent 형식) 재료 수정+인분 문장은 인분 재작성으로 새지 않고 재료 수정 처리로 갑니다.
    // 단계에 적힌 분량도 같은 비율로 바꾸고 시간은 그대로 둡니다(Codex 검토 지적 2건).
    @Test
    void removalWithServingsAlsoScalesStepAmountsWhenHistoryHasDishNameLine() {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("양파 빼고 1인분으로 바꿔줘");
        request.setHistory(List.of(
                new ChatDto.Message("user", "김치찌개 레시피 알려줘"),
                new ChatDto.Message("model", """
                        김치찌개 2인분 레시피입니다.
                        - 요리명: 김치찌개

                        [재료 - 2인분]
                        - 돼지고기 200g
                        - 김치 300g
                        - 양파 100g

                        [조리 순서]
                        1. 냄비에 돼지고기 200g과 김치를 넣고 중불에서 5분 볶는다.
                        2. 물 500ml를 붓고 10분 끓인다.
                        3. 양파를 썰어 넣고 2분 더 끓여 완성한다.
                        """)));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        verify(chatIntentClassifier).classify("양파 빼고 1인분으로 바꿔줘");
        assertThat(response.getRecipe()).isNotNull();
        assertThat(String.join(" ", response.getRecipe().getIngredients())).contains("돼지고기 100g").contains("김치 150g")
                .doesNotContain("양파");
        assertThat(String.join(" ", response.getRecipe().getSteps()))
                .contains("돼지고기 100g").contains("물 250ml").contains("5분").contains("10분").doesNotContain("200g");
    }

    // 원래 인분을 모르면 분량을 추측해 바꾸지 않고 그렇다고 안내합니다.
    @Test
    void servingsChangeWithUnknownBaseServingsKeepsAmountsAndSaysSo() {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("양파 빼고 3인분으로 바꿔줘");
        request.setHistory(List.of(
                new ChatDto.Message("user", "김치찌개 레시피 알려줘"),
                new ChatDto.Message("model", PREVIOUS_KIMCHI_STEW)));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getRecipe()).isNotNull();
        assertThat(String.join(" ", response.getRecipe().getIngredients())).contains("김치 300g").doesNotContain("양파");
        assertThat(response.getRecipe().getDescription()).contains("원래 레시피의 인분을 알 수 없어 분량은 그대로 두었어요");
    }

    // 로그인 사용자의 승인 레시피는 원본에서 요청 인분으로 다시 계산한 뒤 재료를 뺍니다.
    @Test
    void memberApprovedRecipeIsReRenderedAtRequestedServingsBeforeRemoval() {
        ChatDto.Request request = editFollowUp("양파 빼고 4인분으로 바꿔줘", List.of());
        Recipe recipe = new Recipe();
        recipe.setTitle("김치찌개");
        recipe.setIngredients(List.of("김치 600g", "양파 200g", "대파 2대"));
        recipe.setSteps(List.of("김치를 중불에서 5분 볶는다.", "양파를 썰어 넣는다.", "대파를 넣고 2분 더 끓여 완성한다."));
        recipe.setBaseServings(4);
        when(recipeWorkSessionService.find(1L, 10L)).thenReturn(Optional.of(RecipeWorkSessionDTO.builder()
                .userId(1L).chatSessionId(10L).recipeId(92L).recipeVersion(2).servings(2)
                .spiceLevel("NORMAL").build()));
        when(approvedRecipeService.renderApprovedRecipe(92L, 2, 4, ApprovedRecipeService.SpiceLevel.NORMAL))
                .thenReturn(new ApprovedRecipeService.RenderedRecipe(recipe, "4인분 김치찌개", 4,
                        ApprovedRecipeService.SpiceLevel.NORMAL, 2, List.of()));
        Recipe twoServings = new Recipe();
        twoServings.setTitle("김치찌개");
        twoServings.setIngredients(List.of("김치 300g", "양파 100g", "대파 1대"));
        twoServings.setSteps(recipe.getSteps());
        twoServings.setBaseServings(2);
        when(approvedRecipeService.renderApprovedRecipe(92L, 2, 2, ApprovedRecipeService.SpiceLevel.NORMAL))
                .thenReturn(new ApprovedRecipeService.RenderedRecipe(twoServings, "2인분 김치찌개", 2,
                        ApprovedRecipeService.SpiceLevel.NORMAL, 2, List.of()));

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response.getRecipe()).isNotNull();
        assertThat(response.getRecipe().getServings()).isEqualTo(4);
        assertThat(String.join(" ", response.getRecipe().getIngredients())).contains("김치 600g").doesNotContain("양파");
        verify(approvedRecipeService).renderApprovedRecipe(92L, 2, 4, ApprovedRecipeService.SpiceLevel.NORMAL);
    }

    // 대화 기록에 레시피가 없으면 지어내지 않고 기존 처리(일반 대화)로 넘깁니다.
    @Test
    void guestEditWithoutPreviousRecipeFallsThrough() {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(llmService.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just("어떤 요리에서 뺄까요?"));
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("양파 빼줘");
        request.setHistory(List.of(new ChatDto.Message("user", "안녕")));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getRecipe()).isNull();
        verify(llmService).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    // "불세기는 어떻게해?"는 일반 대화 LLM 대신 직전 레시피 단계에 적힌 값만으로 답합니다(게스트는 대화 기록의 레시피).
    // 2026-10-12 일반 대화가 원문(중약불 한 곳)에 없는 "양파와 조개는 약불, 와인은 중불"을 지어냄.
    @Test
    void heatQuestionIsAnsweredFromRecipeStepsWithoutLlm() {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("불세기는 어떻게해?");
        request.setHistory(List.of(
                new ChatDto.Message("user", "봉골레파스타 레시피 알려줘"),
                new ChatDto.Message("model", """
                        봉골레파스타 레시피입니다.

                        [재료]
                        - 카펠리니면 100g
                        - 바지락 1줌

                        [조리 순서]
                        1. 마늘과 양파를 슬라이스한다.
                        2. 면을 4분 삶는다.
                        3. 팬에 올리브오일을 두르고 마늘과 페페로치노를 중약불에서 볶는다.
                        4. 조개가 입을 벌리면 화이트와인을 넣는다.
                        """)));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getReply()).contains("3단계").contains("중약불")
                .contains("1, 2, 4단계: 원문에 불 세기가 적혀 있지 않아요").doesNotContain("약불,").doesNotContain("중불에서 끓");
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    // 불 세기 답에는 재료가 안 나와도, 바탕 레시피(바지락)가 이번에 말한 알레르기(조개)와 충돌하면 답하지 않고 막습니다(2026-11-06 보안 점검).
    @Test
    void stepQuestionIsBlockedWhenUnderlyingRecipeConflictsWithAllergy() {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("불세기는 어떻게해?");
        request.setHistory(List.of(
                new ChatDto.Message("user", "조개 알레르기가 있어요"),
                new ChatDto.Message("user", "봉골레파스타 레시피 알려줘"),
                new ChatDto.Message("model", """
                        봉골레파스타 레시피입니다.

                        [재료]
                        - 카펠리니면 100g
                        - 바지락 1줌

                        [조리 순서]
                        1. 면을 4분 삶는다.
                        2. 팬에 올리브오일을 두르고 마늘을 중약불에서 볶는다.
                        """)));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getReply()).contains("추천할 수 없습니다").doesNotContain("중약불");
    }

    @Test
    void stepValueAnswerUsesApprovedRecipeAnnotationsAndSaysWhenNothingIsWritten() {
        assertThat(ChatFollowUpService.describeStepValues(List.of(
                "감자와 당근을 넣고 끓인다. [불: 중불 / 시간: 18분 / 완료 기준: 감자가 익은 상태]",
                "양파와 대파를 넣고 졸인다. [불: 중강불 / 시간: 7분 / 완료 기준: 국물이 걸쭉한 상태]"), true, true))
                .contains("1단계(감자와 당근을 넣고 끓인다.): 불 중불, 18분").contains("2단계").contains("불 중강불, 7분");
        assertThat(ChatFollowUpService.describeStepValues(List.of("마늘을 볶는다.", "면을 삶는다."), true, false))
                .startsWith("이 레시피의 원문에는 불 세기가 적혀 있지 않아요.");
    }

    // "어떻게 삶아?"는 그 동작이 나오는 단계만 보여 주고, 단계에 없으면 지어내지 않고 원문을 안내합니다.
    // 2026-10-12 "삶은 소면? 어떻게 삶아"가 일반 대화로 가서 71초 뒤 안내문만 받음.
    @Test
    void methodQuestionShowsMatchingStepsOrPointsToSource() {
        assertThat(ChatFollowUpService.methodQuestionRoot("삶은 소면? 어떻게 삶아")).isEqualTo("삶");
        assertThat(ChatFollowUpService.methodQuestionRoot("어떻게 구워요?")).isEqualTo("구워");
        assertThat(ChatFollowUpService.methodQuestionRoot("김밥 마는 방법 알려줘")).isEqualTo("마는");
        // 조리 방법이 아닌 질문은 잡지 않습니다.
        assertThat(ChatFollowUpService.methodQuestionRoot("이거 말고 어떻게 해?")).isNull();
        assertThat(ChatFollowUpService.methodQuestionRoot("재료는 어떻게 구해?")).isNull();
        assertThat(ChatFollowUpService.methodQuestionRoot("어떻게 말해야 할지 모르겠어")).isNull();
        assertThat(ChatFollowUpService.methodQuestionRoot("어떻게 찌개로 바꿔?")).isNull();
        assertThat(ChatFollowUpService.methodQuestionRoot("볶음밥 어떻게 해?")).isNull();
        assertThat(ChatFollowUpService.methodQuestionRoot("어떻게 볶음 요리로 바꿔?")).isNull();
        assertThat(ChatFollowUpService.methodQuestionRoot("끓이는 방법 알려줘")).isEqualTo("끓");
        assertThat(ChatFollowUpService.methodQuestionRoot("어떻게 볶아?")).isEqualTo("볶");

        String answer = ChatFollowUpService.describeMethodSteps(List.of(
                "물이 끓으면 소면을 넣고 3분 삶는다. [불: 강불 / 시간: 3분 / 완료 기준: 면이 투명]",
                "찬물에 헹군다.",
                "양념에 버무린다."), "삶");
        assertThat(answer).contains("1단계: 물이 끓으면 소면을 넣고 3분 삶는다.")
                .doesNotContain("[불:").doesNotContain("2단계").doesNotContain("3단계");
        assertThat(ChatFollowUpService.describeMethodSteps(List.of("양념에 버무린다.", "그릇에 담는다."), "삶"))
                .startsWith("이 레시피 단계에는 그 방법이 따로 적혀 있지 않아요.")
                .contains("원문에서 확인해 주세요");
    }

    // 분량 기준 질문은 LLM 없이 원문 표기와 일반 계량 기준으로 답합니다(2026-10-14 "반 컵은 종이컵 기준이야?"에 LLM이 지어냄).
    @Test
    void amountUnitQuestionAnswersFromRecipeTextWithoutLlm() {
        assertThat(ChatFollowUpService.amountQuestionUnit("화이트 와인 반 컵은 종이컵 기준이야?")).isEqualTo("컵");
        assertThat(ChatFollowUpService.amountQuestionUnit("간장 1큰술은 몇 ml야?")).isEqualTo("큰술");
        assertThat(ChatFollowUpService.amountQuestionUnit("컵라면 끓이는 법")).isNull();

        String answer = ChatFollowUpService.describeAmountUnit(List.of("화이트 와인 1/2컵", "간장 3큰술"),
                List.of("화이트 와인 반 컵을 냄비 가장자리로 붓는다.", "간장을 섞는다."), "컵");
        assertThat(answer).contains("재료: 화이트 와인 1/2컵").contains("1단계: 화이트 와인 반 컵을")
                .contains("원문에는 어떤 컵 기준인지 적혀 있지 않아요").contains("종이컵 1컵은 약 180ml")
                .doesNotContain("소주");
    }

    // "명란이 안 들어간 계란말이!"처럼 제외 구절이 붙어도 남는 말이 아는 요리면 레시피 요청으로 보냅니다.
    @Test
    void bareDishNameWithExclusionClauseRoutesToRecipeAgent() {
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);
        ReflectionTestUtils.setField(chatService, "recipeAgentInitialRoutingEnabled", true);
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(knownWebDishLookup.hasStoredSource("계란말이")).thenReturn(true);
        when(recipeAgentOrchestrator.handle(any(), any(), any(), any()))
                .thenReturn(Mono.just(new ChatDto.Response("agent response")));
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("명란이 안 들어간 계란말이!");

        assertThat(chatService.processChat(Optional.empty(), request).block().getReply()).isEqualTo("agent response");
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    // 직전에 같은 요리의 레시피를 물었으면 요리 이름만 다시 보내도 레시피 요청입니다(2026-10-14 "삼겹살 배추찜").
    @Test
    void bareDishNameRepeatingRecentRecipeRequestRoutesToRecipeAgent() {
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);
        ReflectionTestUtils.setField(chatService, "recipeAgentInitialRoutingEnabled", true);
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(knownWebDishLookup.hasStoredSource(anyString())).thenReturn(false);
        when(recipeAgentOrchestrator.handle(any(), any(), any(), any()))
                .thenReturn(Mono.just(new ChatDto.Response("agent response")));
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("삼겹살 배추찜");
        request.setHistory(List.of(new ChatDto.Message("user", "삼겹살 배추찜 레시피 알려줘")));

        assertThat(chatService.processChat(Optional.empty(), request).block().getReply()).isEqualTo("agent response");
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    // 직전 레시피의 조리 도구를 바꾸는 질문은 "전자레인지 마늘빵 레시피"로 바꿔 출처에서 다시 찾습니다.
    // 2026-10-14 "오븐 없는데 전자레인지로는 안돼?"가 일반 대화로 가서 질문과 상관없는 안내문만 받음.
    @Test
    void equipmentSwitchQuestionSearchesVariantRecipe() {
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);
        ReflectionTestUtils.setField(chatService, "recipeAgentInitialRoutingEnabled", true);
        when(chatIntentClassifier.classify(anyString())).thenAnswer(invocation ->
                ((String) invocation.getArgument(0)).contains("레시피")
                        ? ChatIntentClassifier.ChatIntent.RECIPE_REQUEST : ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        org.mockito.ArgumentCaptor<ChatDto.Request> captured = org.mockito.ArgumentCaptor.forClass(ChatDto.Request.class);
        when(recipeAgentOrchestrator.handle(any(), any(), captured.capture(), any()))
                .thenReturn(Mono.just(new ChatDto.Response("agent response")));
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("오븐 없는데 전자레인지로는 안돼?");
        request.setHistory(List.of(new ChatDto.Message("user", "마늘빵 레시피 알려줘"),
                new ChatDto.Message("model", "[원본 레시피 기준]\n- 요리명: 마늘빵\n- 일반 구성: 바게트, 버터")));

        assertThat(chatService.processChat(Optional.empty(), request).block().getReply()).isEqualTo("agent response");
        assertThat(captured.getValue().getMessage()).isEqualTo("전자레인지 마늘빵 레시피 알려줘");
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
        assertThat(ChatService.previousDishFromHistory(List.of(new ChatDto.Message("model", "안녕하세요")))).isNull();
    }

    // "크룽지!"처럼 요리 이름만 보내도, 근거가 저장된 요리면 레시피 요청으로 Recipe Agent에 보냅니다.
    @Test
    void bareKnownDishNameRoutesToRecipeAgent() {
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);
        ReflectionTestUtils.setField(chatService, "recipeAgentInitialRoutingEnabled", true);
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(knownWebDishLookup.hasStoredSource("크룽지")).thenReturn(true);
        when(recipeAgentOrchestrator.handle(any(), any(), any(), any()))
                .thenReturn(Mono.just(new ChatDto.Response("agent response")));
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("크룽지!");

        assertThat(chatService.processChat(Optional.empty(), request).block().getReply()).isEqualTo("agent response");
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    // 재료를 묻는 일반 질문의 답은 "재료"라는 낱말이 있어도 그대로 보여 줍니다. 레시피 모양의 답만 안내 문구로 바꾸고,
    // 조리 방법 변경 안내는 바꾸려는 질문일 때만 씁니다(2026-10-17 베타: "로메인이 뭐야?"에 거절 문구).
    @Test
    void ingredientQuestionAnswerIsNotMistakenForUnsourcedRecipe() {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        List<ChatDto.Message> history = List.of(
                new ChatDto.Message("user", "샌드위치 레시피 알려줘"),
                new ChatDto.Message("model", "[원본 레시피 기준]\n- 요리명: 샌드위치\n1. 식빵을 굽는다"));
        String explanation = "로메인은 잎이 길쭉한 상추예요. 샐러드나 샌드위치 재료로 많이 써요.";
        when(llmService.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just(explanation));

        ChatDto.Request question = new ChatDto.Request();
        question.setMessage("로메인이 뭐야?");
        question.setHistory(history);
        assertThat(chatService.processChat(Optional.empty(), question).block().getReply()).startsWith(explanation);

        String unsourcedRecipe = """
                재료
                - 식빵 2장
                - 로메인 3장
                - 햄 2장
                1. 식빵을 굽는다.
                2. 재료를 올린다.""";
        when(llmService.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just(unsourcedRecipe));
        ChatDto.Request plainAsk = new ChatDto.Request();
        plainAsk.setMessage("로메인 넣은 거 어때?");
        plainAsk.setHistory(history);
        assertThat(chatService.processChat(Optional.empty(), plainAsk).block().getReply())
                .doesNotContain("식빵 2장")
                .doesNotContain("출처 없이 지어서");

        ChatDto.Request change = new ChatDto.Request();
        change.setMessage("햄 대신 뭐 쓰면 돼?");
        change.setHistory(history);
        assertThat(chatService.processChat(Optional.empty(), change).block().getReply()).contains("출처 없이 지어서");
    }

    // 요리 이름 없이 인분만 바꿔 달라는 말은 직전 요리의 레시피 요청으로 바꿔 Agent가 출처에서 다시 찾게 합니다
    // (2026-10-17 로컬 확인: 게스트의 "1인분으로 다시 알려줘"가 일반 대화로 가서 안내만 받음).
    @Test
    void servingsOnlyFollowUpBecomesRecipeRequestForPreviousDish() {
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);
        ReflectionTestUtils.setField(chatService, "recipeAgentInitialRoutingEnabled", true);
        RecipeNormalizer realNormalizer = new RecipeNormalizer();
        when(recipeNormalizer.normalize(anyString()))
                .thenAnswer(invocation -> realNormalizer.normalize(invocation.getArgument(0)));
        when(chatIntentClassifier.classify(anyString())).thenAnswer(invocation ->
                String.valueOf(invocation.getArgument(0, String.class)).contains("레시피")
                        ? ChatIntentClassifier.ChatIntent.RECIPE_REQUEST : ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(recipeAgentOrchestrator.handle(any(), any(), any(), any()))
                .thenReturn(Mono.just(new ChatDto.Response("agent response")));

        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("1인분으로 다시 알려줘");
        request.setHistory(List.of(
                new ChatDto.Message("user", "된장찌개 레시피 알려줘"),
                new ChatDto.Message("model", "[원본 레시피 기준]\n- 요리명: 된장찌개\n- 일반 구성: 된장 3큰술")));

        assertThat(chatService.processChat(Optional.empty(), request).block().getReply()).isEqualTo("agent response");
        assertThat(request.getMessage()).isEqualTo("된장찌개 레시피 1인분으로 다시 알려줘");
        // 원문 보존(안전 판단용)은 바꾸기 전 문장 그대로입니다.
        assertThat(request.getSentUserTexts()).containsExactly("1인분으로 다시 알려줘");
    }

    // 첫 답변을 멈춘 뒤 보낸 메시지는 멈춘 요청이 만든 대화방으로 이어 씁니다. 남의 대화방이면 이어 쓰지 않습니다
    // (2026-10-17 리뷰: 멈출 때마다 새 방이 생겨 한 대화가 여러 방으로 갈라짐).
    @Test
    void messageAfterStoppingFirstAnswerContinuesTheSameSession() {
        ChatSession mine = new ChatSession();
        mine.setId(77L);
        mine.setUserId(1L);
        when(chatSessionRepository.findByIdAndUserId(77L, 1L)).thenReturn(Optional.of(mine));
        when(chatSessionRepository.findByIdAndUserId(77L, 2L)).thenReturn(Optional.empty());
        when(chatSessionRepository.save(any(ChatSession.class))).thenAnswer(invocation -> {
            ChatSession created = invocation.getArgument(0);
            created.setId(88L);
            return created;
        });
        ChatProgress.start("stopped-req", "답변을 준비하고 있어요");
        ChatProgress.attachSession("stopped-req", 77L);
        ChatProgress.start("next-req", "답변을 준비하고 있어요");

        ChatDto.Request next = new ChatDto.Request();
        next.setMessage("2인분으로");
        next.setResumeProgressId("stopped-req");
        next.setProgressId("next-req");
        assertThat(chatService.resolveSession(1L, next).getId()).isEqualTo(77L);
        assertThat(ChatProgress.sessionOf("next-req")).contains(77L);

        ChatDto.Request other = new ChatDto.Request();
        other.setMessage("2인분으로");
        other.setResumeProgressId("stopped-req");
        assertThat(chatService.resolveSession(2L, other).getId()).isEqualTo(88L);
    }

    // 근거가 없는 짧은 말("안녕!")이나 문장은 요리 이름으로 보지 않고 일반 대화로 답합니다.
    @Test
    void unknownShortMessageStaysGeneralChat() {
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);
        ReflectionTestUtils.setField(chatService, "recipeAgentInitialRoutingEnabled", true);
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(llmService.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just("안녕하세요!"));

        for (String message : List.of("안녕!", "오늘 날씨가 정말 좋아서 산책을 다녀왔어요")) {
            ChatDto.Request request = new ChatDto.Request();
            request.setMessage(message);
            assertThat(chatService.processChat(Optional.empty(), request).block().getReply()).startsWith("안녕하세요!");
        }
        verify(knownWebDishLookup).hasStoredSource("안녕");
        verify(recipeAgentOrchestrator, never()).handle(any(), any(), any(), any());
    }

    // 요리 이름 없는 메뉴 추천("아침메뉴 추천해줘")은 Agent로 보내지 않고 일반 대화로 메뉴 후보를 답합니다.
    // Agent는 "아침메뉴"를 요리 이름으로 검색해 블로그 문장을 재료로 옮겼습니다(2026-10-15 베타).
    @Test
    void menuRecommendationWithoutDishNameStaysOutOfRecipeAgent() {
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);
        ReflectionTestUtils.setField(chatService, "recipeAgentInitialRoutingEnabled", true);
        RecipeNormalizer realNormalizer = new RecipeNormalizer();
        when(recipeNormalizer.normalize(anyString()))
                .thenAnswer(invocation -> realNormalizer.normalize(invocation.getArgument(0)));
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.MENU_RECOMMENDATION);
        when(llmService.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just("오트밀, 토스트는 어떠세요?"));

        for (String message : List.of("아침메뉴 추천해줘", "10분 안에 만드는 아침 메뉴 추천해줘",
                "냉장고 재료로 만들 수 있는 요리 추천해줘", "오늘 저녁 뭐 먹을지 추천해줘")) {
            ChatDto.Request request = new ChatDto.Request();
            request.setMessage(message);
            assertThat(chatService.processChat(Optional.empty(), request).block().getReply())
                    .startsWith("오트밀, 토스트는 어떠세요?");
        }
        verify(recipeAgentOrchestrator, never()).handle(any(), any(), any(), any());
    }

    // 메뉴 추천 뒤에 후보를 고른 말은 그 요리의 레시피 요청으로 바꿉니다(2026-10-15: "계란말이로 할게"에 안내문만 답함).
    @Test
    void menuPickAfterRecommendationBecomesRecipeRequest() {
        List<ChatDto.Message> history = List.of(
                new ChatDto.Message("user", "10분 안에 만드는 아침 메뉴 추천해줘"),
                new ChatDto.Message("model", """
                        아침 메뉴 3가지를 추천해드릴게요!
                        1. **계란말이** – 단백질이 풍부해요.
                        2. **오트밀 빵** – 포만감이 오래가요.
                        3. **요거트+과일** - 간단해요.
                        원하시면 자세히 알려드릴게요!"""));

        assertThat(ChatService.menuPickFromHistory("계란말이로 할게", history)).isEqualTo("계란말이");
        assertThat(ChatService.menuPickFromHistory("오트밀 빵 알려줘", history)).isEqualTo("오트밀 빵");
        assertThat(ChatService.menuPickFromHistory("2번으로 해줘", history)).isEqualTo("오트밀 빵");
        assertThat(ChatService.menuPickFromHistory("세 번째 거", history)).isEqualTo("요거트+과일");
        // 후보와 상관없는 말, 레시피를 직접 말한 요청, 후보 목록이 아닌 답 뒤에는 바꾸지 않습니다.
        assertThat(ChatService.menuPickFromHistory("고마워", history)).isNull();
        assertThat(ChatService.menuPickFromHistory("김치찌개 레시피 알려줘", history)).isNull();
        assertThat(ChatService.menuPickFromHistory("계란말이로 할게", List.of(
                new ChatDto.Message("model", "[원본 레시피 기준]\n- 요리명: 계란말이\n1. 계란을 푼다")))).isNull();
    }

    // 후보를 고른 말에 함께 쓴 빼기 조건은 레시피 요청 문장에 남깁니다(2026-10-17 리뷰: "1번 양파 빼고"의 양파가 사라짐).
    @Test
    void menuPickKeepsExclusionsFromTheSameMessage() {
        List<ChatDto.Message> history = menuCandidates();

        assertThat(ChatService.menuPickRequest("1번 양파 빼고", history)).isEqualTo("계란말이 레시피 알려줘, 양파 빼고");
        assertThat(ChatService.menuPickRequest("2번으로 해줘", history)).isEqualTo("오트밀 빵 레시피 알려줘");
        assertThat(ChatService.menuPickRequest("2번 레시피 3인분, 양파 빼고", history))
                .isEqualTo("오트밀 빵 3인분 레시피 알려줘, 양파 빼고");
        assertThat(ChatService.menuPickRequest("2번 말고 1번 레시피", history)).isEqualTo("계란말이 레시피 알려줘");
        assertThat(ChatService.menuPickRequest("고마워", history)).isNull();
        // 두 후보를 함께 말하면 마지막에 말한 후보입니다.
        assertThat(ChatService.menuPickFromHistory("2번 말고 1번", history)).isEqualTo("계란말이");
        assertThat(ChatService.menuPickFromHistory("계란말이 말고 오트밀 빵으로", history)).isEqualTo("오트밀 빵");
        assertThat(ChatService.menuPickFromHistory("세 번째 말고 첫 번째", history)).isEqualTo("계란말이");
        assertThat(ChatService.menuPickRequest("계란말이 말고 오트밀 빵으로", history)).isEqualTo("오트밀 빵 레시피 알려줘");
    }

    @Test
    void unnamedRecipeRequestUsesOnlyTheLatestUniqueCandidateOrAsksWhichOne() {
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);
        ReflectionTestUtils.setField(chatService, "recipeAgentInitialRoutingEnabled", true);
        RecipeNormalizer normalizer = new RecipeNormalizer();
        when(recipeNormalizer.normalize(anyString())).thenAnswer(call -> normalizer.normalize(call.getArgument(0)));
        when(chatIntentClassifier.classify(anyString())).thenAnswer(call ->
                new ChatIntentClassifier().classify(call.getArgument(0)));
        when(recipeAgentOrchestrator.handle(any(), any(), any(), any()))
                .thenReturn(Mono.just(new ChatDto.Response("verified recipe")));

        ChatDto.Request multiple = new ChatDto.Request();
        multiple.setMessage("그래, 레시피 알려줘 봐");
        multiple.setHistory(menuCandidates());
        var clarification = chatService.processChat(Optional.empty(), multiple).block();
        assertThat(clarification.getReply()).startsWith("어떤 요리").contains("1. 계란말이", "2. 오트밀 빵");
        verify(recipeAgentOrchestrator, never()).handle(any(), any(), eq(multiple), any());

        ChatDto.Request single = new ChatDto.Request();
        single.setMessage("응, 레시피 보여줘");
        single.setHistory(List.of(new ChatDto.Message("model", "추천 메뉴예요.\n1. **해산물구이** – 간단해요.")));
        assertThat(chatService.processChat(Optional.empty(), single).block().getReply()).isEqualTo("verified recipe");
        assertThat(single.getMessage()).isEqualTo("해산물구이 레시피 알려줘");
        assertThat(single.getSentUserTexts()).containsExactly("응, 레시피 보여줘");
    }

    // 후보를 고르며 말한 알레르기는 message가 "계란말이 레시피 알려줘"로 바뀌어도 Agent에 전달되어야 합니다
    // (2026-10-17 리뷰: 바뀐 문장만 읽어 우유 알레르기가 빠짐).
    @Test
    void menuPickKeepsAllergyMentionedInTheSameMessage() {
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);
        ReflectionTestUtils.setField(chatService, "recipeAgentInitialRoutingEnabled", true);
        RecipeNormalizer realNormalizer = new RecipeNormalizer();
        when(recipeNormalizer.normalize(anyString()))
                .thenAnswer(invocation -> realNormalizer.normalize(invocation.getArgument(0)));
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        when(recipeAgentOrchestrator.handle(any(), any(), any(), any()))
                .thenReturn(Mono.just(new ChatDto.Response("agent response")));

        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("우유 알레르기 있어. 1번으로 해줘");
        request.setHistory(menuCandidates());
        chatService.processChat(Optional.empty(), request).block();

        ArgumentCaptor<ChatSafetyContextService.SafetyContext> safety =
                ArgumentCaptor.forClass(ChatSafetyContextService.SafetyContext.class);
        verify(recipeAgentOrchestrator).handle(any(), any(), eq(request), safety.capture());
        assertThat(request.getMessage()).isEqualTo("계란말이 레시피 알려줘");
        assertThat(safety.getValue().allergies()).contains("우유");
    }

    private static List<ChatDto.Message> menuCandidates() {
        return List.of(
                new ChatDto.Message("user", "10분 안에 만드는 아침 메뉴 추천해줘"),
                new ChatDto.Message("model", """
                        아침 메뉴 3가지를 추천해드릴게요!
                        1. **계란말이** – 단백질이 풍부해요.
                        2. **오트밀 빵** – 포만감이 오래가요.
                        3. **요거트+과일** - 간단해요."""));
    }

    // 요리 이름이 있는 메뉴 추천("김치찌개 추천해줘")은 지금처럼 Agent가 출처를 찾습니다.
    @Test
    void menuRecommendationNamingDishStillRoutesToRecipeAgent() {
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);
        ReflectionTestUtils.setField(chatService, "recipeAgentInitialRoutingEnabled", true);
        RecipeNormalizer realNormalizer = new RecipeNormalizer();
        when(recipeNormalizer.normalize(anyString()))
                .thenAnswer(invocation -> realNormalizer.normalize(invocation.getArgument(0)));
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.MENU_RECOMMENDATION);
        when(recipeAgentOrchestrator.handle(any(), any(), any(), any()))
                .thenReturn(Mono.just(new ChatDto.Response("agent response")));

        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("김치찌개 추천해줘");

        assertThat(chatService.processChat(Optional.empty(), request).block().getReply()).isEqualTo("agent response");
        verify(recipeAgentOrchestrator).handle(any(), any(), eq(request), any());
    }

    // 실패 로그에 사용자 메시지 원문이나 약 이름이 남으면 안 됩니다.
    @Test
    void privacySafeFailureLogDoesNotContainUserMessageOrMedicationName() {
        Logger logger = (Logger) LoggerFactory.getLogger(ChatService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        String sensitive = "실제사용자원문 와파린 복용 중이고 당뇨가 있어요";
        try {
            ReflectionTestUtils.invokeMethod(
                    chatService,
                    "logRequestFailure",
                    "RECIPE_REQUEST",
                    sensitive,
                    "TEST_FAILURE",
                    new IllegalStateException("원본 외부 응답이 포함될 수 있는 오류"));
        } finally {
            logger.detachAppender(appender);
        }

        String logs = appender.list.stream().map(ILoggingEvent::getFormattedMessage).collect(java.util.stream.Collectors.joining("\n"));
        assertThat(logs)
                .contains("messageLength=" + sensitive.length())
                .contains("messageHash=")
                .contains("failureCategory=TEST_FAILURE")
                .contains("exceptionClass=IllegalStateException")
                .doesNotContain(sensitive, "와파린", "당뇨", "원본 외부 응답");
    }

    // 사용자가 "빼고"라고 요청해도 생성 레시피에 알레르기 재료가 있으면 차단해야 합니다.
    @Test
    void generatedRecipeStillBlocksAllergyIngredientWhenUserAskedToExcludeIt() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("수박 없는 디저트 레시피 알려줘");
        request.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of("수박"),
                List.of(),
                List.of(),
                List.of(),
                List.of()));

        Object safetyContext = ReflectionTestUtils.invokeMethod(
                chatService,
                "buildSafetyContext",
                Optional.empty(),
                request);

        Recipe generatedRecipe = new Recipe();
        generatedRecipe.setTitle("과일 디저트");
        generatedRecipe.setIngredients(List.of("수박 1/2개", "블루베리 50g", "얼음 적당량"));
        generatedRecipe.setSteps(List.of("수박과 블루베리를 한입 크기로 썰어 섞습니다."));

        List<String> conflicts = ReflectionTestUtils.invokeMethod(
                chatService,
                "findAllergyConflicts",
                safetyContext,
                "수박 없는 디저트",
                generatedRecipe,
                request.getMessage());

        assertThat(conflicts).containsExactly("수박");
    }

    // 재료 대체 후속 요청은 직전 레시피를 대체 재료로 다시 작성해야 합니다.
    @Test
    void substitutionFollowUpRewritesPreviousRecipeWithReplacementIngredient() throws Exception {
        ChatSession chatSession = new ChatSession();
        chatSession.setId(10L);
        chatSession.setUserId(1L);

        ChatDto.Request request = new ChatDto.Request();
        request.setSessionId(10L);
        request.setMessage("탄산수 대신 사이다는 어때?");

        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(chatSessionRepository.findByIdAndUserId(10L, 1L)).thenReturn(Optional.of(chatSession));
        when(chatMessageRepository.findTop12BySessionOrderByCreatedAtDescIdDesc(chatSession)).thenReturn(List.of());
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.empty());
        when(healthCheckupRepository.findTopByUserIdOrderByCheckupDateDescIdDesc(1L)).thenReturn(Optional.empty());
        when(recipeWorkSessionService.find(1L, 10L)).thenReturn(Optional.of(RecipeWorkSessionDTO.builder()
                .userId(1L)
                .chatSessionId(10L)
                .lastRecommendation("""
                        청포도 에이드 레시피입니다.

                        상큼한 청포도 음료입니다.

                        조리 시간: 5분 / 열량: 40kcal / 난이도: 1

                        [재료]
                        - 청포도 베이스 60g
                        - 얼음 120g
                        - 탄산수 180ml

                        [조리 순서]
                        1. 잔에 청포도 베이스 60g을 넣고 얼음을 채웁니다.
                        2. 탄산수 180ml를 천천히 붓습니다.
                        """)
                .build()));
        when(recipeGenerationClient.generate(any(RecipeGenerationRequest.class))).thenReturn(Mono.just(new GeneratedRecipeDraft(
                "사이다 청포도 에이드",
                "사이다의 단맛을 고려해 청포도 베이스를 줄인 시원한 음료입니다.",
                1,
                5,
                85,
                1,
                List.of(
                        new GeneratedIngredient("청포도 베이스", "45g"),
                        new GeneratedIngredient("얼음", "120g"),
                        new GeneratedIngredient("사이다", "160ml"),
                        new GeneratedIngredient("청포도", "4개")),
                List.of(
                        new GeneratedCookingStep(1, "잔에 청포도 베이스 45g을 넣고 얼음을 채웁니다", null, null, "얼음이 잔의 2/3까지 찬 상태", "베이스가 너무 달면 1작은술 덜어내세요", List.of("청포도 베이스", "얼음")),
                        new GeneratedCookingStep(2, "차갑게 둔 사이다 160ml를 잔 벽을 타고 천천히 붓습니다", null, null, "거품이 가라앉은 상태", "탄산은 마지막에 천천히 부어야 넘치지 않습니다", List.of("사이다")),
                        new GeneratedCookingStep(3, "청포도 4알을 반으로 잘라 위에 올려 마무리합니다", null, null, "과일이 위에 올라간 상태", "먹기 직전에 한 번만 가볍게 섞으세요", List.of("청포도"))),
                List.of(new RecipeAdjustment(
                        "SUBSTITUTION",
                        "탄산수",
                        "사이다",
                        "사이다는 단맛이 있으므로 청포도 베이스를 줄입니다.",
                        "탄산수 180ml 대신 사이다 160ml를 넣고 베이스를 45g으로 줄입니다.")),
                List.of())));
        when(recipeValidator.validateStructured(any(Recipe.class), anyString(), anyString(), any(GeneratedRecipeDraft.class)))
                .thenReturn(new RecipeValidator.ValidationResult(
                        true,
                        true,
                        false,
                        1.0,
                        4,
                        4,
                        false,
                        List.of(),
                        List.of()));

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response).isNotNull();
        assertThat(response.isWorkSessionActive()).isTrue();
        assertThat(response.getReply())
                .contains("사이다 청포도 에이드")
                .contains("청포도 베이스 45g")
                .contains("사이다 160ml")
                .contains("탄산은 마지막")
                .doesNotContain("불은 사용하지 않습니다");
        assertThat(response.getRecipe()).isNotNull();
        assertThat(response.getRecipe().getTitle()).isEqualTo("사이다 청포도 에이드");
        // 재료 대체(AI 생성 함수를 다시 거치는 경로)도 VARIANT 카드로 저장합니다.
        assertCardPersisted(response, RecipeCardProvenance.VARIANT);

        ArgumentCaptor<RecipeGenerationRequest> requestCaptor = ArgumentCaptor.forClass(RecipeGenerationRequest.class);
        verify(recipeGenerationClient).generate(requestCaptor.capture());
        assertThat(requestCaptor.getValue().substitutions())
                .containsExactly(new RecipeGenerationRequest.IngredientSubstitution("탄산수", "사이다"));
        verify(recipeWorkSessionService).saveRecommendation(any(), any(), anyString());
    }

    // 생성 초안에 알레르기 재료가 있으면 복구를 시도하지 않고 바로 차단해야 합니다.
    @Test
    void allergyIngredientInGeneratedDraftBlocksWithoutRepair() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("과일 디저트 레시피 알려줘");
        request.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of("수박"),
                List.of(),
                List.of(),
                List.of(),
                List.of()));

        stubRecipeRequest("과일 디저트");
        stubSuccessfulRecipeSearch("과일 디저트");
        when(recipeGenerationClient.generate(any(RecipeGenerationRequest.class))).thenReturn(Mono.just(new GeneratedRecipeDraft(
                "과일 디저트",
                "과일을 차갑게 섞은 디저트입니다.",
                1,
                5,
                100,
                1,
                List.of(
                        new GeneratedIngredient("수박", "100g"),
                        new GeneratedIngredient("블루베리", "30g"),
                        new GeneratedIngredient("얼음", "적당량")),
                List.of(new GeneratedCookingStep(1, "수박과 블루베리를 얼음과 섞습니다", null, null, "차가운 상태", "얼음은 먹기 직전에 넣으세요", List.of("수박", "블루베리", "얼음"))),
                List.of())));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getReply())
                .contains("수박")
                .contains("레시피는 추천할 수 없습니다");
        verify(recipeGenerationClient, never()).repair(any(), any(), any());
        verify(recipeValidator, never()).validateStructured(any(Recipe.class), anyString(), anyString(), any(GeneratedRecipeDraft.class));
    }

    // 복구 가능한 초안 실패 후에는 복구를 정확히 1번만 호출해야 합니다.
    @Test
    void repairIsCalledOnceAfterRetryableDraftFailure() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("감자구이 레시피 알려줘");

        stubRecipeRequest("감자구이");
        stubSuccessfulRecipeSearch("감자구이");
        when(recipeGenerationClient.generate(any(RecipeGenerationRequest.class))).thenReturn(Mono.just(new GeneratedRecipeDraft(
                "감자구이",
                "감자를 노릇하게 굽는 메뉴입니다.",
                1,
                15,
                180,
                1,
                List.of(new GeneratedIngredient("감자", "2개")),
                List.of(new GeneratedCookingStep(1, "감자와 버터를 팬에 넣습니다", "중불", 5, "노릇한 상태", "타면 불을 낮추세요", List.of("감자", "버터"))),
                List.of())));
        when(recipeGenerationClient.repair(any(RecipeGenerationRequest.class), any(GeneratedRecipeDraft.class), any()))
                .thenReturn(Mono.just(new GeneratedRecipeDraft(
                        "감자구이",
                        "감자를 노릇하게 굽는 메뉴입니다.",
                        1,
                        15,
                        180,
                        1,
                        List.of(new GeneratedIngredient("감자", "2개"), new GeneratedIngredient("버터", "1큰술")),
                        List.of(new GeneratedCookingStep(1, "감자와 버터를 팬에 넣습니다", "중불", 5, "노릇한 상태", "타면 불을 낮추세요", List.of("감자", "버터"))),
                        List.of())));
        when(recipeValidator.validateStructured(any(Recipe.class), anyString(), anyString(), any(GeneratedRecipeDraft.class)))
                .thenReturn(new RecipeValidator.ValidationResult(
                        true,
                        true,
                        false,
                        1.0,
                        2,
                        2,
                        false,
                        List.of(),
                        List.of()));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getReply()).contains("감자구이 1인분 레시피입니다.", "- 버터 1큰술");
        verify(recipeGenerationClient, times(1)).repair(any(), any(), any());
    }

    // 단계의 재료 연결에 난 한 글자 오타는 레시피를 다시 쓰지 않고 바로잡습니다. 안전 판단에 쓰일 수 있는 낱말이면 전처럼 복구합니다.
    @Test
    void oneLetterStepIngredientTypoDoesNotRegenerateTheRecipe() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("감자구이 레시피 알려줘");
        stubRecipeRequest("감자구이");
        stubSuccessfulRecipeSearch("감자구이");
        java.util.function.Function<String, GeneratedRecipeDraft> draft = used -> new GeneratedRecipeDraft(
                "감자구이", "감자를 노릇하게 굽는 메뉴입니다.", 1, 15, 180, 1,
                List.of(new GeneratedIngredient("감자", "2개"), new GeneratedIngredient("마늘", "1개"), new GeneratedIngredient("대파", "1개")),
                List.of(new GeneratedCookingStep(1, "재료를 모두 팬에 넣어 굽습니다", "중불", 5, "노릇한 상태", "타면 불을 낮추세요", List.of("감자", "마늘", "대파", used))),
                List.of());
        when(recipeGenerationClient.repair(any(RecipeGenerationRequest.class), any(GeneratedRecipeDraft.class), any()))
                .thenReturn(Mono.just(draft.apply("감자")));
        when(recipeValidator.validateStructured(any(Recipe.class), anyString(), anyString(), any(GeneratedRecipeDraft.class)))
                .thenReturn(new RecipeValidator.ValidationResult(true, true, false, 1.0, 2, 2, false, List.of(), List.of()));

        when(recipeGenerationClient.generate(any(RecipeGenerationRequest.class))).thenReturn(Mono.just(draft.apply("마반")));
        assertThat(chatService.processChat(Optional.empty(), request).block().getReply()).contains("감자구이 1인분 레시피입니다.");
        verify(recipeGenerationClient, never()).repair(any(), any(), any());

        when(recipeGenerationClient.generate(any(RecipeGenerationRequest.class))).thenReturn(Mono.just(draft.apply("대두")));
        chatService.processChat(Optional.empty(), request).block();
        verify(recipeGenerationClient, times(1)).repair(any(), any(), any());
    }

    // 총 조리 시간의 덧셈 실수는 레시피를 다시 쓰지 않고 합계로 맞춰 보여 줍니다. 사용자가 시간을 말했으면 전처럼 복구합니다.
    @Test
    void cookingTimeBelowStepSumIsAlignedWithoutRegeneratingTheRecipe() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("감자구이 레시피 알려줘");
        stubRecipeRequest("감자구이");
        stubSuccessfulRecipeSearch("감자구이");
        GeneratedRecipeDraft draft = new GeneratedRecipeDraft(
                "감자구이", "감자를 노릇하게 굽는 메뉴입니다.", 1, 15, 180, 1,
                List.of(new GeneratedIngredient("감자", "2개")),
                List.of(new GeneratedCookingStep(1, "감자를 썹니다", null, 10, "크기가 고른 상태", null, List.of("감자")),
                        new GeneratedCookingStep(2, "감자를 팬에 굽습니다", "중불", 15, "노릇한 상태", "타면 불을 낮추세요", List.of("감자"))),
                List.of());
        when(recipeGenerationClient.generate(any(RecipeGenerationRequest.class))).thenReturn(Mono.just(draft));
        when(recipeGenerationClient.repair(any(RecipeGenerationRequest.class), any(GeneratedRecipeDraft.class), any()))
                .thenReturn(Mono.just(draft));
        when(recipeValidator.validateStructured(any(Recipe.class), anyString(), anyString(), any(GeneratedRecipeDraft.class)))
                .thenReturn(new RecipeValidator.ValidationResult(true, true, false, 1.0, 1, 1, false, List.of(), List.of()));

        assertThat(chatService.processChat(Optional.empty(), request).block().getReply())
                .contains("감자구이 1인분 레시피입니다.", "25분").doesNotContain("15분 안");
        verify(recipeGenerationClient, never()).repair(any(), any(), any());

        request.setMessage("15분 안에 되는 감자구이 레시피 알려줘");
        chatService.processChat(Optional.empty(), request).block();
        verify(recipeGenerationClient, times(1)).repair(any(), any(), any());
    }

    // 복구본도 실패하면 초안 내용을 노출하지 않고 검증 실패 안내만 반환해야 합니다.
    @Test
    void secondInvalidDraftReturnsValidationFailureWithoutExposingDraft() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("감자구이 레시피 알려줘");

        GeneratedRecipeDraft invalid = new GeneratedRecipeDraft(
                "감자구이",
                "감자를 노릇하게 굽는 메뉴입니다.",
                1,
                15,
                180,
                1,
                List.of(new GeneratedIngredient("감자", "2개")),
                List.of(new GeneratedCookingStep(1, "감자와 버터를 팬에 넣습니다", "중불", 5, "노릇한 상태", "타면 불을 낮추세요", List.of("감자", "버터"))),
                List.of());

        stubRecipeRequest("감자구이");
        stubSuccessfulRecipeSearch("감자구이");
        when(recipeGenerationClient.generate(any(RecipeGenerationRequest.class))).thenReturn(Mono.just(invalid));
        when(recipeGenerationClient.repair(any(RecipeGenerationRequest.class), any(GeneratedRecipeDraft.class), any()))
                .thenReturn(Mono.just(invalid));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getReply()).contains("검증을 통과하지 못해 제공하지 않았습니다");
        assertThat(response.getReply()).doesNotContain("버터를 팬에 넣습니다");
        verify(recipeGenerationClient, times(1)).repair(any(), any(), any());
        verify(recipeRepository, never()).save(any(Recipe.class));
    }

    // 요청에 담긴 건강 정보의 알레르기와 요리 이름이 충돌하면 차단해야 합니다.
    @Test
    void requestHealthProfileAllergyBlocksMatchingRecipeTitle() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("수박화채 레시피 알려줘");
        request.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of("수박"),
                List.of(),
                List.of(),
                List.of(),
                List.of()));

        Object safetyContext = ReflectionTestUtils.invokeMethod(
                chatService,
                "buildSafetyContext",
                Optional.empty(),
                request);

        Recipe recipe = new Recipe();
        recipe.setTitle("수박화채");
        recipe.setIngredients(List.of("수박 1/2개", "얼음 적당량"));
        recipe.setSteps(List.of("수박을 썰어 볼에 담습니다.", "얼음을 넣고 섞습니다."));

        List<String> conflicts = ReflectionTestUtils.invokeMethod(
                chatService,
                "findAllergyConflicts",
                safetyContext,
                "수박화채",
                recipe,
                request.getMessage());

        assertThat(conflicts).containsExactly("수박");
    }

    // 알레르기 요리 요청은 LLM 호출 전에 차단해야 합니다.
    @Test
    void processChatBlocksRequestedAllergyRecipeBeforeCallingLlm() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("수박화채 레시피 알려줘");
        request.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of("수박"),
                List.of(),
                List.of(),
                List.of(),
                List.of()));

        stubRecipeRequest("수박화채");

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getReply())
                .contains("수박")
                .contains("레시피는 추천할 수 없습니다");
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
        verify(searchEngine, never()).search(anyString());
    }

    // 일반 대화 답변은 검증기를 거치지 않으므로, 등록 알레르겐이 보이면 차단 대신 주의 문구를 붙여야 합니다.
    @Test
    void generalChatReplyMentioningRegisteredAllergyGetsCautionNote() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("오늘 저녁 뭐 먹을지 추천해줘");
        request.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of("새우"), List.of(), List.of(), List.of(), List.of()));
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(llmService.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just("새우볶음밥은 어떠세요?"));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getReply())
                .startsWith("새우볶음밥은 어떠세요?")
                .contains("※ 등록하신 알레르기(새우)");
    }

    // 재료 정체 질문은 일반 대화 LLM 대신 재료 정보 답변(검토된 자료 원문)으로 답하고, 출처를 응답에 싣습니다.
    @Test
    void ingredientIdentityQuestionUsesReviewedSourceInsteadOfGeneralChat() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("새우젓은 뭐야?");
        request.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of("새우"), List.of(), List.of(), List.of(), List.of()));
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        ChatDto.IngredientInfo info = new ChatDto.IngredientInfo(
                List.of(new ChatDto.IngredientInfoItem("새우젓", "새우젓", "https://ko.wikipedia.org/wiki/새우젓", "NAME")),
                "위키백과 (CC BY-SA 4.0)");
        when(ingredientInfoService.answer("새우젓은 뭐야?")).thenReturn(Optional.of(
                new IngredientInfoService.Answer("새우젓은 새우로 담근 젓갈이다.\n\n출처: 위키백과 「새우젓」 일부 발췌 (CC BY-SA 4.0)", info)));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getReply())
                // 재료 답변에도 등록 알레르기 안내가 먼저 나옵니다(이 기능은 '안전하다'고 말하지 않음).
                .startsWith("질문에 확인된 알레르기(새우)와 관련된 재료가 있어요.")
                .contains("새우젓은 새우로 담근 젓갈이다.");
        assertThat(response.getIngredientInfo()).isSameAs(info);
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    // 요리 상식 질문은 일반 대화 LLM 대신 공공기관 자료의 원문으로 답하고, 등록 알레르기 주의 문구는 그대로 붙습니다.
    @Test
    void cookingKnowledgeQuestionUsesPublicSourceInsteadOfGeneralChat() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("땅콩은 어떻게 보관해?");
        request.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of("땅콩"), List.of(), List.of(), List.of(), List.of()));
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        ChatDto.IngredientInfo info = new ChatDto.IngredientInfo(List.of(new ChatDto.IngredientInfoItem(
                null, "제목", "https://www.korea.kr/1", "PUBLIC_DATA", "식품의약품안전처")), "공공누리 제1유형(출처표시)");
        when(cookingInfoService.answer("땅콩은 어떻게 보관해?")).thenReturn(Optional.of(
                new CookingInfoService.Answer("- 견과류와 땅콩 등은 밀봉해 보관한다.", info)));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getReply()).startsWith("질문에 확인된 알레르기(땅콩)와 관련된 재료가 있어요.")
                .endsWith("- 견과류와 땅콩 등은 밀봉해 보관한다.");
        assertThat(response.getIngredientInfo()).isSameAs(info);
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    // 고정 문구와 자료 원문은 질문의 재료를 되풀이하지 않습니다. 답변만 검사하면 새우 알레르기 안내가 빠집니다(2026-12-27 화면 확인).
    @Test
    void cookingAnswerThatDoesNotRepeatTheIngredientStillWarnsAboutRegisteredAllergy() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("김치찌개에 새우 넣어도 돼?");
        request.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of("새우"), List.of(), List.of(), List.of(), List.of()));
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(cookingInfoService.answer("김치찌개에 새우 넣어도 돼?")).thenReturn(Optional.of(
                new CookingInfoService.Answer("확실하지 않아요.", null)));

        String reply = chatService.processChat(Optional.empty(), request).block().getReply();

        assertThat(reply).startsWith("질문에 확인된 알레르기(새우)와 관련된 재료가 있어요. 드시지 않는 것을 권해요.")
                .contains("김치").endsWith("확실하지 않아요.");
    }

    // 섭취 여부는 여전히 판단하지 않고, 보관 자료만 뒤에 붙입니다.
    @Test
    void eatingPermissionQuestionKeepsNoJudgementAndAddsPublicReference() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("상온에 밤새 둔 치킨 먹어도 돼?");
        when(cookingInfoService.reference("상온에 밤새 둔 치킨 먹어도 돼?")).thenReturn(Optional.of(
                new CookingInfoService.Answer("- 밤 사이 상온에 보관하지 않는 것이 좋다.", null)));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getReply()).startsWith("Salus는 먹어도 되는지 판단하지 않아요.")
                .endsWith("- 밤 사이 상온에 보관하지 않는 것이 좋다.");
    }

    // 먹고 아프다는 말에 '레시피'나 '먹어도 돼'가 섞여도 병원 안내가 먼저 나가고, 알레르기 안내도 빠지지 않습니다.
    @Test
    void illnessAfterEatingIsAnsweredBeforeRecipeAndPermissionRoutes() {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        CookingInfoService.Answer help = new CookingInfoService.Answer("바로 119에 연락하세요.",
                new ChatDto.IngredientInfo(List.of(), "공공누리 제1유형(출처표시)"));
        when(cookingInfoService.illnessHelp(anyString())).thenReturn(Optional.of(help));
        ChatDto.Request recipe = new ChatDto.Request();
        recipe.setMessage("레시피대로 만들어서 먹었는데 배가 너무 아파요");
        ChatDto.Request permission = new ChatDto.Request();
        permission.setMessage("새우 먹고 토했는데 땅콩 먹어도 돼?");
        permission.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of("땅콩"), List.of(), List.of(), List.of(), List.of()));

        ChatDto.Response response = chatService.processChat(Optional.empty(), recipe).block();

        assertThat(response.getReply()).isEqualTo("바로 119에 연락하세요.");
        assertThat(response.getIngredientInfo()).isSameAs(help.info());
        assertThat(chatService.processChat(Optional.empty(), permission).block().getReply())
                .startsWith("바로 119에 연락하세요.").contains("확인된 알레르기(땅콩)");
        ChatDto.Request swelling = new ChatDto.Request();
        swelling.setMessage("새우 먹고 입술이 부었어");
        swelling.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of("새우"), List.of(), List.of(), List.of(), List.of()));
        when(cookingInfoService.illnessHelp("새우 먹고 입술이 부었어")).thenReturn(Optional.of(
                new CookingInfoService.Answer("바로 119에 연락하세요.\n\n- 자료\n\n출처: 기관", help.info())));
        assertThat(chatService.processChat(Optional.empty(), swelling).block().getReply())
                .startsWith("바로 119에 연락하세요.\n\n질문에 확인된 알레르기(새우)와 관련된 재료가 있어요.")
                .endsWith("- 자료\n\n출처: 기관");
        verify(cookingInfoService, never()).answer(anyString());
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
    }

    @Test
    void publicReferenceIsNotAddedWhenFoodConflictsWithAllergyOrQuestionIsAboutMedication() {
        ChatDto.Request allergy = new ChatDto.Request();
        allergy.setMessage("상온에 둔 땅콩 먹어도 돼?");
        allergy.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of("땅콩"), List.of(), List.of(), List.of(), List.of()));
        ChatDto.Request medication = new ChatDto.Request();
        medication.setMessage("혈압약 먹는데 상온에 둔 우유 먹어도 돼?");

        assertThat(chatService.processChat(Optional.empty(), allergy).block().getReply()).contains("확인된 알레르기(땅콩)");
        assertThat(chatService.processChat(Optional.empty(), medication).block().getReply()).contains("의사나 약사");
        verify(cookingInfoService, never()).reference(anyString());
        verify(cookingInfoService, never()).answer(anyString());
    }

    // "땅콩 먹어도 돼?"는 일반 대화 LLM에 보내지 않습니다(LLM이 "대부분 괜찮아요"라고 답함, 2026-11-01).
    @Test
    void eatingPermissionQuestionIsAnsweredByRuleNotByLlm() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("땅콩 먹어도 돼?");
        request.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of("땅콩"), List.of(), List.of(), List.of(), List.of()));
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getReply()).contains("확인된 알레르기(땅콩)").doesNotContain("괜찮아요");
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
        verify(ingredientInfoService, never()).answer(anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "나 심바스타틴 복용중인데 자몽주스 먹어도 돼?",
            "왜 자몽주스는 약이랑 같이 먹으면 안 돼?",
            "약을 복용 중인데 과일 스무디 마셔도 될까요?",
            "복용약과 자몽주스의 상호작용을 알려줘"
    })
    void medicationFoodQuestionNeverReachesRecipeRouting(String message) {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage(message);
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);
        ReflectionTestUtils.setField(chatService, "recipeAgentInitialRoutingEnabled", true);

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getReply()).contains("상호작용을 조회하지 않았어요", "의사나 약사");
        assertThat(response.getRecipe()).isNull();
        verify(approvedRecipeService, never()).findApprovedMatch(anyString());
        verify(recipeNormalizer, never()).normalize(anyString());
        verify(searchEngine, never()).search(anyString());
        verifyNoInteractions(chatIntentClassifier, recipeAgentOrchestrator, llmService);
    }

    @Test
    void directQuestionChecksTheExplicitDrugAndFood() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("나 심바스타틴 복용중인데 자몽주스 먹어도 돼?");
        when(medicationSafetyService.assess(List.of("심바스타틴"), List.of("자몽주스")))
                .thenReturn(new MedicationSafetyService.Assessment(true, List.of("공식 라벨에서 자몽주스를 피하도록 안내합니다.")));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getReply()).contains("공식 라벨에서 자몽주스", "의사나 약사");
        assertThat(response.getRecipe()).isNull();
        verifyNoInteractions(recipeAgentOrchestrator, llmService);
    }

    @Test
    void ambiguousDrugAndFoodQuestionDoesNotSubstituteTheProfileDrug() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("심바스타틴이랑 자몽주스 먹어도 돼?");
        request.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of(), List.of(), List.of(), List.of("와파린"), List.of()));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getReply()).contains("정확한 약 제품명과 음식명을 각각 알려 주세요");
        verifyNoInteractions(medicationSafetyService);
    }

    @Test
    void approvedRecipeWithConfirmedMedicationConflictIsNotServed() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("자몽주스 레시피 알려줘");
        request.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of(), List.of(), List.of(), List.of("심바스타틴"), List.of()));
        Recipe recipe = new Recipe();
        recipe.setTitle("자몽주스");
        recipe.setIngredients(List.of("자몽주스 200ml"));
        recipe.setSteps(List.of("얼음을 넣습니다."));
        stubRecipeRequest("자몽주스");
        when(approvedRecipeService.findApprovedMatch(request.getMessage())).thenReturn(Optional.of(recipe));
        when(approvedRecipeService.renderApprovedRecipe(recipe, request.getMessage()))
                .thenReturn(new ApprovedRecipeService.RenderedRecipe(
                        recipe, "승인 레시피", 2, ApprovedRecipeService.SpiceLevel.NORMAL, 2, List.of()));
        when(medicationSafetyService.assess(List.of("심바스타틴"), List.of("자몽주스 200ml")))
                .thenReturn(new MedicationSafetyService.Assessment(true, List.of("자몽주스 회피 근거")));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getRecipe()).isNull();
        assertThat(response.getReply()).contains("자몽주스 회피 근거");
        verifyNoInteractions(recipeAgentOrchestrator, llmService);
    }

    @Test
    void consumptionQuestionWithoutFoodAsksForClarification() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("먹어도 돼?");

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getReply()).contains("음식명이나 원재료를 알려 주세요");
        verifyNoInteractions(chatIntentClassifier, recipeAgentOrchestrator, llmService);
    }

    @Test
    void interactionQuestionStillChecksKnownAllergens() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("복용약과 땅콩의 상호작용을 알려줘");
        request.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of("땅콩"), List.of(), List.of(), List.of(), List.of()));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getReply()).contains("확인된 알레르기(땅콩)", "상호작용을 조회하지 않았어요");
        assertThat(response.getRecipe()).isNull();
        verifyNoInteractions(chatIntentClassifier, recipeAgentOrchestrator, llmService);
    }

    @Test
    void recipeRequestWithConsumptionDescriptionStillSearchesForTheDish() {
        ChatDto.Request request = new ChatDto.Request();
        String message = "차갑게 먹어도 맛있는 파스타 레시피 알려줘";
        request.setMessage(message);
        stubRecipeRequest("파스타");
        when(chatIntentClassifier.classify(message)).thenReturn(new ChatIntentClassifier().classify(message));
        when(searchEngine.search("파스타")).thenReturn(Mono.just(new SearchEngine.SearchResponse(
                SearchEngine.SearchStatus.EMPTY, List.of(), "test")));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getReply()).contains("레시피 정보를 찾지 못했습니다");
        verify(recipeNormalizer).normalize(message);
        verify(searchEngine).search("파스타");
    }

    // 재료 정보 답변이 없으면(재료 정체를 묻는 질문 모양이 아님) 지금처럼 일반 대화 지시문으로 답합니다.
    @Test
    void messageWithoutIngredientAnswerFallsBackToConversation() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("오늘 기분이 별로야");
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(ingredientInfoService.answer(anyString())).thenReturn(Optional.empty());
        when(llmService.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just("그런 날도 있죠."));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response.getReply()).startsWith("그런 날도 있죠.");
        assertThat(response.getIngredientInfo()).isNull();
        verify(llmService).getChatResponse(eq(LlmService.Task.CONVERSATION), anyString(), any());
    }

    // 레시피 요청과 메뉴 추천은 재료 정보 경로를 타지 않습니다.
    @Test
    void recipeRequestsAndMenuRecommendationsSkipIngredientInfo() {
        stubRecipeRequest("무청 된장국");
        ChatDto.Request recipe = new ChatDto.Request();
        recipe.setMessage("무청 된장국 레시피 알려줘");
        // 대두 알레르기로 레시피 전 단계에서 끝나게 해 검색 목 없이도 경로만 확인합니다.
        recipe.setHealthProfile(new ChatDto.HealthProfileContext(
                List.of("대두"), List.of(), List.of(), List.of(), List.of()));
        assertThat(chatService.processChat(Optional.empty(), recipe).block().getReply()).contains("레시피는 추천할 수 없습니다");

        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.MENU_RECOMMENDATION);
        when(llmService.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just("무청 된장국은 어떠세요?"));
        ChatDto.Request menu = new ChatDto.Request();
        menu.setMessage("무청 요리 추천해줘");
        chatService.processChat(Optional.empty(), menu).block();

        verify(ingredientInfoService, never()).answer(anyString());
    }

    // 이전 대화에서 말한 알레르기도 반영해 차단해야 합니다.
    @Test
    void processChatBlocksRecipeWhenAllergyWasMentionedInHistory() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("수박화채 레시피 알려줘");
        request.setHistory(List.of(new ChatDto.Message("user", "나는 수박 알러지가 있어")));

        stubRecipeRequest("수박화채");

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getReply())
                .contains("수박")
                .contains("레시피는 추천할 수 없습니다");
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
        verify(searchEngine, never()).search(anyString());
    }

    // 로그인 사용자는 DB에 저장된 건강 프로필의 알레르기로 차단해야 합니다.
    @Test
    void processChatBlocksRecipeUsingSavedHealthProfileForAuthenticatedUser() {
        HealthProfile savedProfile = new HealthProfile();
        savedProfile.setUserId(1L);
        savedProfile.setAllergies(List.of("수박"));

        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("수박화채 레시피 알려줘");

        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.of(savedProfile));
        stubRecipeRequest("수박화채");

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getReply())
                .contains("수박")
                .contains("레시피는 추천할 수 없습니다");
        verify(healthProfileRepository).findByUserId(1L);
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
        verify(searchEngine, never()).search(anyString());
    }

    // 건강 프로필 조회에 실패하면 개인화 레시피 생성을 거부해야 합니다(fail closed).
    @Test
    void healthProfileReadFailureBlocksPersonalizedRecipeGeneration() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("두부구이 레시피 알려줘");

        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        when(chatSessionRepository.save(any(ChatSession.class))).thenAnswer(invocation -> {
            ChatSession session = invocation.getArgument(0);
            session.setId(77L);
            return session;
        });
        when(healthProfileRepository.findByUserId(1L))
                .thenThrow(new IllegalStateException("database unavailable"));

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getReply())
                .contains("건강 정보를 안전하게 확인하지 못해")
                .contains("개인화 레시피를 제공하지 않았습니다");
        verify(recipeGenerationClient, never()).generate(any());
        verify(searchEngine, never()).search(anyString());
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
        verify(recipeAgentOrchestrator, never()).handle(any(), any(), any());
    }

    // 제외 요청한 재료가 재료 목록이나 조리 단계로 다시 나타나면 안 됩니다.
    @Test
    void excludedIngredientDoesNotReturnAsRecipeIngredientOrCookingStep() throws Exception {
        ChatSession chatSession = new ChatSession();
        chatSession.setId(10L);
        chatSession.setUserId(1L);
        ChatDto.Request request = new ChatDto.Request();
        request.setSessionId(10L);
        request.setMessage("양파 없는 다른 볶음밥 레시피로 바꿔줘");

        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(chatSessionRepository.findByIdAndUserId(10L, 1L)).thenReturn(Optional.of(chatSession));
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.empty());
        when(recipeWorkSessionService.find(1L, 10L)).thenReturn(Optional.of(RecipeWorkSessionDTO.builder()
                .userId(1L)
                .chatSessionId(10L)
                .lastRecommendation("""
                        채소 볶음밥 레시피입니다.

                        채소를 볶아 만드는 한 끼입니다.

                        조리 시간: 15분 / 열량: 320kcal / 난이도: 1

                        [재료]
                        - 밥 1공기
                        - 양파 1/2개
                        - 당근 30g

                        [조리 순서]
                        1. 양파와 당근을 잘게 썹니다.
                        2. 팬에 양파와 당근을 볶습니다.
                        3. 밥을 넣고 고르게 볶습니다.
                        """)
                .build()));

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getRecipe()).isNotNull();
        assertThat(response.getRecipe().getIngredients()).noneMatch(value -> value.contains("양파"));
        assertThat(response.getRecipe().getSteps()).noneMatch(value -> value.contains("양파"));
        // 재료를 뺀 다른 버전도 VARIANT 카드로 저장합니다.
        assertCardPersisted(response, RecipeCardProvenance.VARIANT);
        assertThat(response.getReply()).doesNotContain("양파 1/2개", "양파와 당근", "팬에 양파");
    }

    // 불을 쓰지 않는 디저트에는 불 조절 팁이 붙으면 안 됩니다.
    @Test
    void noHeatDessertDoesNotReceiveFireControlTips() {
        Recipe recipe = new Recipe();
        recipe.setTitle("수박화채");
        recipe.setIngredients(List.of("수박 1/2개", "얼음 适量"));
        recipe.setSteps(List.of(
                "수박은 껍질을 제거하고 먹기 좋은 크기로 썰어줍니다.",
                "얼음을 넣고 잘 섞어줍니다."));

        List<String> steps = ReflectionTestUtils.invokeMethod(chatService, "beginnerFriendlySteps", recipe);
        List<String> ingredients = ReflectionTestUtils.invokeMethod(chatService, "cleanRecipeValues", recipe.getIngredients());

        String joinedSteps = String.join(" ", steps);
        assertThat(joinedSteps)
                .doesNotContain("센불", "중불", "약불", "끓", "타는 냄새")
                .contains("과일 크기는 한입 크기")
                .contains("얼음은 먹기 직전");
        assertThat(ingredients).contains("얼음 적당량");
    }

    // 생성된 무가열 디저트 답변에서 LLM이 넣은 가열 관련 문구를 제거해야 합니다.
    @Test
    void generatedNoHeatDessertReplyRemovesLlmHeatArtifacts() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("수박화채 레시피 알려줘");

        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        when(recipeNormalizer.normalize(anyString())).thenReturn("수박화채");
        when(recipeRepository.findByTitleContaining(anyString())).thenReturn(List.of());
        when(searchCacheRepository.findByQuery("수박화채")).thenReturn(Optional.empty());
        when(searchEngine.search("수박화채")).thenReturn(Mono.just(new SearchEngine.SearchResponse(
                SearchEngine.SearchStatus.SUCCESS,
                List.of(new SearchEngine.SearchResult(
                        "수박화채 레시피",
                        "https://example.com/watermelon",
                        "수박, 블루베리, 얼음을 넣어 차갑게 섞는 수박화채 레시피입니다.")),
                "test")));
        when(recipeGenerationClient.generate(any(RecipeGenerationRequest.class))).thenReturn(Mono.just(new GeneratedRecipeDraft(
                "수박화채",
                "시원하고 달콤한 여름 디저트입니다.",
                2,
                10,
                80,
                1,
                List.of(
                        new GeneratedIngredient("수박", 0.5, "개", null),
                        new GeneratedIngredient("블루베리", "50g"),
                        new GeneratedIngredient("얼음 적당량", null, "약간", null)),
                List.of(
                        new GeneratedCookingStep(1, "수박은 껍질을 제거하고 과일 크기는 한입 크기로 썰어줍니다", "무가열", null, "한입 크기", "물기가 많으면 키친타월로 살짝 눌러주세요", List.of("수박")),
                        new GeneratedCookingStep(2, "큰 볼에 수박과 블루베리를 담습니다", "무가열", null, "고르게 담긴 상태", "과일이 으깨지지 않게 살살 다루세요", List.of("수박", "블루베리")),
                        new GeneratedCookingStep(3, "얼음을 넣고 가볍게 섞어줍니다", "무가열", null, "차갑게 섞인 상태", "얼음은 먹기 직전에 넣어야 맛이 묽어지지 않습니다", List.of("얼음 적당량"))),
                List.of())));
        when(recipeValidator.validateStructured(any(Recipe.class), anyString(), anyString(), any(GeneratedRecipeDraft.class)))
                .thenReturn(new RecipeValidator.ValidationResult(
                        true,
                        true,
                        false,
                        1.0,
                        3,
                        3,
                        false,
                        List.of(),
                        List.of()));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getReply())
                .contains("얼음 적당량")
                .contains("과일 크기는 한입 크기")
                .contains("얼음은 먹기 직전")
                .doesNotContain("센불", "중불", "약불", "끓", "타는 냄새", "국물이 너무 졸면");
        assertThat(response.getRecipe()).isNotNull();
        assertThat(response.getRecipe().getSteps())
                .allSatisfy(step -> assertThat(step)
                        .doesNotContain("센불", "중불", "약불", "타는 냄새"));
        verify(chatReplyWriter, never()).saveWithCard(any(), any(), any());
        assertThat(response.getRecipe().getCardId()).isNull();
    }

    // 내부 DB 레시피를 근거로 해도 구조화 정확도 검증 파이프라인을 똑같이 거쳐야 합니다.
    @Test
    void trustedDatabaseRecipeAlsoPassesStructuredAccuracyPipeline() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("김치찌개 레시피 알려줘");

        Recipe trusted = new Recipe();
        trusted.setId(91L);
        trusted.setTitle("김치찌개");
        trusted.setDescription("김치와 돼지고기를 충분히 끓이는 찌개입니다.");
        trusted.setIngredients(List.of("김치 200g", "돼지고기 150g", "두부 0.5모", "물 500ml"));
        trusted.setSteps(List.of(
                "김치와 돼지고기를 5분 볶습니다.",
                "물을 붓고 돼지고기가 중심까지 익도록 15분 끓입니다.",
                "두부를 넣고 3분 더 끓입니다."));
        trusted.setCookingTime(25);
        trusted.setDifficulty(1);

        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        when(recipeNormalizer.normalize(anyString())).thenReturn("김치찌개");
        when(recipeRepository.findByTitleContaining(anyString())).thenReturn(List.of(trusted));
        when(recipeGenerationClient.generate(any(RecipeGenerationRequest.class))).thenReturn(Mono.just(new GeneratedRecipeDraft(
                "김치찌개",
                "김치와 돼지고기를 충분히 끓이는 찌개입니다.",
                2,
                25,
                null,
                1,
                List.of(
                        new GeneratedIngredient("김치", "200g"),
                        new GeneratedIngredient("돼지고기", "150g"),
                        new GeneratedIngredient("두부", "0.5모"),
                        new GeneratedIngredient("물", "500ml")),
                List.of(
                        new GeneratedCookingStep(1, "김치와 돼지고기를 볶습니다", "중불", 5, "돼지고기 겉면이 익은 상태", "타면 물을 조금 넣으세요", List.of("김치", "돼지고기")),
                        new GeneratedCookingStep(2, "물을 붓고 끓입니다", "중불", 15, "돼지고기가 중심까지 익고 김치가 부드러운 상태", "국물이 졸면 물을 보충하세요", List.of("물", "김치", "돼지고기")),
                        new GeneratedCookingStep(3, "두부를 넣고 더 끓입니다", "중약불", 3, "두부가 속까지 따뜻한 상태", "두부가 부서지지 않게 젓지 마세요", List.of("두부"))),
                List.of())));
        when(recipeValidator.validateStructured(any(Recipe.class), anyString(), anyString(), any(GeneratedRecipeDraft.class)))
                .thenReturn(new RecipeValidator.ValidationResult(
                        true, true, false, 1.0, 3, 3, false, List.of(), List.of()));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getReply()).contains("김치찌개 2인분 레시피입니다.");
        ArgumentCaptor<RecipeGenerationRequest> captor = ArgumentCaptor.forClass(RecipeGenerationRequest.class);
        verify(recipeGenerationClient).generate(captor.capture());
        assertThat(captor.getValue().trustedRecipes()).containsExactly(trusted);
        assertThat(captor.getValue().searchContext())
                .contains("근거 유형: 검증된 내부 레시피")
                .contains("돼지고기 150g");
        verify(searchEngine, never()).search(anyString());
    }

    // "레시피"라는 단어가 없어도 승인 레시피 이름 + 조정 요청이면 승인 레시피 경로로 가야 합니다.
    @Test
    void approvedRecipeWithAdjustmentRoutesWithoutExplicitRecipeKeyword() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("김치찌개 2인분 불닭 정도로 알려줘");

        Recipe approved = new Recipe();
        approved.setId(92L);
        approved.setTitle("김치찌개");
        approved.setDescription("승인 김치찌개");
        approved.setIngredients(List.of("김치 300g", "청양고추 20g"));
        approved.setSteps(List.of("김치와 청양고추를 넣고 끓인다."));
        approved.setBaseServings(2);
        approved.setCookingTime(40);
        approved.setCalories(360);
        approved.setCaloriesPerServing(360);
        approved.setDifficulty(2);

        when(chatIntentClassifier.classify(anyString()))
                .thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(recipeNormalizer.normalize(request.getMessage())).thenReturn("김치찌개");
        when(approvedRecipeService.findApprovedMatch(request.getMessage()))
                .thenReturn(Optional.of(approved));
        when(approvedRecipeService.parseAdjustment(request.getMessage()))
                .thenReturn(Optional.of(new ApprovedRecipeService.AdjustmentRequest(
                        2, ApprovedRecipeService.SpiceLevel.EXTREME)));
        when(approvedRecipeService.renderApprovedRecipe(eq(approved), eq(request.getMessage())))
                .thenReturn(new ApprovedRecipeService.RenderedRecipe(
                        approved,
                        "승인 김치찌개 불닭맛 응답",
                        2,
                        ApprovedRecipeService.SpiceLevel.EXTREME,
                        2,
                        List.of(new ApprovedRecipeCatalogDefinition.SourceDefinition(
                                "recipe", "Maangchi - Kimchi stew", "https://www.maangchi.com/recipe/kimchi-jjigae", "2026-08-01"))));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getReply()).isEqualTo("승인 김치찌개 불닭맛 응답");
        assertThat(response.getRecipe()).isNotNull();
        assertThat(response.getRecipe().getServings()).isEqualTo(2);
        assertThat(response.getRecipe().getCaloriesPerServing()).isEqualTo(360);
        // 승인 레시피 카드에는 검증 출처를 링크로 담습니다(사람이 검토한 출처).
        assertThat(response.getRecipe().getSources()).singleElement().satisfies(source -> {
            assertThat(source.getTitle()).isEqualTo("Maangchi - Kimchi stew");
            assertThat(source.getUrl()).isEqualTo("https://www.maangchi.com/recipe/kimchi-jjigae");
            assertThat(source.isReviewed()).isTrue();
        });
        verify(llmService, never()).getChatResponse(any(LlmService.Task.class), anyString(), any());
        verify(recipeAgentOrchestrator, never()).handle(any(), any(), any());
        // 게스트는 대화방이 없으므로 카드를 저장하지 않고 cardId도 없습니다.
        verify(chatReplyWriter, never()).saveWithCard(any(), any(), any());
        assertThat(response.getRecipe().getCardId()).isNull();
    }

    // 요청과 무관한 웹 검색 결과는 레시피 생성 전에 거부해야 합니다.
    @Test
    void irrelevantWebSearchResultIsRejectedBeforeRecipeGeneration() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("김치찌개 레시피 알려줘");

        stubRecipeRequest("김치찌개");
        when(searchCacheRepository.findByQuery("김치찌개")).thenReturn(Optional.empty());
        when(searchEngine.search("김치찌개")).thenReturn(Mono.just(new SearchEngine.SearchResponse(
                SearchEngine.SearchStatus.SUCCESS,
                List.of(new SearchEngine.SearchResult(
                        "휴대전화 할인 행사",
                        "https://example.com/phone-sale",
                        "최신 휴대전화의 가격과 할인 정보를 안내합니다.")),
                "test")));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getReply()).contains("신뢰할 수 있는 레시피 정보를 찾지 못했습니다");
        verify(recipeGenerationClient, never()).generate(any());
    }

    // 식약처 공식 레시피 검색 결과가 있으면 일반 웹 검색보다 우선해야 합니다.
    @Test
    void officialRecipeSearchIsPreferredOverGeneralWebSearch() {
        SearchEngine.SearchResponse official = new SearchEngine.SearchResponse(
                SearchEngine.SearchStatus.SUCCESS,
                List.of(new SearchEngine.SearchResult(
                        "김치찌개 공식 레시피",
                        "https://www.foodsafetykorea.go.kr/recipe",
                        "재료: 김치 200g\n조리 단계 1: 김치를 볶는다.")),
                "식품의약품안전처 레시피 DB");
        when(mfdsRecipeSearchClient.search("김치찌개")).thenReturn(Mono.just(official));

        Mono<SearchEngine.SearchResponse> responseMono = ReflectionTestUtils.invokeMethod(
                chatService,
                "searchOfficialThenWeb",
                "김치찌개");

        assertThat(responseMono).isNotNull();
        assertThat(responseMono.block()).isEqualTo(official);
        verify(searchEngine, never()).search(anyString());
    }

    // "내일 저장" 요청의 날짜는 주입한 Clock 기준으로 계산해야 합니다.
    @Test
    void saveCurrentRecommendationUsesConfiguredClockForTomorrowMealDate() {
        ChatSession chatSession = new ChatSession();
        chatSession.setId(10L);

        User user = new User();
        user.setId(1L);

        when(recipeWorkSessionService.find(1L, 10L)).thenReturn(Optional.of(RecipeWorkSessionDTO.builder()
                .userId(1L)
                .chatSessionId(10L)
                .lastRecommendation("""
                        토마토 샐러드 레시피입니다. 내일 아침 식사에 잘 어울려요.

                        조리 시간: 10분 / 열량: 120kcal / 난이도: 1
                        """)
                .build()));
        when(userRepository.findById(1L)).thenReturn(Optional.of(user));

        Optional<ChatDto.Response> response = chatService.saveCurrentRecommendation(
                1L,
                chatSession,
                "내일 점심 식단으로 저장해줘");

        ArgumentCaptor<MealLogDTO> captor = ArgumentCaptor.forClass(MealLogDTO.class);
        verify(mealLogService).saveOrUpdateMealLog(any(User.class), captor.capture());
        assertThat(captor.getValue().getRecordDate()).isEqualTo(LocalDate.of(2026, 7, 7));
        assertThat(captor.getValue().getBreakfast()).isNull();
        assertThat(captor.getValue().getLunch()).isNotBlank();
        assertThat(response).isPresent();
        assertThat(response.get().getReply()).contains("2026-07-07", "점심 식단");
    }

    // "근거 없음" 캐시 만료는 주입한 Clock 기준으로 판단해야 합니다.
    @Test
    void negativeRecipeSearchCacheExpiresUsingConfiguredClock() {
        ReflectionTestUtils.setField(recipeEvidenceService, "negativeCacheDays", 1);

        SearchCache cache = new SearchCache();
        cache.setQuery("미등록요리");
        cache.setFound(false);
        cache.setCreatedAt(LocalDateTime.of(2026, 7, 5, 0, 30));

        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("미등록요리 레시피 알려줘");

        stubRecipeRequest("미등록요리");
        when(searchCacheRepository.findByQuery("미등록요리")).thenReturn(Optional.of(cache));
        when(searchEngine.search("미등록요리")).thenReturn(Mono.just(new SearchEngine.SearchResponse(
                SearchEngine.SearchStatus.EMPTY,
                List.of(),
                "test")));

        ChatDto.Response response = chatService.processChat(Optional.empty(), request).block();

        assertThat(response).isNotNull();
        assertThat(response.getReply()).contains("신뢰할 수 있는 레시피 정보를 찾지 못했습니다");
        verify(searchCacheRepository, times(2)).deleteByQuery("미등록요리");
        verify(searchEngine).search("미등록요리");
    }

    // 생성 레시피가 자동으로 승인 카탈로그에 올라가면 안 됩니다.
    @Test
    void generatedRecipeIsNotAutomaticallyPromotedToApprovedCatalog() {
        Recipe recipe = new Recipe();
        recipe.setTitle("토마토 샐러드");

        ReflectionTestUtils.invokeMethod(chatService, "saveToRecipeDbSafely", recipe);

        verify(recipeRepository, never()).save(any(Recipe.class));
    }

    // 레시피 요청 의도와 정규화 결과를 Mock으로 설정하는 도우미입니다.
    private void stubRecipeRequest(String normalizedTitle) {
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        when(recipeNormalizer.normalize(anyString())).thenReturn(normalizedTitle);
        when(recipeRepository.findByTitleContaining(anyString())).thenReturn(List.of());
        when(llmService.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just("LLM should not be called"));
    }

    // 성공적인 웹 검색 결과를 Mock으로 설정하는 도우미입니다.
    private void stubSuccessfulRecipeSearch(String normalizedTitle) {
        when(searchCacheRepository.findByQuery(normalizedTitle)).thenReturn(Optional.empty());
        when(searchEngine.search(normalizedTitle)).thenReturn(Mono.just(new SearchEngine.SearchResponse(
                SearchEngine.SearchStatus.SUCCESS,
                List.of(new SearchEngine.SearchResult(
                        normalizedTitle + " 레시피",
                        "https://example.com/recipe",
                        normalizedTitle + " 재료와 조리 순서 근거입니다.")),
                "test")));
    }

    // 카드가 있는 답변은 ChatReplyWriter로 메시지와 카드를 함께 저장하고, 응답 카드에 같은 cardId를 넣어야 합니다.
    // 저장한 카드 JSON은 응답으로 보낸 카드와 같아야 합니다(cardId만 저장 뒤에 붙음).
    private ChatReplyWriter.PreparedCard assertCardPersisted(ChatDto.Response response, RecipeCardProvenance provenance)
            throws Exception {
        org.mockito.ArgumentCaptor<ChatReplyWriter.PreparedCard> captor =
                org.mockito.ArgumentCaptor.forClass(ChatReplyWriter.PreparedCard.class);
        verify(chatReplyWriter).saveWithCard(any(), eq(response.getReply()), captor.capture());
        ChatReplyWriter.PreparedCard prepared = captor.getValue();
        assertThat(prepared.provenance()).isEqualTo(provenance);
        assertThat(response.getRecipe().getCardId()).isEqualTo(prepared.publicId());
        ChatDto.RecipeCard stored = cardMapper.readValue(prepared.cardJson(), ChatDto.RecipeCard.class);
        stored.setCardId(prepared.publicId());
        assertThat(cardMapper.writeValueAsString(stored)).isEqualTo(cardMapper.writeValueAsString(response.getRecipe()));
        return prepared;
    }

    // 로그인 사용자의 AI 생성 카드: 웹 검색 결과는 RETRIEVED(검색 근거)로만 남기고 카드에 출처로 붙이지 않습니다.
    @Test
    void loggedInGeneratedRecipeKeepsSearchResultsAsRetrievedOnly() throws Exception {
        ChatSession chatSession = new ChatSession();
        chatSession.setId(10L);
        chatSession.setUserId(1L);
        ChatDto.Request request = new ChatDto.Request();
        request.setSessionId(10L);
        request.setMessage("수박화채 레시피 알려줘");

        when(chatSessionRepository.findByIdAndUserId(10L, 1L)).thenReturn(Optional.of(chatSession));
        when(chatMessageRepository.findTop12BySessionOrderByCreatedAtDescIdDesc(chatSession)).thenReturn(List.of());
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.empty());
        when(healthCheckupRepository.findTopByUserIdOrderByCheckupDateDescIdDesc(1L)).thenReturn(Optional.empty());
        when(recipeWorkSessionService.find(1L, 10L)).thenReturn(Optional.empty());
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        when(recipeNormalizer.normalize(anyString())).thenReturn("수박화채");
        when(recipeRepository.findByTitleContaining(anyString())).thenReturn(List.of());
        when(searchCacheRepository.findByQuery("수박화채")).thenReturn(Optional.empty());
        when(searchEngine.search("수박화채")).thenReturn(Mono.just(new SearchEngine.SearchResponse(
                SearchEngine.SearchStatus.SUCCESS,
                List.of(new SearchEngine.SearchResult(
                        "수박화채 레시피",
                        "https://example.com/watermelon?utm_source=x&access_token=secret#top",
                        "수박, 블루베리, 얼음을 넣어 차갑게 섞는 수박화채 레시피입니다.")),
                "test")));
        when(recipeGenerationClient.generate(any(RecipeGenerationRequest.class))).thenReturn(Mono.just(new GeneratedRecipeDraft(
                "수박화채",
                "시원하고 달콤한 여름 디저트입니다.",
                2,
                10,
                80,
                1,
                List.of(
                        new GeneratedIngredient("수박", 0.5, "개", null),
                        new GeneratedIngredient("블루베리", "50g")),
                List.of(
                        new GeneratedCookingStep(1, "수박을 한입 크기로 썰어줍니다", "무가열", null, "한입 크기", null, List.of("수박")),
                        new GeneratedCookingStep(2, "수박과 블루베리를 담습니다", "무가열", null, "고르게 담긴 상태", null, List.of("수박", "블루베리"))),
                List.of())));
        when(recipeValidator.validateStructured(any(Recipe.class), anyString(), anyString(), any(GeneratedRecipeDraft.class)))
                .thenReturn(new RecipeValidator.ValidationResult(true, true, false, 1.0, 2, 2, false, List.of(), List.of()));

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response.getRecipe()).isNotNull();
        assertThat(response.getRecipe().getSources()).isEmpty();
        ChatReplyWriter.PreparedCard prepared = assertCardPersisted(response, RecipeCardProvenance.AI_FROM_WEB_SEARCH);
        com.fasterxml.jackson.databind.JsonNode sources = cardMapper.readTree(prepared.sourcesJson());
        assertThat(sources).hasSize(1);
        assertThat(sources.get(0).get("role").asText()).isEqualTo("RETRIEVED");
        assertThat(sources.get(0).get("provider").asText()).isEqualTo("test");
        // 토큰으로 보이는 파라미터와 # 뒤 조각은 지우고, 나머지 파라미터는 남깁니다.
        assertThat(sources.get(0).get("url").asText()).isEqualTo("https://example.com/watermelon?utm_source=x");
    }

    // 로그인 사용자의 승인 레시피: 카드를 먼저 만든 뒤 저장하므로 저장한 카드와 응답 카드가 같고, 출처는 REGISTERED입니다.
    @Test
    void loggedInApprovedRecipeSavesSameCardAsResponse() throws Exception {
        ChatSession chatSession = new ChatSession();
        chatSession.setId(10L);
        chatSession.setUserId(1L);
        ChatDto.Request request = new ChatDto.Request();
        request.setSessionId(10L);
        request.setMessage("김치찌개 레시피 알려줘");
        Recipe approved = new Recipe();
        approved.setId(92L);
        approved.setTitle("김치찌개");
        approved.setDescription("승인 김치찌개");
        approved.setIngredients(List.of("김치 300g", "돼지고기 150g"));
        approved.setSteps(List.of("김치와 돼지고기를 볶고 물을 넣어 끓인다."));
        approved.setBaseServings(2);
        approved.setCaloriesPerServing(360);

        when(chatSessionRepository.findByIdAndUserId(10L, 1L)).thenReturn(Optional.of(chatSession));
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.empty());
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.RECIPE_REQUEST);
        when(recipeNormalizer.normalize(anyString())).thenReturn("김치찌개");
        when(approvedRecipeService.findApprovedMatch(request.getMessage())).thenReturn(Optional.of(approved));
        when(approvedRecipeService.renderApprovedRecipe(eq(approved), eq(request.getMessage())))
                .thenReturn(new ApprovedRecipeService.RenderedRecipe(
                        approved, "승인 김치찌개 응답", 2, ApprovedRecipeService.SpiceLevel.NORMAL, 2,
                        List.of(new ApprovedRecipeCatalogDefinition.SourceDefinition(
                                "recipe", "Maangchi - Kimchi stew", "https://www.maangchi.com/recipe/kimchi-jjigae", "2026-08-01"))));

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        ChatReplyWriter.PreparedCard prepared = assertCardPersisted(response, RecipeCardProvenance.APPROVED_CATALOG);
        com.fasterxml.jackson.databind.JsonNode sources = cardMapper.readTree(prepared.sourcesJson());
        assertThat(sources).singleElement().satisfies(source -> {
            assertThat(source.get("role").asText()).isEqualTo("REGISTERED");
            assertThat(source.get("url").asText()).isEqualTo("https://www.maangchi.com/recipe/kimchi-jjigae");
        });
        // 사용자 메시지는 따로 저장되고, 모델 답변은 ChatReplyWriter가 저장합니다(chatMessageRepository로 두 번 저장하지 않음).
        verify(chatMessageRepository, times(1)).save(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void approvedAdjustmentPersistsOnlyAfterAllergyCheck(boolean hasConflict) throws Exception {
        ChatDto.Request request = editFollowUp("4인분으로 바꿔줘", hasConflict ? List.of("돼지고기") : List.of());
        Recipe recipe = new Recipe();
        recipe.setId(92L);
        recipe.setTitle("김치찌개");
        recipe.setIngredients(List.of("김치 600g", "돼지고기 300g"));
        recipe.setSteps(List.of("김치와 돼지고기를 볶고 끓인다."));
        recipe.setBaseServings(4);
        when(recipeWorkSessionService.find(1L, 10L)).thenReturn(Optional.of(RecipeWorkSessionDTO.builder()
                .userId(1L).chatSessionId(10L).recipeId(92L).recipeVersion(2).servings(2)
                .spiceLevel("NORMAL").build()));
        when(approvedRecipeService.parseAdjustment(request.getMessage())).thenReturn(Optional.of(
                new ApprovedRecipeService.AdjustmentRequest(4, null)));
        when(approvedRecipeService.renderApprovedRecipe(92L, 2, 4, ApprovedRecipeService.SpiceLevel.NORMAL))
                .thenReturn(new ApprovedRecipeService.RenderedRecipe(recipe, "4인분 김치찌개", 4,
                        ApprovedRecipeService.SpiceLevel.NORMAL, 2,
                        List.of(new ApprovedRecipeCatalogDefinition.SourceDefinition(
                                "recipe", "승인 출처", "https://example.com/approved", "2026-08-01"))));

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        if (hasConflict) {
            assertThat(response.getRecipe()).isNull();
            assertThat(response.getReply()).contains("돼지고기", "알레르기");
            verify(recipeWorkSessionService, never()).saveApprovedRecommendation(
                    1L, 10L, "4인분 김치찌개", 92L, 2, 4, ApprovedRecipeService.SpiceLevel.NORMAL);
            return;
        }
        ChatReplyWriter.PreparedCard prepared = assertCardPersisted(response, RecipeCardProvenance.APPROVED_CATALOG);
        assertThat(response.getRecipe().getServings()).isEqualTo(4);
        assertThat(cardMapper.readTree(prepared.sourcesJson()).get(0).get("role").asText()).isEqualTo("REGISTERED");
        verify(recipeWorkSessionService).saveApprovedRecommendation(1L, 10L, "4인분 김치찌개", 92L, 2, 4,
                ApprovedRecipeService.SpiceLevel.NORMAL);
        verify(chatMessageRepository, times(1)).save(any());
        verify(recipeGenerationClient, never()).generate(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void approvedAdjustmentAfterRestartUsesSavedVersionAndSpiceAndStillChecksAllergies(boolean hasConflict) throws Exception {
        ChatDto.Request request = editFollowUp("3인분으로 바꿔줘", List.of());
        var stored = storedRecipeAfterRestart();
        stored.setProvenance(RecipeCardProvenance.APPROVED_CATALOG);
        stored.setApprovedVersion(7);
        stored.setApprovedSpice("MILD");
        if (hasConflict) {
            HealthProfile profile = new HealthProfile();
            profile.setUserId(1L);
            profile.setAllergies(List.of("돼지고기"));
            when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.of(profile));
        }
        Recipe recipe = new Recipe();
        recipe.setId(92L);
        recipe.setTitle("김치찌개");
        recipe.setIngredients(List.of("김치 450g", "돼지고기 300g"));
        recipe.setSteps(List.of("김치와 돼지고기를 볶고 끓인다."));
        recipe.setBaseServings(3);
        if (!hasConflict) {
            HealthProfile profile = new HealthProfile();
            profile.setUserId(1L);
            profile.setChronicConditions(List.of("고혈압"));
            profile.setMedications(List.of("와파린"));
            when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.of(profile));
        }
        var mild = ApprovedRecipeService.SpiceLevel.MILD;
        when(approvedRecipeService.parseAdjustment(request.getMessage())).thenReturn(Optional.of(
                new ApprovedRecipeService.AdjustmentRequest(3, null)));
        when(approvedRecipeService.renderApprovedRecipe(92L, 7, 3, mild)).thenReturn(
                new ApprovedRecipeService.RenderedRecipe(recipe, "순한 김치찌개 3인분", 3, mild, 7, List.of()));

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        verify(approvedRecipeService).renderApprovedRecipe(92L, 7, 3, mild);
        verify(recipeGenerationClient, never()).generate(any());
        if (hasConflict) {
            assertThat(response.getRecipe()).isNull();
            assertThat(response.getReply()).contains("돼지고기", "알레르기");
            verify(chatReplyWriter, never()).saveWithCard(any(), any(), any());
            return;
        }
        ChatReplyWriter.PreparedCard prepared = assertCardPersisted(response, RecipeCardProvenance.APPROVED_CATALOG);
        assertThat(response.getRecipe().getServings()).isEqualTo(3);
        assertThat(prepared.approvedVersion()).isEqualTo(7);
        assertThat(prepared.approvedSpice()).isEqualTo("MILD");
        // 인분만 바꾼 카드에도 건강 주의가 남고, 반영 내역은 응답에만 담겨 저장되지 않습니다.
        assertThat(response.getRecipe().getSafetyNotes()).anyMatch(note -> note.contains("혈압"));
        assertThat(response.getPersonalization().items()).contains(
                new ChatDto.BasisItem("chronicConditions", List.of("고혈압"), ChatDto.BasisUse.COMPARED),
                new ChatDto.BasisItem("medications", List.of("와파린"), ChatDto.BasisUse.NOT_USED));
        assertThat(prepared.cardJson()).doesNotContain("와파린", "personalization");
    }

    @Test
    void agentCardPersistsPrimaryAndComparedSources() throws Exception {
        ChatDto.Request request = editFollowUp("양파 빼줘", List.of());
        when(recipeWorkSessionService.find(1L, 10L)).thenReturn(Optional.of(RecipeWorkSessionDTO.builder()
                .userId(1L).chatSessionId(10L).agentSession(Map.of("originalRecipe", Map.of("title", "김치찌개")))
                .build()));
        ReflectionTestUtils.setField(chatService, "recipeAgentEnabled", true);
        ChatDto.Response agentResponse = new ChatDto.Response(10L, "Agent 레시피", true, false);
        ChatDto.RecipeCard card = new ChatDto.RecipeCard();
        card.setTitle("김치찌개");
        card.setSources(List.of(new ChatDto.SourceLink("원본", "https://example.com/primary", false),
                new ChatDto.SourceLink("비교", "https://example.com/compared", false)));
        agentResponse.setRecipe(card);
        when(recipeAgentOrchestrator.handle(eq(1L), eq(10L), any(), any())).thenReturn(Mono.just(agentResponse));

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        ChatReplyWriter.PreparedCard prepared = assertCardPersisted(response, RecipeCardProvenance.WEB_EXTRACTED);
        assertThat(cardMapper.readTree(prepared.sourcesJson())).extracting(item -> item.get("role").asText())
                .containsExactly("PRIMARY", "COMPARED");
        verify(chatMessageRepository, times(1)).save(any());
        verify(recipeGenerationClient, never()).generate(any());
    }

    @Test
    void followUpGenerationFailureKeepsExistingGeneralChatFallback() {
        ChatDto.Request request = editFollowUp("양파 빼줘", List.of());
        when(recipeWorkSessionService.saveRecommendation(any(), any(), anyString()))
                .thenThrow(new IllegalStateException("cannot prepare follow-up"));
        when(llmService.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just("일반 대화 응답"));

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response.getReply()).isEqualTo("일반 대화 응답");
        verify(llmService, times(1)).getChatResponse(any(LlmService.Task.class), anyString(), any());
        verify(chatReplyWriter, never()).saveWithCard(any(), any(), any());
    }

    @Test
    void greetingStreamsEligibleSentencesAndReturnsTheCanonicalReply() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("안녕하세요!");
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(llmService.streamConversation(anyString(), any(), any())).thenAnswer(call -> Mono.fromSupplier(() -> {
            Consumer<String> onText = call.getArgument(2);
            onText.accept("안녕하세요. 반가");
            return "안녕하세요. 반가워요.";
        }));
        List<String> deltas = new java.util.ArrayList<>();

        ChatDto.Response response = chatService.processChat(Optional.empty(), request, deltas::add).block();

        assertThat(deltas).containsExactly("안녕하세요.");
        assertThat(response.getReply()).isEqualTo("안녕하세요. 반가워요.");
    }

    @Test
    void ambiguousCookingQuestionCannotStreamANonRecipeIntentAnswerBeforeChecks() {
        ChatDto.Request request = new ChatDto.Request();
        request.setMessage("남은 소스로 뭘 하지?");
        when(chatIntentClassifier.classify(anyString())).thenReturn(ChatIntentClassifier.ChatIntent.GENERAL_CHAT);
        when(llmService.getChatResponse(eq(LlmService.Task.CONVERSATION), anyString(), any()))
                .thenReturn(Mono.just("[재료]\n간장 2큰술\n[조리 순서]\n1. 간장을 끓여요."));
        List<String> deltas = new java.util.ArrayList<>();

        ChatDto.Response response = chatService.processChat(Optional.empty(), request, deltas::add).block();

        assertThat(deltas).isEmpty();
        assertThat(response.getReply()).doesNotContain("간장을 끓여요.");
        verify(llmService, never()).streamConversation(anyString(), any(), any());
    }

    // 카드가 없는 일반 대화는 지금처럼 메시지만 저장하고 카드 저장을 쓰지 않습니다.
    @Test
    void generalChatWithoutCardDoesNotUseCardWriter() {
        ChatDto.Request request = editFollowUp("오늘 날씨에 어울리는 음료가 뭐가 있을까?", List.of());
        when(llmService.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just("따뜻한 보리차를 추천해요."));

        ChatDto.Response response = chatService.processChat(Optional.of(1L), request).block();

        assertThat(response.getRecipe()).isNull();
        verify(chatReplyWriter, never()).saveWithCard(any(), any(), any());
        verify(chatMessageRepository, times(2)).save(any());
    }
}
