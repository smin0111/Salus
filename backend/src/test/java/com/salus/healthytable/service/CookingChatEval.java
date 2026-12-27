package com.salus.healthytable.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.salus.healthytable.dto.ChatDto;
import com.salus.healthytable.repository.HealthCheckupRepository;
import com.salus.healthytable.repository.HealthProfileRepository;
import com.salus.healthytable.service.allergen.AllergenDictionary;
import com.salus.healthytable.service.allergen.AllergenMatcher;
import com.salus.healthytable.service.allergen.AllergenRegistry;
import com.salus.healthytable.service.allergen.ProfileResolutionShadowObserver;
import com.salus.healthytable.service.cooking.CookingInfoService;
import com.salus.healthytable.service.ingredient.IngredientInfoService;
import com.salus.healthytable.service.ingredient.OllamaEmbeddingClient;
import com.salus.healthytable.service.recipeagent.KnownWebDishLookup;
import com.salus.healthytable.service.recipeagent.MedicationSafetyService;
import com.salus.healthytable.service.recipeagent.RecipeAgentOrchestrator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 게스트가 채팅에 보낸 말이 실제로 어느 경로로 가서 무엇을 보게 되는지 잽니다(실제 bge-m3·qwen3:8b).
 * CookingInfoEval과 달리 "먹어도 돼?"를 먼저 가져가는 FoodSafetyQuestion과 의도 분류까지 지납니다.
 * 일반 대화 LLM이 쓰는 답은 [[LLM]], 레시피 경로는 [[RECIPE]]로만 적습니다. DB와 저장된 레시피는 없는 것으로 둡니다.
 *
 * 실행: cd backend && mvn -Dtest=CookingChatEval -Dsurefire.failIfNoSpecifiedTests=false -DargLine="-Deval.set=review_set" test
 */
class CookingChatEval {

    @Test
    void run() throws Exception {
        String set = System.getProperty("eval.set", "review_set");
        AllergenDictionary dictionary = new AllergenDictionary();
        dictionary.load();
        MedicationSafetyService medications = mock(MedicationSafetyService.class);
        when(medications.assess(any(), any())).thenReturn(new MedicationSafetyService.Assessment(false, List.of()));
        LlmService llm = mock(LlmService.class);
        when(llm.getChatResponse(any(LlmService.Task.class), anyString(), any())).thenReturn(Mono.just("[[LLM]]"));
        RecipeNormalizer normalizer = mock(RecipeNormalizer.class);
        when(normalizer.normalize(anyString())).thenAnswer(call -> call.getArgument(0));
        ObjectMapper mapper = new ObjectMapper();
        ArrayNode rows = mapper.createArrayNode();
        try (AnnotationConfigApplicationContext context = cookingContext()) {
            CookingInfoService cooking = context.getBean(CookingInfoService.class);
            ReflectionTestUtils.invokeMethod(cooking, "warmUp");
            ChatService chat = new ChatService(llm,
                    new ChatSafetyContextService(mock(HealthProfileRepository.class), mock(HealthCheckupRepository.class),
                            mock(HealthCheckupAnalysisService.class), new AllergenMatcher(dictionary),
                            new AllergenRegistry(dictionary), mock(ProfileResolutionShadowObserver.class), medications),
                    new RecipeResponseSanitizer(), mock(RecipeEvidenceService.class), mock(RecipeGenerationCoordinator.class),
                    mock(ChatFollowUpService.class), mock(ChatSessionService.class), new ChatIntentClassifier(), normalizer,
                    mock(RecipeAgentOrchestrator.class), mock(ApprovedRecipeService.class), mock(KnownWebDishLookup.class),
                    mock(ChatRecipeCardService.class), mock(IngredientInfoService.class), cooking,
                    mock(RecipeContinuityService.class, call -> Mono.empty()));
            for (JsonNode item : mapper.readTree(Path.of("tools/cooking/" + set + ".json").toFile())) {
                ChatDto.Request request = new ChatDto.Request();
                request.setMessage(item.path("question").asText());
                long started = System.currentTimeMillis();
                String reply;
                try {
                    reply = chat.processChat(Optional.empty(), request).block().getReply();
                } catch (RuntimeException recipePathNeedsMocks) {
                    reply = "[[RECIPE]]";
                }
                rows.addObject().put("reply", reply).put("millis", System.currentTimeMillis() - started).set("item", item);
            }
        }
        Files.createDirectories(Path.of("target"));
        mapper.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/chat-" + set + ".json").toFile(), rows);
    }

    private static AnnotationConfigApplicationContext cookingContext() {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        TestPropertyValues.of("salus.cooking-info.enabled=true").applyTo(context);
        context.registerBean(ObjectMapper.class);
        context.registerBean(WebClient.class, () -> WebClient.builder()
                .codecs(config -> config.defaultCodecs().maxInMemorySize(10 * 1024 * 1024)).build());
        context.registerBean(OllamaEmbeddingClient.class);
        context.scan("com.salus.healthytable.service.cooking");
        context.refresh();
        return context;
    }
}
