package com.salus.healthytable.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.salus.healthytable.domain.ChatRecipeCard;
import com.salus.healthytable.domain.ChatSession;
import com.salus.healthytable.domain.Recipe;
import com.salus.healthytable.domain.RecipeCardProvenance;
import com.salus.healthytable.domain.RecipeCookingFeedback;
import com.salus.healthytable.domain.RecipeCookingFeedback.QuantityOperation;
import com.salus.healthytable.dto.ChatDto;
import com.salus.healthytable.repository.ChatRecipeCardRepository;
import com.salus.healthytable.repository.RecipeCookingFeedbackRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RecipeContinuityServiceTest {
    private final LlmService llm = mock(LlmService.class);
    private final ChatRecipeCardRepository cards = mock(ChatRecipeCardRepository.class);
    private final RecipeCookingFeedbackRepository feedback = mock(RecipeCookingFeedbackRepository.class);
    private final RecipeCookingFeedbackWriter writer = mock(RecipeCookingFeedbackWriter.class);
    private final ChatSessionService messages = mock(ChatSessionService.class);
    private final ChatRecipeCardService cardService = mock(ChatRecipeCardService.class);
    private final ApprovedRecipeService approved = mock(ApprovedRecipeService.class);
    private final ChatSafetyContextService safety = mock(ChatSafetyContextService.class);
    private final RecipeResponseSanitizer sanitizer = mock(RecipeResponseSanitizer.class);
    private final ChatSession session = new ChatSession();
    private final ChatDto.Request request = new ChatDto.Request();
    private final ChatSafetyContextService.SafetyContext context = new ChatSafetyContextService.SafetyContext(
            List.of("땅콩"), List.of(), List.of(), List.of(), List.of(), true);
    private final RecipeContinuityService service = new RecipeContinuityService(llm, cards, feedback, writer,
            messages, cardService, approved, safety, sanitizer, new ObjectMapper().findAndRegisterModules(),
            Clock.fixed(Instant.parse("2026-11-27T16:00:00Z"), ZoneId.of("Asia/Seoul")));
    private final ChatRecipeCard originCard = new ChatRecipeCard();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "enabled", true);
        session.setId(10L);
        session.setUserId(20L);
        var card = originCard;
        card.setId(30L);
        card.setUserId(20L);
        card.setChatSessionId(10L);
        card.setApprovedSpice("NORMAL");
        card.setApprovedVersion(4);
        card.setProvenance(RecipeCardProvenance.APPROVED_CATALOG);
        card.setCardJson("{\"id\":5,\"servings\":2,\"title\":\"김치찌개\"}");
        when(cards.findTop5ByChatSessionIdAndUserIdOrderByIdDesc(10L, 20L)).thenReturn(List.of(card));
        when(approved.renderApprovedRecipe(eq(5L), eq(4), anyInt(), eq(ApprovedRecipeService.SpiceLevel.NORMAL)))
                .thenAnswer(call -> {
                    var recipe = new Recipe();
                    recipe.setTitle("김치찌개");
                    recipe.setIngredients(List.of("김치 200g"));
                    recipe.setSteps(List.of("김치를 끓입니다."));
                    return new ApprovedRecipeService.RenderedRecipe(recipe, "원본", call.getArgument(2),
                            ApprovedRecipeService.SpiceLevel.NORMAL, 4, List.of(), List.of(
                                    new ApprovedRecipeService.RenderedIngredient("김치", new java.math.BigDecimal("200"), "g", "", true),
                                    new ApprovedRecipeService.RenderedIngredient("돼지고기", new java.math.BigDecimal("100"), "g", "", false)));
                });
    }

    @Test
    void disabledContinuityDoesNotCallTheModelOrWriteFeedback() {
        ReflectionTestUtils.setField(service, "enabled", false);
        assertNull(handle("고추 2개 넣어 먹었어"));
        verifyNoInteractions(llm, writer);
    }

    @Test
    void proposesIngredientAndPreferenceWithoutSavingOrGuessingCookedServings() {
        interpretMemoryIntent("BOTH", "담번에도 그 버전!");
        interpret("""
                {"action":"RECORD","cardId":30,"cooked":true,"preferred":true,"cookedOn":"2026-11-27",
                 "operation":"ADD","ingredient":"고추","amount":2,"unit":"개","evidence":"고추 두 개"}
                """);
        when(writer.save(eq(session), anyString(), anyString(), any())).thenReturn(60L);
        var result = handle("고추 두 개 넣어 봤더니 좋더라. 담번에도 그 버전!");
        assertEquals(60L, result.getCookingFeedbackProposalId());
        var entry = ArgumentCaptor.forClass(RecipeCookingFeedback.class);
        verify(writer).save(eq(session), anyString(), anyString(), entry.capture());
        assertEquals(LocalDate.of(2026, 11, 28), entry.getValue().getCookedOn());
        assertTrue(entry.getValue().isPreferred());
        assertFalse(entry.getValue().isConfirmed());
        assertNull(entry.getValue().getCookedServings());
    }

    @Test
    void identicalPhraseCanBeOneTimeOrPreferenceByContext() {
        interpret("{\"action\":\"NONE\"}");
        assertNull(handle("이걸로 알려줘"));
        verifyNoInteractions(writer);
    }

    @Test
    void usesExplicitCalendarDateEvenIfModelMistranscribesDateEvidence() {
        interpretMemoryIntent("REPORT");
        interpret("""
                {"action":"RECORD","cardId":30,"cooked":true,"cookedOn":"2026-11-25","dateEvidence":"2026-11-25",
                 "operation":"ADD","ingredient":"고추","amount":2,"unit":"개","evidence":"고추 2개"}
                """);
        handle("2026-11-27에 고추 2개 넣어 먹었어");
        var entry = ArgumentCaptor.forClass(RecipeCookingFeedback.class);
        verify(writer).save(eq(session), anyString(), anyString(), entry.capture());
        assertEquals(LocalDate.of(2026, 11, 27), entry.getValue().getCookedOn());
    }

    @Test
    void recoversCookingReportWhenTheFirstClassifierMissesIt() {
        interpret("{\"action\":\"NONE\"}");
        interpretMemoryIntent("REPORT");
        when(llm.getChatResponse(eq(LlmService.Task.RECIPE_MEMORY_CHANGE), anyString(), anyList())).thenReturn(Mono.just("""
                {"action":"RECORD","cardId":30,"cooked":true,"preferred":true,
                 "cookedOn":"2026-11-28","dateEvidence":"어제",
                 "operation":"ADD","ingredient":"고추","amount":2,"unit":"개","evidence":"고추 두 개"}
                """));
        when(writer.save(eq(session), anyString(), anyString(), any())).thenReturn(60L);

        var response = handle("어제 고추 두 개 넣고 끓여 먹었어. 평소 레시피에는 이 변경을 넣지 말아 줘.");

        var entry = ArgumentCaptor.forClass(RecipeCookingFeedback.class);
        verify(writer).save(eq(session), anyString(), anyString(), entry.capture());
        assertEquals(60L, response.getCookingFeedbackProposalId());
        assertEquals(LocalDate.of(2026, 11, 27), entry.getValue().getCookedOn());
        assertFalse(entry.getValue().isPreferred());
        assertFalse(entry.getValue().isConfirmed());
    }

    @Test
    void skipsChangeExtractionWhenTheConfirmedIntentIsOneOff() {
        interpret("{\"action\":\"NONE\"}");
        interpretMemoryIntent("ONE_OFF");
        assertNull(handle("오늘만 고추 두 개 넣는 방식으로 보여줘."));
        verify(llm, never()).getChatResponse(eq(LlmService.Task.RECIPE_MEMORY_CHANGE), anyString(), anyList());
        verifyNoInteractions(writer);
    }

    @Test
    void doesNotProposePreferenceForAConditionTheMemberHasNotTried() {
        interpret("""
                {"action":"RECORD","cardId":30,"cooked":false,"preferred":true,
                 "operation":"ADD","ingredient":"고추","amount":2,"unit":"개","evidence":"고추 두 개"}
                """);
        when(llm.getChatResponse(eq(LlmService.Task.RECIPE_MEMORY_INTENT), anyString(), anyList()))
                .thenReturn(Mono.just("{\"cookingRecord\":\"NONE\",\"futureUse\":\"CONDITIONAL\"}"));

        assertNull(handle("고추 두 개 넣어 보고 맛있으면 그때부터 그 버전으로 안내해 줘."));
        verifyNoInteractions(writer);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"앞으로도 고추 두 개 넣어 줘"})
    void doesNotProposeThirdPartyPreferenceWithoutAnActualRequestQuote(String evidence) {
        interpret("{\"action\":\"NONE\"}");
        interpretMemoryIntent("PREFERENCE", evidence);

        assertNull(handle("누나가 고추 두 개 넣고 먹었더니 좋았대. 나는 아직 안 해 봤어."));
        verify(llm, never()).getChatResponse(eq(LlmService.Task.RECIPE_MEMORY_CHANGE), anyString(), anyList());
        verifyNoInteractions(writer);
    }

    @Test
    void keepsTheCookingReportWhenThePreferenceQuoteIsInvented() {
        interpretMemoryIntent("BOTH", "다음에도 고추 넣어 줘");
        interpret("""
                {"action":"RECORD","cardId":30,"cooked":true,"preferred":true,"cookedOn":"2026-11-27","dateEvidence":"어제",
                 "operation":"ADD","ingredient":"고추","amount":2,"unit":"개","evidence":"고추 두 개"}
                """);
        when(writer.save(eq(session), anyString(), anyString(), any())).thenReturn(60L);

        var response = handle("어제 고추 두 개 넣어서 먹었어.");

        var entry = ArgumentCaptor.forClass(RecipeCookingFeedback.class);
        verify(writer).save(eq(session), anyString(), anyString(), entry.capture());
        assertEquals(60L, response.getCookingFeedbackProposalId());
        assertEquals(LocalDate.of(2026, 11, 27), entry.getValue().getCookedOn());
        assertFalse(entry.getValue().isPreferred());
    }

    @Test
    void keepsOnlyPreferenceWhenTheMemberDeclinesRecordingTheirCooking() {
        interpret("""
                {"action":"RECORD","cardId":30,"cooked":true,"preferred":true,
                 "operation":"ADD","ingredient":"고추","amount":2,"unit":"개","evidence":"고추 두 개"}
                """);
        when(llm.getChatResponse(eq(LlmService.Task.RECIPE_MEMORY_INTENT), anyString(), anyList()))
                .thenReturn(Mono.just("""
                        {"cookingRecord":"DECLINED","futureUse":"REQUESTED","futureUseEvidence":"다음에도 적용해 줘."}
                        """));
        when(writer.save(eq(session), anyString(), anyString(), any())).thenReturn(60L);

        var response = handle("고추 두 개 넣어 먹었는데 조리 이력에는 남기지 말고 다음에도 적용해 줘.");

        var entry = ArgumentCaptor.forClass(RecipeCookingFeedback.class);
        verify(writer).save(eq(session), anyString(), anyString(), entry.capture());
        verify(llm, never()).getChatResponse(eq(LlmService.Task.RECIPE_COOKING_REPORT), anyString(), anyList());
        assertEquals(60L, response.getCookingFeedbackProposalId());
        assertNull(entry.getValue().getCookedOn());
        assertTrue(entry.getValue().isPreferred());
        assertFalse(entry.getValue().isConfirmed());
    }

    @Test
    void ignoresLastClassificationWhenUserDidNotRequestServings() {
        interpret("{\"action\":\"LAST\",\"cardId\":30}");
        assertNull(handle("이번엔 고추 2개 넣은 버전으로 알려줘"));
        verifyNoInteractions(writer, cardService);
    }

    @Test
    void rejectsInventedAmountAndForeignCandidate() {
        interpretMemoryIntent("PREFERENCE", "추가하는 걸로 기억해");
        interpret("""
                {"action":"RECORD","cardId":30,"preferred":true,
                 "operation":"ADD","ingredient":"고추","amount":2,"unit":"개","evidence":"고추 12개"}
                """);
        assertNotNull(handle("고추 12개 추가하는 걸로 기억해"));
        interpret("""
                {"action":"RECORD","cardId":300,"preferred":true,
                 "operation":"ADD","ingredient":"고추","amount":2,"unit":"개","evidence":"고추 2개"}
                """);
        assertNotNull(handle("고추 2개 추가하는 걸로 기억해"));
        verifyNoInteractions(writer);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ONE_OFF", "OTHER", "UNEXPECTED"})
    void dropsUnsupportedMemoryIntentEvenWhenTheFirstModelCallSuggestedSaving(String intent) {
        interpret("""
                {"action":"RECORD","cardId":30,"cooked":false,"preferred":true,
                 "operation":"ADD","ingredient":"고추","amount":2,"unit":"개","evidence":"고추 2개"}
                """);
        interpretMemoryIntent(intent);

        assertNull(handle("이번엔 고추 2개 넣어서 알려줘"));
        verifyNoInteractions(writer);
        verify(llm, never()).getChatResponse(eq(LlmService.Task.RECIPE_COOKING_REPORT), anyString(), anyList());
    }

    @ParameterizedTest
    @CsvSource(value = {
            "true, SPEAKER, 2026-11-27",
            "true, OTHER_PERSON,",
            "false, SPEAKER,",
            "true, NONE,"
    })
    void checksForAnEarlierPersonalCookingReportWithoutLosingTheVerifiedPreference(
            boolean cooked, String actor, String expectedDate) {
        interpretMemoryIntent("PREFERENCE", "다음번도 그렇게 부탁해");
        when(llm.getChatResponse(eq(LlmService.Task.RECIPE_COOKING_REPORT), anyString(), anyList()))
                .thenReturn(Mono.just("{\"cooked\":" + cooked + ",\"actor\":\"" + actor + "\"}"));
        interpret("""
                {"action":"RECORD","cardId":30,"cooked":false,"preferred":true,
                 "operation":"ADD","ingredient":"고추","amount":2,"unit":"개","evidence":"고추 2개"}
                """);
        when(writer.save(eq(session), anyString(), anyString(), any())).thenReturn(60L);

        var response = handle("2026-11-27에 고추 2개 넣으니 맛있더라. 다음번도 그렇게 부탁해");

        assertEquals(60L, response.getCookingFeedbackProposalId());
        var proposal = ArgumentCaptor.forClass(RecipeCookingFeedback.class);
        verify(writer).save(eq(session), anyString(), anyString(), proposal.capture());
        assertTrue(proposal.getValue().isPreferred());
        assertFalse(proposal.getValue().isConfirmed());
        assertEquals(expectedDate == null ? null : LocalDate.parse(expectedDate), proposal.getValue().getCookedOn());
        assertEquals(expectedDate != null, response.getCookingFeedbackCanSaveCooked());
    }

    @ParameterizedTest
    @ValueSource(strings = {"2인분", "2인분이었어"})
    void asksAboutUnknownBasisAndScalesAfterAnswerWhileCheckingCurrentAllergies(String basisAnswer) {
        var change = new RecipeCookingFeedback();
        change.setMessageId(40L);
        change.setCardId(30L);
        change.setCookedOn(LocalDate.of(2026, 11, 27));
        change.setIngredient("땅콩");
        change.setAmount(new java.math.BigDecimal("2"));
        change.setUnit("개");
        when(feedback.findCookedOn(eq(20L), eq(change.getCookedOn()), any())).thenReturn(List.of(change));
        interpret("{\"action\":\"COOKED_YESTERDAY\",\"feedbackId\":40}");
        String replayRequest = "어제 해 먹은 거 3인분으로 알려줘";
        var firstReply = handle(replayRequest);
        assertTrue(firstReply.getReply().contains("몇 인분이었나요"));
        assertNull(firstReply.getRecipe());

        when(messages.resolveHistoryForAi(session, request)).thenReturn(List.of(
                new ChatDto.Message("user", replayRequest), new ChatDto.Message("model", firstReply.getReply())));
        when(writer.confirmServings(40L, 2)).thenReturn(true);
        when(safety.blockFollowUpIfAllergyConflict(eq(context), eq("김치찌개"), argThat(
                lines -> lines.contains("땅콩 3개 (사용자 추가)")))).thenReturn(Optional.of("땅콩 알레르기 주의"));
        if (!"2인분".equals(basisAnswer)) {
            interpret("{\"action\":\"CONFIRM_SERVINGS\",\"feedbackId\":40}");
        }
        var blocked = handle(basisAnswer);
        assertEquals("땅콩 알레르기 주의", blocked.getReply());
        assertNull(blocked.getRecipe());
        verifyNoInteractions(cardService);
    }

    @Test
    void returnsCookedVersionAtRequestedServingsWithoutRedis() {
        var change = new RecipeCookingFeedback();
        change.setMessageId(46L);
        change.setCardId(30L);
        change.setCookedOn(LocalDate.of(2026, 11, 27));
        change.setCookedServings(2);
        change.setIngredient("고추");
        change.setAmount(new java.math.BigDecimal("2"));
        change.setUnit("개");
        when(feedback.findCookedOn(eq(20L), eq(change.getCookedOn()), any())).thenReturn(List.of(change));
        when(safety.assessRecipeMedication(eq(context), any())).thenReturn(
                new com.salus.healthytable.service.recipeagent.MedicationSafetyService.Assessment(false, List.of()));
        var card = new ChatDto.RecipeCard();
        when(sanitizer.buildRecipeCard(any(), anyList())).thenAnswer(call -> {
            Recipe transformed = call.getArgument(0);
            card.setIngredients(transformed.getIngredients());
            return card;
        });
        interpret("{\"action\":\"COOKED_YESTERDAY\",\"feedbackId\":46}");
        var response = handle("어제 내가 해먹은 거 3인분으로 부탁해");
        assertEquals(List.of("김치 200g", "고추 3개 (사용자 추가)"), response.getRecipe().getIngredients());
        verify(approved).renderApprovedRecipe(5L, 4, 3, ApprovedRecipeService.SpiceLevel.NORMAL);
        verify(cardService).saveModelReply(session, response, ChatRecipeCardService.CardContext.variant());
    }

    @Test
    void replaysConfirmedCookingFromAnEarlierConversationInANewChat() {
        session.setId(11L);
        var change = new RecipeCookingFeedback();
        change.setMessageId(46L);
        change.setCardId(originCard.getId());
        change.setCookedOn(LocalDate.of(2026, 11, 27));
        change.setCookedServings(2);
        change.setIngredient("고추");
        change.setAmount(new java.math.BigDecimal("2"));
        change.setUnit("개");
        when(feedback.findCookedOn(eq(20L), eq(change.getCookedOn()), any())).thenReturn(List.of(change));
        when(cards.findAllById(List.of(30L))).thenReturn(List.of(originCard));
        when(safety.assessRecipeMedication(eq(context), any())).thenReturn(
                new com.salus.healthytable.service.recipeagent.MedicationSafetyService.Assessment(false, List.of()));
        when(sanitizer.buildRecipeCard(any(), anyList())).thenReturn(new ChatDto.RecipeCard());
        interpret("{\"action\":\"COOKED_YESTERDAY\",\"feedbackId\":46}");

        var response = handle("어제 내가 해먹은 거 3인분으로 알려줘");

        assertEquals(11L, response.getSessionId());
        assertTrue(response.getReply().contains("고추 3개"));
        verify(cardService).saveModelReply(session, response, ChatRecipeCardService.CardContext.variant());

        originCard.setUserId(99L);
        assertNull(handle("어제 내가 해먹은 거 3인분으로 알려줘"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"COOKED_YESTERDAY", "RECALL_PREFERENCE", "EXPANDED_COOKED"})
    void namedMemoryLoadsBeforeRecentLimitsAndSurvivesTheServingsQuestion(String mode) {
        session.setId(11L);
        var change = new RecipeCookingFeedback();
        change.setMessageId(46L);
        change.setCardId(originCard.getId());
        var yesterday = LocalDate.of(2026, 11, 27);
        var preferred = "RECALL_PREFERENCE".equals(mode);
        var expanded = "EXPANDED_COOKED".equals(mode);
        change.setCookedOn(preferred ? null : yesterday);
        change.setPreferred(preferred);
        change.setIngredient("고추");
        change.setAmount(new java.math.BigDecimal("2"));
        change.setUnit("개");
        if (expanded) {
            var recent = IntStream.range(3, 9)
                    .mapToObj(amount -> confirmedCooking(50L + amount, yesterday, "고추", amount)).toList();
            var all = new ArrayList<>(recent);
            all.add(change);
            when(feedback.findNamedConfirmed(eq(20L), eq(yesterday), contains("김치찌개"), eq(PageRequest.of(0, 6))))
                    .thenReturn(recent);
            when(feedback.findNamedConfirmed(eq(20L), eq(yesterday), contains("김치찌개"), eq(PageRequest.of(0, 129))))
                    .thenReturn(all);
        } else {
            when(feedback.findNamedConfirmed(eq(20L), eq(preferred ? null : yesterday),
                    contains("김치찌개"), any())).thenReturn(List.of(change));
        }
        when(cards.findAllById(List.of(30L))).thenReturn(List.of(originCard));
        when(safety.assessRecipeMedication(eq(context), any())).thenReturn(
                new com.salus.healthytable.service.recipeagent.MedicationSafetyService.Assessment(false, List.of()));
        when(sanitizer.buildRecipeCard(any(), anyList())).thenReturn(new ChatDto.RecipeCard());
        interpret("{\"action\":\"%s\",\"feedbackId\":46}".formatted(preferred ? "RECALL_PREFERENCE" : "COOKED_YESTERDAY"));

        String replay = preferred ? "내 방식대로 김치 찌개 3인분 알려줘"
                : expanded ? "어제 김치 찌개에 고추를 두 개 넣은 버전 3인분 알려줘" : "어제 끓인 김치 찌개 3인분 알려줘";
        var question = handle(replay);
        assertTrue(question.getReply().contains("몇 인분이었나요"));
        if (!preferred) {
            verify(feedback, never()).findCookedOn(any(), any(), any());
        }
        when(messages.resolveHistoryForAi(session, request)).thenReturn(List.of(
                new ChatDto.Message("user", replay), new ChatDto.Message("model", question.getReply())));
        when(writer.confirmServings(46L, 2)).thenReturn(true);

        var replayed = handle("2인분");
        assertNotNull(replayed.getRecipe());
        assertTrue(replayed.getReply().contains("고추 3개"));
        verify(writer).confirmServings(46L, 2);
    }

    @ParameterizedTest
    @CsvSource({
            "고추 2개 넣은, 청양고추, 2, 46, true",
            "고추를 두 개 넣은, 고추, 3, 46, true",
            "고추2개 넣은, 고추, 3, 46, true",
            "고추 2개 넣은, 고추, 3, 47, false",
            "고추 2개 넣은, 고추, 2, 46, false",
            "청양고추 2개 넣은, 고추, 3, 46, false",
            "익숙한 방식으로 끓인, 고추, 3, 46, false"
    })
    void resolvesSameDishOnlyWithUniqueAmountAndIngredientEvidence(
            String evidence, String secondIngredient, int secondAmount, long modelSelection, boolean expectedRecipe) {
        var yesterday = LocalDate.of(2026, 11, 27);
        var first = confirmedCooking(46L, yesterday, "고추", 2);
        var second = confirmedCooking(47L, yesterday, secondIngredient, secondAmount);
        when(feedback.findNamedConfirmed(eq(20L), eq(yesterday), contains("김치찌개"), any()))
                .thenReturn(List.of(second, first));
        when(safety.assessRecipeMedication(eq(context), any())).thenReturn(
                new com.salus.healthytable.service.recipeagent.MedicationSafetyService.Assessment(false, List.of()));
        when(sanitizer.buildRecipeCard(any(), anyList())).thenReturn(new ChatDto.RecipeCard());
        interpret("{\"action\":\"COOKED_YESTERDAY\",\"feedbackId\":%d}".formatted(modelSelection));

        var result = handle("어제 김치찌개에 " + evidence + " 버전을 3인분으로 알려줘");

        if (expectedRecipe) {
            assertNotNull(result.getRecipe());
            assertTrue(result.getReply().contains("고추 3개"));
        } else {
            assertNull(result.getRecipe());
            assertTrue(result.getReply().contains("기록이 여러 건"));
        }
        verifyNoInteractions(writer);
    }

    @ParameterizedTest
    @CsvSource({
            "김치찌개, 고추를 두 개 넣은, 7, true",
            "김치찌개, 고추를 두 개 넣은, 8, false",
            "김치찌개, 고추를 두 개 넣은, 129, false",
            "김치찌개, 익숙한 방식으로 끓인, 0, false",
            "요리, 고추2개 넣은, 7, true"
    })
    void checksBeyondTheRecentLimitOnlyForExplicitQuantities(
            String dish, String evidence, int recordCount, boolean expectedRecipe) {
        var yesterday = LocalDate.of(2026, 11, 27);
        var recent = IntStream.range(3, 9)
                .mapToObj(amount -> confirmedCooking(50L + amount, yesterday, "고추", amount)).toList();
        boolean named = dish.equals("김치찌개");
        if (named) {
            when(feedback.findNamedConfirmed(eq(20L), eq(yesterday), contains(dish), eq(PageRequest.of(0, 6))))
                    .thenReturn(recent);
        } else {
            when(feedback.findCookedOn(20L, yesterday, PageRequest.of(0, 6))).thenReturn(recent);
        }
        if (recordCount > 0) {
            var all = new ArrayList<>(recent);
            all.add(confirmedCooking(46L, yesterday, "고추", 2));
            if (recordCount == 8) {
                all.add(confirmedCooking(45L, yesterday, "고추", 2));
            }
            while (all.size() < recordCount) {
                all.add(confirmedCooking(100L + all.size(), yesterday, "청양고추", 2));
            }
            if (named) {
                when(feedback.findNamedConfirmed(eq(20L), eq(yesterday), contains(dish), eq(PageRequest.of(0, 129))))
                        .thenReturn(all);
            } else {
                when(feedback.findCookedOn(20L, yesterday, PageRequest.of(0, 129))).thenReturn(all);
            }
        }
        when(safety.assessRecipeMedication(eq(context), any())).thenReturn(
                new com.salus.healthytable.service.recipeagent.MedicationSafetyService.Assessment(false, List.of()));
        when(sanitizer.buildRecipeCard(any(), anyList())).thenReturn(new ChatDto.RecipeCard());
        interpret("{\"action\":\"COOKED_YESTERDAY\",\"feedbackId\":46}");

        var result = handle("어제 " + dish + " " + evidence + " 버전을 3인분으로 알려줘");

        assertEquals(expectedRecipe, result.getRecipe() != null);
        assertTrue(result.getReply().contains(expectedRecipe ? "고추 3개" : "기록이 여러 건"));
        if (recordCount == 0) {
            verify(feedback, never()).findNamedConfirmed(eq(20L), eq(yesterday), anyString(), eq(PageRequest.of(0, 129)));
        }
        verifyNoInteractions(writer);
    }

    private RecipeCookingFeedback confirmedCooking(long id, LocalDate date, String ingredient, int amount) {
        var change = new RecipeCookingFeedback();
        change.setMessageId(id);
        change.setCardId(originCard.getId());
        change.setCookedOn(date);
        change.setCookedServings(2);
        change.setIngredient(ingredient);
        change.setAmount(java.math.BigDecimal.valueOf(amount));
        change.setUnit("개");
        return change;
    }

    private void interpret(String json) {
        when(llm.getChatResponse(eq(LlmService.Task.RECIPE_CONTINUITY), anyString(), anyList())).thenReturn(Mono.just(json));
    }

    @ParameterizedTest
    @CsvSource({"고추장, 고추, true", "고추, 고추장, true", "청양고추, 고추, false",
            "다진 마늘, 마늘, false", "김치 국물, 김치, false"})
    void comparesCatalogIngredientNamesWithoutConfusingSharedPrefixes(
            String original, String reported, boolean expectedProposal) {
        var recipe = new Recipe();
        recipe.setTitle("김치찌개");
        recipe.setIngredients(List.of(original + " 200g"));
        when(approved.renderApprovedRecipe(eq(5L), eq(4), anyInt(), eq(ApprovedRecipeService.SpiceLevel.NORMAL)))
                .thenReturn(new ApprovedRecipeService.RenderedRecipe(recipe, "원본", 2,
                        ApprovedRecipeService.SpiceLevel.NORMAL, 4, List.of(), List.of(
                                new ApprovedRecipeService.RenderedIngredient(original, new java.math.BigDecimal("200"), "g", "", true))));
        interpretMemoryIntent("REPORT");
        interpret("""
                {"action":"RECORD","cardId":30,"operation":"ADD","ingredient":"%s",
                 "amount":2,"unit":"개","evidence":"%s 2개"}
                """.formatted(reported, reported));
        when(writer.save(eq(session), anyString(), anyString(), any())).thenReturn(60L);

        var response = handle(reported + " 2개 추가해서 먹었어");

        if (expectedProposal) {
            assertEquals(60L, response.getCookingFeedbackProposalId());
            var change = ArgumentCaptor.forClass(RecipeCookingFeedback.class);
            verify(writer).save(eq(session), anyString(), anyString(), change.capture());
            assertEquals(reported, change.getValue().getIngredient());
            assertEquals(QuantityOperation.ADD, change.getValue().getQuantityOperation());
        } else {
            assertNull(response.getCookingFeedbackProposalId());
            verifyNoInteractions(writer);
        }
    }

    @ParameterizedTest
    @CsvSource({"김치, ADD_MORE, ADD_MORE, true", "김치, ADD, ADD_MORE, true",
            "김치, ADD, AMBIGUOUS, false", "김치, SET_AMOUNT, AMBIGUOUS, false",
            "돼지고기, SET_AMOUNT, SET_AMOUNT, false"})
    void savesQuantityOnlyWhenTheModeAndEligibleCatalogIngredientAreConfirmed(
            String ingredient, String proposed, String independentlyChecked, boolean expectedSaved) {
        interpretMemoryIntent("REPORT");
        interpret("""
                {"action":"RECORD","cardId":30,"operation":"%s","ingredient":"%s",
                 "amount":50,"unit":"g","evidence":"%s 50g"}
                """.formatted(proposed, ingredient, ingredient));
        when(llm.getChatResponse(eq(LlmService.Task.RECIPE_QUANTITY_OPERATION), anyString(), anyList()))
                .thenReturn(Mono.just("{\"operation\":\"" + independentlyChecked + "\"}"));
        when(writer.save(eq(session), anyString(), anyString(), any())).thenReturn(60L);

        var result = handle(ingredient + " 50g 더 넣어 먹었어");

        if (expectedSaved) {
            assertEquals(60L, result.getCookingFeedbackProposalId());
            var entry = ArgumentCaptor.forClass(RecipeCookingFeedback.class);
            verify(writer).save(eq(session), anyString(), anyString(), entry.capture());
            assertEquals(QuantityOperation.ADD_MORE, entry.getValue().getQuantityOperation());
        } else {
            assertNull(result.getCookingFeedbackProposalId());
            verifyNoInteractions(writer);
        }
    }

    @ParameterizedTest
    @CsvSource({"ADD_MORE, 김치 275g (사용자 조정)", "SET_AMOUNT, 김치 75g (사용자 조정)"})
    void replacesTheExistingIngredientLineWithTheScaledAmount(String operation, String expected) {
        var change = new RecipeCookingFeedback();
        change.setMessageId(46L);
        change.setCardId(30L);
        change.setCookedOn(LocalDate.of(2026, 11, 27));
        change.setCookedServings(2);
        change.setIngredient("김치");
        change.setAmount(new java.math.BigDecimal("50"));
        change.setUnit("g");
        change.setQuantityOperation(QuantityOperation.valueOf(operation));
        when(feedback.findCookedOn(eq(20L), eq(change.getCookedOn()), any())).thenReturn(List.of(change));
        when(safety.assessRecipeMedication(eq(context), any())).thenReturn(
                new com.salus.healthytable.service.recipeagent.MedicationSafetyService.Assessment(false, List.of()));
        when(sanitizer.buildRecipeCard(any(), anyList())).thenReturn(new ChatDto.RecipeCard());
        interpret("{\"action\":\"COOKED_YESTERDAY\",\"feedbackId\":46}");

        assertNotNull(handle("어제 해 먹은 김치찌개 3인분으로 알려줘").getRecipe());

        verify(safety).blockFollowUpIfAllergyConflict(eq(context), eq("김치찌개"), argThat(lines -> lines.contains(expected)));
        var transformed = ArgumentCaptor.forClass(Recipe.class);
        verify(sanitizer).buildRecipeCard(transformed.capture(), anyList());
        assertEquals(List.of(expected), transformed.getValue().getIngredients());
    }

    private void interpretMemoryIntent(String intent) {
        interpretMemoryIntent(intent, null);
    }

    private void interpretMemoryIntent(String intent, String evidence) {
        String cookingRecord = List.of("REPORT", "BOTH").contains(intent) ? "REPORTED" : "NONE";
        String futureUse = List.of("PREFERENCE", "BOTH").contains(intent) ? "REQUESTED" : "NONE";
        when(llm.getChatResponse(eq(LlmService.Task.RECIPE_MEMORY_INTENT), anyString(), anyList()))
                .thenReturn(Mono.just("""
                        {"cookingRecord":"%s","futureUse":"%s","futureUseEvidence":%s}
                        """.formatted(cookingRecord, futureUse, evidence == null ? "null" : "\"" + evidence + "\"")));
        if ("PREFERENCE".equals(intent)) {
            when(llm.getChatResponse(eq(LlmService.Task.RECIPE_COOKING_REPORT), anyString(), anyList()))
                    .thenReturn(Mono.empty());
        }
    }

    private ChatDto.Response handle(String text) {
        return service.handle(session, request, text, context).block();
    }
}
