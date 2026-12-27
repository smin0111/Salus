package com.salus.healthytable.service;

import com.salus.healthytable.domain.ChatSession;
import com.salus.healthytable.domain.Recipe;
import com.salus.healthytable.dto.ChatDto;
import com.salus.healthytable.service.recipeagent.KnownWebDishLookup;
import com.salus.healthytable.service.recipeagent.RecipeAgentOrchestrator;
import com.salus.healthytable.service.ChatSafetyContextService.SafetyContext;
import com.salus.healthytable.service.cooking.CookingInfoService;
import com.salus.healthytable.service.ingredient.IngredientInfoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 채팅 메시지 처리의 중심(오케스트레이터) 서비스입니다. POST /api/chat/message의 실제 처리를 담당합니다.
 *
 * 전체 흐름(위에서부터 순서대로 검사하고, 조건에 맞으면 바로 응답을 반환합니다):
 * 1) 의도 분류 + 승인 카탈로그 레시피 후보 찾기
 * 2) 건강 조건(SafetyContext) 수집 — 로그인 사용자의 건강 정보를 읽지 못하면 개인화 응답 거부(fail closed)
 * 3) 승인 레시피 조정 요청("2인분으로") 처리
 * 4) (설정으로 켠 경우) Recipe Agent 경로로 위임
 * 5) 레시피 요청이면 알레르기 충돌 사전 차단
 * 6) 승인 레시피가 있으면 그 레시피를 그대로 렌더링해 응답
 * 7) 로그인 사용자의 후속 요청(캘린더 저장, 재료 제외/대체, 상세 설명) 처리
 * 8) 근거 검색(DB/검색 엔진) → 근거가 있으면 구조화 레시피 생성, 레시피 요청이 아니면 일반 LLM 대화
 *
 * 세부 로직은 각 전담 서비스에 위임하고, 이 클래스는 "어떤 순서로 무엇을 부를지"만 결정합니다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatService {

    // 요리 이름만 보낸 메시지 판별용: 끝의 문장부호·웃음 표기, 그리고 이름으로 볼 수 있는 모양(한글·영문·숫자 1~3단어)
    private static final Pattern BARE_DISH_TRAILING = Pattern.compile("[\\s!?.~…ㅋㅎ]+$");
    private static final Pattern BARE_DISH_EXCLUSION = Pattern.compile(
            "^\\s*[가-힣a-zA-Z]{1,12}(?:이|가|은|는|을|를)?\\s*(?:안\\s*들어간|없는|뺀|빼고|제외한)\\s+");
    private static final Pattern BARE_DISH_NAME = Pattern.compile("[가-힣a-zA-Z0-9]{2,}(?: [가-힣a-zA-Z0-9]+){0,2}");
    // 메뉴 추천에서 요리 이름이 아니라 메뉴 종류를 가리키는 말입니다("아침메뉴", "10분 컷 아침 식사", "간단한 요리").
    private static final Pattern GENERIC_MENU_WORDS = Pattern.compile("메뉴|식사|요리|음식|먹을\\s*(?:거|것)|끼니|반찬|식단|뭐\\s*(?:해\\s*)?먹");

    private final LlmService llmService; // GeminiService 대신 인터페이스 다형성 주입 적용
    private final ChatSafetyContextService chatSafetyContextService;
    private final RecipeResponseSanitizer recipeResponseSanitizer;
    private final RecipeEvidenceService recipeEvidenceService;
    private final RecipeGenerationCoordinator recipeGenerationCoordinator;
    private final ChatFollowUpService chatFollowUpService;
    private final ChatSessionService chatSessionService;
    private final ChatIntentClassifier chatIntentClassifier;
    private final RecipeNormalizer recipeNormalizer;
    private final RecipeAgentOrchestrator recipeAgentOrchestrator;
    private final ApprovedRecipeService approvedRecipeService;
    private final KnownWebDishLookup knownWebDishLookup;
    // 레시피 카드가 있는 모델 답변은 카드와 함께 저장합니다(대화 복원·내 레시피 저장의 원본).
    private final ChatRecipeCardService chatRecipeCardService;
    // 재료 정체 질문("무청이 뭐야")을 검토된 자료로 답합니다. 기능 플래그(salus.ingredient-info.enabled)가 꺼져 있으면 항상 빈 값입니다.
    private final IngredientInfoService ingredientInfoService;
    private final CookingInfoService cookingInfoService;
    private final RecipeContinuityService recipeContinuityService;

    // Recipe Agent 기능 플래그(기본값 false). 켜지 않으면 기존 레시피 생성 경로만 사용합니다.
    @Value("${recipe.agent.enabled:false}")
    private boolean recipeAgentEnabled;
    @Value("${recipe.agent.initial-routing-enabled:false}")
    private boolean recipeAgentInitialRoutingEnabled;

    // 아래 세 메서드는 채팅방/메시지 저장을 ChatSessionService에 위임하는 얇은 래퍼입니다.
    @Transactional
    /**
     * 멈춘 질문 뒤에 "아니야", "취소"처럼 취소만 보냈을 때 LLM 없이 바로 답합니다.
     * 로그인 사용자는 다른 대화처럼 기록에 남깁니다.
     */
    public Mono<ChatDto.Response> replyToCancellation(Optional<Long> authenticatedUserId, ChatDto.Request request) {
        String reply = InterruptedRequestMerger.CANCEL_REPLY;
        ChatSession chatSession = authenticatedUserId.map(userId -> resolveSession(userId, request)).orElse(null);
        if (chatSession != null) {
            saveChatMessage(chatSession, "user", request.getMessage());
            saveChatMessage(chatSession, "model", reply);
        }
        return Mono.just(new ChatDto.Response(chatSession != null ? chatSession.getId() : null, reply, false, false));
    }

    public ChatDto.Response confirmCookingFeedback(Long userId, Long sessionId, Long messageId,
            ChatDto.CookingFeedbackChoice choice) {
        return recipeContinuityService.confirm(userId, sessionId, messageId, choice);
    }

    public Map<Long, ChatDto.CookingFeedbackProposal> pendingCookingFeedback(Long userId, Long sessionId) {
        return recipeContinuityService.pendingProposals(userId, sessionId);
    }

    public ChatSession resolveSession(Long userId, ChatDto.Request request) {
        // 첫 답변을 멈추면 앱은 아직 대화방 ID를 모릅니다. 멈춘 요청이 만든 대화방이 있으면 그 방으로 이어 씁니다
        // (2026-10-17 리뷰: 멈출 때마다 새 방이 생겨 한 대화가 여러 방으로 갈라짐). 남의 방이면 아래에서 새 방을 만듭니다.
        if (request.getSessionId() == null && request.getResumeProgressId() != null) {
            ChatProgress.sessionOf(request.getResumeProgressId()).ifPresent(request::setSessionId);
        }
        ChatSession session = chatSessionService.resolveSession(userId, request);
        if (session != null) {
            ChatProgress.attachSession(request.getProgressId(), session.getId());
        }
        return session;
    }

    @Transactional
    public ChatSession createSession(Long userId, String firstMessage) {
        return chatSessionService.createSession(userId, firstMessage);
    }

    @Transactional
    public void saveChatMessage(ChatSession session, String role, String content) {
        chatSessionService.saveMessage(session, role, content);
    }

    /**
     * 채팅 메시지 하나를 처리해 응답을 만듭니다.
     *
     * @param authenticatedUserId 로그인 사용자 ID (게스트면 빈 Optional)
     * @param request             채팅 요청 (메시지, 대화 기록, 건강 정보 등)
     * @return 비동기 응답. LLM 호출이 필요 없는 경우는 Mono.just(...)로 즉시 값을 감싸 반환합니다.
     */
    public Mono<ChatDto.Response> processChat(Optional<Long> authenticatedUserId, ChatDto.Request request) {
        return processChat(authenticatedUserId, request, null);
    }

    public Mono<ChatDto.Response> processChat(Optional<Long> authenticatedUserId, ChatDto.Request request,
            java.util.function.Consumer<String> onDelta) {
        StringBuilder systemContext = new StringBuilder();
        // 아래 재작성(요리 바꾸기·메뉴 고르기)이 message를 바꾸기 전에 사용자가 보낸 원문을 남겨 안전 조건을 원문에서 읽게 합니다.
        rememberSentUserTexts(request);
        // 현재 질문의 목적을 먼저 확인해야 이전 레시피 세션이나 요리명이 이 경로를 덮지 않습니다.
        Optional<FoodSafetyQuestion> foodSafetyQuestion = FoodSafetyQuestion.parse(userText(request));
        if (foodSafetyQuestion.isEmpty() && request.getOriginalMessage() != null) {
            foodSafetyQuestion = FoodSafetyQuestion.parse(request.getMessage());
        }
        // 먹고 아프다는 말은 섭취 여부·레시피·추천 경로가 가져가기 전에 확인합니다. 이 경로들은 병원 안내를 하지 않습니다.
        Optional<CookingInfoService.Answer> illnessHelp = cookingInfoService.illnessHelp(userText(request));
        if (illnessHelp.isPresent()) {
            SafetyContext context = buildSafetyContext(authenticatedUserId, request);
            ChatSession session = authenticatedUserId.map(userId -> resolveSession(userId, request)).orElse(null);
            String reply = chatSafetyContextService.appendAllergyCautionIfMentioned(context, illnessHelp.get().reply());
            // "새우 먹고 입술이 부었어"의 등록 알레르기 안내는 119 안내(첫 문단) 바로 뒤, 자료와 출처보다 앞에 둡니다.
            String caution = chatSafetyContextService.questionAllergyCaution(context, userText(request));
            if (!caution.isEmpty()) {
                int lead = reply.indexOf("\n\n") < 0 ? reply.length() : reply.indexOf("\n\n");
                reply = reply.substring(0, lead) + "\n\n" + caution + reply.substring(lead);
            }
            // 함께 물은 음식의 알레르기·복용약 안내는 병원 안내 뒤에 그대로 붙입니다.
            if (foodSafetyQuestion.isPresent()) {
                reply += "\n\n" + chatSafetyContextService.buildFoodSafetyReply(context, foodSafetyQuestion.get());
            }
            if (session != null) {
                saveChatMessage(session, "user", userText(request));
                saveChatMessage(session, "model", reply);
            }
            ChatDto.Response response = new ChatDto.Response(session == null ? null : session.getId(), reply, false, false);
            response.setIngredientInfo(illnessHelp.get().info());
            return Mono.just(response);
        }
        if (foodSafetyQuestion.isPresent()) {
            SafetyContext context = buildSafetyContext(authenticatedUserId, request);
            ChatSession session = authenticatedUserId.map(userId -> resolveSession(userId, request)).orElse(null);
            String reply = chatSafetyContextService.buildFoodSafetyReply(context, foodSafetyQuestion.get());
            // "상온에 둔 치킨 먹어도 돼?"에는 판단 대신 보관·재가열 자료를 덧붙입니다. 알레르기와 겹치거나 약을 묻는 질문에는 붙이지 않습니다.
            Optional<CookingInfoService.Answer> reference =
                    foodSafetyQuestion.get().kind() == FoodSafetyQuestion.Kind.CONSUMPTION
                            && !chatSafetyContextService.conflictsWithAllergy(context, foodSafetyQuestion.get())
                            ? cookingInfoService.reference(userText(request)) : Optional.empty();
            if (reference.isPresent()) {
                reply = chatSafetyContextService.appendAllergyCautionIfMentioned(
                        context, reply + "\n\n" + reference.get().reply());
            }
            if (session != null) {
                saveChatMessage(session, "user", userText(request));
                saveChatMessage(session, "model", reply);
            }
            ChatDto.Response response = new ChatDto.Response(session == null ? null : session.getId(), reply, false, false);
            reference.ifPresent(answer -> response.setIngredientInfo(answer.info()));
            return Mono.just(response);
        }
        // 핵심 재료를 빼는 후속 요청은 인분 재작성보다 먼저 레시피 요청으로 바꿉니다("돼지고기 빼고 2인분으로" → 인분도 함께 담음).
        rewriteCoreRemovalRequest(authenticatedUserId, request);
        rewriteDishSwitchRequest(request);
        rewriteEquipmentSwitchRequest(request);
        rewriteMenuPickRequest(request);
        rewriteServingsRequest(request);

        // 1. 의도(Intent) 식별
        ChatIntentClassifier.ChatIntent intent = chatIntentClassifier.classify(request.getMessage());
        boolean isDetailFollowUp = isRecipeDetailFollowUp(request.getMessage());
        boolean classifiedRecipeRequest = intent == ChatIntentClassifier.ChatIntent.RECIPE_REQUEST;
        String titleBeforeReference = classifiedRecipeRequest && !isDetailFollowUp
                ? recipeNormalizer.normalize(request.getMessage()) : null;
        boolean unnamedRecipe = isUnnamedRecipeRequest(titleBeforeReference);
        String referencedRequest = unnamedRecipe ? resolveRecipeReference(request) : null;
        if (referencedRequest != null) {
            request.setMessage(referencedRequest);
        }
        String classifiedRecipeTitle = referencedRequest == null
                ? titleBeforeReference : recipeNormalizer.normalize(referencedRequest);
        boolean needsRecipeTarget = unnamedRecipe && referencedRequest == null;
        Optional<Recipe> approvedCandidate = approvedRecipeService.findApprovedMatch(request.getMessage());
        // "크룽지!"처럼 요청 표현 없이 요리 이름만 보낸 메시지입니다. 승인 레시피나 저장된 웹 근거가 있는
        // 요리 이름일 때만 레시피 요청으로 봅니다(2026-10-09 실전 평가에서 일반 대화로 답하던 문제).
        boolean bareDishRequest = intent == ChatIntentClassifier.ChatIntent.GENERAL_CHAT
                && !isDetailFollowUp
                && (isBareKnownDishName(request.getMessage(), approvedCandidate.isPresent())
                    || repeatsRecentRecipeRequest(request));
        // 승인 레시피가 있고, 상세 설명 후속 요청이 아니며, 레시피를 요청하는 표현이 있으면 승인 레시피로 바로 답합니다.
        boolean approvedDirectRequest = approvedCandidate.isPresent()
                && !isDetailFollowUp
                && (classifiedRecipeRequest || isDirectApprovedRecipeRequest(request.getMessage()) || bareDishRequest);
        boolean isRecipeRequestIntent = (classifiedRecipeRequest || approvedDirectRequest || bareDishRequest) && !isDetailFollowUp;

        // 로그인 사용자만 채팅방을 만들어 대화를 저장합니다. 게스트는 chatSession이 null입니다.
        ChatSession chatSession = authenticatedUserId
                .map(userId -> resolveSession(userId, request))
                .orElse(null);
        Long authenticatedUserIdValue = authenticatedUserId.orElse(null);
        Long sessionId = chatSession != null ? chatSession.getId() : null;
        // Recipe Agent로 보낼지 결정: 기존 Agent 세션의 후속 요청이거나, 초기 라우팅이 켜진 상태의 레시피/메뉴 요청
        boolean structuredAgentFollowUp = recipeAgentEnabled
                && hasStructuredAgentSession(authenticatedUserIdValue, sessionId)
                && isRecipeAgentFollowUpCandidate(request.getMessage());
        // 메뉴 추천은 요리 이름이 있을 때만("김치찌개 추천해줘") 출처를 찾습니다. "아침메뉴 추천해줘"는 요리 이름이 없어
        // Agent가 "아침메뉴"를 요리로 검색해 블로그 문장이 재료로 들어갔습니다(2026-10-15 베타). 이런 요청은 메뉴 후보만 답합니다.
        boolean recipeAgentInitialRequest = recipeAgentEnabled
                && recipeAgentInitialRoutingEnabled
                && (isRecipeRequestIntent
                    || (intent == ChatIntentClassifier.ChatIntent.MENU_RECOMMENDATION && namesDish(request.getMessage())));

        // 건강 조건 수집. 로그인 사용자인데 DB 건강 정보를 못 읽었다면 알레르기를 모르는 상태이므로 레시피를 주지 않습니다.
        SafetyContext safetyContext = buildSafetyContext(authenticatedUserId, request);
        if (authenticatedUserId.isPresent() && !safetyContext.healthContextAvailable()) {
            String unavailableReply = "건강 정보를 안전하게 확인하지 못해 개인화 레시피를 제공하지 않았습니다. 잠시 후 다시 시도해 주세요.";
            saveChatMessage(chatSession, "user", userText(request));
            saveChatMessage(chatSession, "model", unavailableReply);
            return Mono.just(new ChatDto.Response(
                    chatSession != null ? chatSession.getId() : null,
                    unavailableReply,
                    false,
                    false));
        }

        if (chatSession != null && isSaveToCalendarRequest(userText(request))) {
            saveChatMessage(chatSession, "user", userText(request));
            ChatDto.Response saved = saveCurrentRecommendation(authenticatedUserIdValue, chatSession, userText(request)).orElseThrow();
            saveChatMessage(chatSession, "model", saved.getReply());
            return Mono.just(saved);
        }

        var storedIngredientAmount = chatFollowUpService.buildStoredIngredientAmountAnswer(
                authenticatedUserIdValue, chatSession, userText(request), safetyContext);
        if (storedIngredientAmount.isPresent()) {
            var answer = storedIngredientAmount.get();
            saveChatMessage(chatSession, "user", userText(request));
            saveChatMessage(chatSession, "model", answer.getReply());
            return Mono.just(answer);
        }

        return recipeContinuityService.handle(chatSession, request, userText(request), safetyContext)
                .doOnNext(response -> chatSafetyContextService.withBasis(response, authenticatedUserId, safetyContext,
                        PersonalizationBasis.Path.RULES))
                .switchIfEmpty(Mono.defer(() -> {
                    if (needsRecipeTarget && !structuredAgentFollowUp) {
                        String reply = askForRecipeTarget(menuCandidates(request.getHistory()));
                        if (chatSession != null) {
                            saveChatMessage(chatSession, "user", userText(request));
                            saveChatMessage(chatSession, "model", reply);
                        }
                        return Mono.just(new ChatDto.Response(sessionId, reply, false, false));
                    }
                    return continueChat(authenticatedUserId, request, systemContext,
                            chatSession, safetyContext, intent, isDetailFollowUp, classifiedRecipeRequest,
                            approvedCandidate, approvedDirectRequest, isRecipeRequestIntent, structuredAgentFollowUp,
                            recipeAgentInitialRequest, classifiedRecipeTitle, onDelta);
                }));
    }

    private Mono<ChatDto.Response> continueChat(Optional<Long> authenticatedUserId, ChatDto.Request request,
            StringBuilder systemContext, ChatSession chatSession, SafetyContext safetyContext,
            ChatIntentClassifier.ChatIntent intent, boolean isDetailFollowUp, boolean classifiedRecipeRequest,
            Optional<Recipe> approvedCandidate, boolean approvedDirectRequest, boolean isRecipeRequestIntent,
            boolean structuredAgentFollowUp, boolean recipeAgentInitialRequest, String classifiedRecipeTitle,
            java.util.function.Consumer<String> onDelta) {
        Long authenticatedUserIdValue = authenticatedUserId.orElse(null);
        Long sessionId = chatSession == null ? null : chatSession.getId();
        // 이번 요청에서 실제로 사용할 승인 레시피 (레시피 요청이 아니면 사용하지 않음)
        Optional<Recipe> approvedRecipe = approvedDirectRequest || classifiedRecipeRequest
                ? approvedCandidate
                : Optional.empty();

        // 직전에 보여 준 승인 레시피에 대한 조정 요청(인분/맵기 변경 등)이면 여기서 처리합니다.
        if (authenticatedUserIdValue != null && chatSession != null) {
            Optional<ChatFollowUpService.ApprovedAdjustment> approvedAdjustment = chatFollowUpService.buildApprovedRecipeAdjustment(
                    authenticatedUserIdValue,
                    chatSession,
                    request.getMessage(), safetyContext);
            if (approvedAdjustment.isPresent()) {
                ChatFollowUpService.ApprovedAdjustment adjustment = approvedAdjustment.get();
                ChatDto.Response response = adjustment.response();
                Optional<ChatDto.Response> blocked = allergyBlockedFollowUp(response, safetyContext,
                        chatFollowUpService.previousRecipeTexts(authenticatedUserIdValue, chatSession, request));
                if (blocked.isPresent()) {
                    saveChatMessage(chatSession, "user", userText(request));
                    saveChatMessage(chatSession, "model", blocked.get().getReply());
                    return Mono.just(blocked.get());
                }
                saveChatMessage(chatSession, "user", userText(request));
                if (response.getRecipe() == null) {
                    saveChatMessage(chatSession, "model", response.getReply());
                } else {
                    chatFollowUpService.saveApprovedRecipeState(authenticatedUserIdValue, chatSession.getId(), adjustment.rendered());
                    chatRecipeCardService.saveModelReply(chatSession, response,
                            ChatRecipeCardService.CardContext.approved(adjustment.rendered()));
                }
                chatSafetyContextService.withBasis(response, authenticatedUserId, safetyContext, PersonalizationBasis.Path.RULES);
                return Mono.just(response);
            }
        }

        // 직전 레시피의 불 세기·시간 질문은 레시피에 적힌 값만으로 답합니다(일반 대화 LLM이 값을 지어내지 않게).
        if (!classifiedRecipeRequest) {
            Optional<ChatDto.Response> recipeQuestion = chatFollowUpService.buildRecipeQuestionAnswer(
                    authenticatedUserIdValue, chatSession, request);
            if (recipeQuestion.isPresent()) {
                ChatDto.Response answer = allergyBlockedFollowUp(recipeQuestion.get(), safetyContext,
                        chatFollowUpService.previousRecipeTexts(authenticatedUserIdValue, chatSession, request))
                        .orElse(recipeQuestion.get());
                if (chatSession != null) {
                    saveChatMessage(chatSession, "user", userText(request));
                    saveChatMessage(chatSession, "model", answer.getReply());
                }
                return Mono.just(answer);
            }
        }

        // "무청이 뭐야?"처럼 재료가 무엇인지 묻는 질문은 일반 대화 LLM 대신 검토된 자료의 원문으로 답합니다(지어내지 않게).
        if (!isRecipeRequestIntent && !isDetailFollowUp && !structuredAgentFollowUp && !recipeAgentInitialRequest
                && intent != ChatIntentClassifier.ChatIntent.MENU_RECOMMENDATION) {
            Optional<IngredientInfoService.Answer> ingredientAnswer = ingredientInfoService.answer(request.getMessage());
            if (ingredientAnswer.isPresent()) {
                String reply = chatSafetyContextService.withQuestionAllergyCaution(
                        safetyContext, userText(request), ingredientAnswer.get().reply());
                if (chatSession != null) {
                    saveChatMessage(chatSession, "user", userText(request));
                    saveChatMessage(chatSession, "model", reply);
                }
                ChatDto.Response response = new ChatDto.Response(sessionId, reply, false, false);
                response.setIngredientInfo(ingredientAnswer.get().info());
                return Mono.just(response);
            }
            // 보관·해동·세척·독버섯 같은 요리 상식은 공공기관 자료의 원문으로만 답하고, 근거가 없으면 지어내지 않고 보류합니다.
            Optional<CookingInfoService.Answer> cookingAnswer = cookingInfoService.answer(userText(request));
            if (cookingAnswer.isPresent()) {
                String reply = chatSafetyContextService.withQuestionAllergyCaution(
                        safetyContext, userText(request), cookingAnswer.get().reply());
                if (chatSession != null) {
                    saveChatMessage(chatSession, "user", userText(request));
                    saveChatMessage(chatSession, "model", reply);
                }
                ChatDto.Response response = new ChatDto.Response(sessionId, reply, false, false);
                response.setIngredientInfo(cookingAnswer.get().info());
                return Mono.just(response);
            }
        }

        // 승인 레시피가 없을 때만 Recipe Agent로 넘깁니다(승인 레시피가 항상 우선).
        if ((structuredAgentFollowUp || recipeAgentInitialRequest) && approvedRecipe.isEmpty()) {
            if (chatSession != null) {
                saveChatMessage(chatSession, "user", userText(request));
            }
            return recipeAgentOrchestrator.handle(authenticatedUserIdValue, sessionId, request, safetyContext)
                    .map(response -> {
                        if (chatSession != null) {
                            chatRecipeCardService.saveModelReply(chatSession, response,
                                    ChatRecipeCardService.CardContext.agent(response));
                        }
                        chatSafetyContextService.withBasis(response, authenticatedUserId, safetyContext,
                                PersonalizationBasis.Path.SOURCED);
                        return response;
                    });
        }

        // 2. 입력 정규화 (자연어 질문에서 핵심 요리명만 추출)
        String normalizedTitle = !isRecipeRequestIntent ? ""
                : classifiedRecipeRequest ? classifiedRecipeTitle : recipeNormalizer.normalize(request.getMessage());

        // 3. DB 조회 (정규화된 제목 기반)
        List<Recipe> trustedRecipes = (isRecipeRequestIntent && !normalizedTitle.isBlank())
                ? findTrustedRecipesSafely(normalizedTitle)
                : List.of();
        boolean hasTrustedRecipe = !trustedRecipes.isEmpty();

        // 레시피 생성 전에 요리 이름/후보 레시피가 알레르기와 충돌하는지 먼저 확인하고, 충돌하면 즉시 차단합니다.
        if (isRecipeRequestIntent) {
            List<Recipe> allergyCandidates = approvedRecipe
                    .map(List::of)
                    .orElse(trustedRecipes);
            Optional<String> allergyBlockedReply = buildAllergyConflictReply(
                    normalizedTitle,
                    allergyCandidates,
                    safetyContext,
                    request.getMessage());
            if (allergyBlockedReply.isPresent()) {
                if (chatSession != null) {
                    saveChatMessage(chatSession, "user", userText(request));
                    saveChatMessage(chatSession, "model", allergyBlockedReply.get());
                }
                return Mono.just(new ChatDto.Response(
                        chatSession != null ? chatSession.getId() : null,
                        allergyBlockedReply.get(),
                        false,
                        false));
            }
        }
        // 승인 레시피 경로: LLM으로 새로 만들지 않고, 검수된 레시피를 요청(인분 등)에 맞게 렌더링해 보여 줍니다.
        if (approvedRecipe.isPresent()) {
            ApprovedRecipeService.RenderedRecipe rendered;
            try {
                Recipe recipe = approvedRecipe.get();
                rendered = approvedRecipeService.renderApprovedRecipe(
                        recipe,
                        request.getMessage());
            // 렌더링할 수 없는 요청(지원하지 않는 조정 등)은 예외 메시지를 그대로 안내합니다.
            } catch (IllegalArgumentException | IllegalStateException error) {
                if (chatSession != null) {
                    saveChatMessage(chatSession, "user", userText(request));
                    saveChatMessage(chatSession, "model", error.getMessage());
                }
                return Mono.just(new ChatDto.Response(sessionId, error.getMessage(), false, false));
            }
            var medication = chatSafetyContextService.assessRecipeMedication(safetyContext, rendered.recipe());
            if (medication.avoid()) {
                String reply = medication.blockedRecipeReply();
                if (chatSession != null) {
                    saveChatMessage(chatSession, "user", userText(request));
                    saveChatMessage(chatSession, "model", reply);
                }
                return Mono.just(new ChatDto.Response(sessionId, reply, false, false));
            }
            List<String> safetyNotes = chatSafetyContextService.buildRecipeSafetyNotes(
                    authenticatedUserId, safetyContext, rendered.recipe(), medication);
            // 카드를 먼저 만든 뒤 모델 답변과 함께 저장합니다(저장한 카드 = 응답으로 보낸 카드).
            ChatDto.Response response = new ChatDto.Response(
                    sessionId,
                    rendered.reply(),
                    chatSession != null,
                    false);
            ChatDto.RecipeCard card = recipeResponseSanitizer.buildRecipeCard(rendered.recipe(), safetyNotes);
            card.setSources(ApprovedRecipeService.sourceLinks(rendered));
            response.setRecipe(card);
            if (chatSession != null) {
                saveChatMessage(chatSession, "user", userText(request));
                chatFollowUpService.saveApprovedRecipeState(
                        authenticatedUserIdValue,
                        chatSession.getId(),
                        rendered);
                chatRecipeCardService.saveModelReply(chatSession, response,
                        ChatRecipeCardService.CardContext.approved(rendered));
            }
            chatSafetyContextService.withBasis(response, authenticatedUserId, safetyContext, PersonalizationBasis.Path.RULES);
            return Mono.just(response);
        }

        // 이후 LLM 호출에 쓸 시스템 프롬프트(참고 레시피 + 건강 정보)를 조립합니다.
        if (hasTrustedRecipe) {
            appendTrustedRecipeContext(systemContext, trustedRecipes);
        }

        appendSafetyContext(systemContext, safetyContext);

        // 사용자 메시지는 개인화 실패 처리보다 먼저 한 번만 저장합니다.
        if (authenticatedUserId.isPresent()) {
            Long userIdLong = authenticatedUserId.get();
            saveChatMessage(chatSession, "user", userText(request));
            Optional<ChatDto.Response> personalizedReply = Optional.empty();
            try {
                personalizedReply = preparePersonalizedReply(userIdLong, chatSession, request, safetyContext,
                        isDetailFollowUp, isRecipeRequestIntent, systemContext);
            } catch (Exception e) {
                logRequestFailure(intent.name(), request.getMessage(), "PERSONALIZATION_CONTEXT_FAILED", e);
            }
            if (personalizedReply.isPresent()) {
                ChatDto.Response response = personalizedReply.get();
                chatRecipeCardService.saveModelReply(chatSession, response, ChatRecipeCardService.CardContext.variant());
                chatSafetyContextService.withBasis(response, authenticatedUserId, safetyContext, PersonalizationBasis.Path.RULES);
                return Mono.just(response);
            }
        } else if (!isRecipeRequestIntent) {
            // 게스트의 "양파 빼줘", "돼지고기 빼고 2인분으로 바꿔줘"도 앱이 보낸 대화 기록의 직전 레시피에 규칙으로 적용합니다.
            // 일반 대화로 넘기면 LLM이 레시피를 새로 써서 안내 문구로 바뀌었습니다(2026-11-12 베타).
            Optional<ChatDto.Response> guestEdit = chatFollowUpService.buildIngredientEditFollowUp(
                    null, null, request, safetyContext);
            if (guestEdit.isPresent()) {
                chatSafetyContextService.withBasis(guestEdit.get(), authenticatedUserId, safetyContext,
                        PersonalizationBasis.Path.RULES);
                return Mono.just(guestEdit.get());
            }
        }

        // 근거 수집(RAG: 검색 증강 생성). 레시피 요청일 때만 DB/외부 검색을 하고, 아니면 빈 근거로 대신합니다.
        Mono<RecipeEvidenceService.RagData> ragDataMono = isRecipeRequestIntent
                ? recipeEvidenceService.resolve(
                        normalizedTitle,
                        trustedRecipes,
                        intent.name(),
                        safetyContext == null ? List.of()
                                : ExternalSearchQueryPolicy.privateTerms(safetyContext.chronicConditions(), safetyContext.medications()))
                : Mono.just(new RecipeEvidenceService.RagData(
                        SearchEngine.SearchStatus.SUCCESS,
                        "",
                        "",
                        "none"));

        final Long userIdForWork = authenticatedUserId.orElse(null);
        final Long sessionIdForWork = chatSession != null ? chatSession.getId() : null;

        return ragDataMono.flatMap(ragData -> {
            // 신뢰할 근거를 찾지 못하면 LLM이 지어내지 않도록 레시피 생성을 거부합니다.
            if (isRecipeRequestIntent && ragData.status() != SearchEngine.SearchStatus.SUCCESS) {
                String rejectReply = ragData.status() == SearchEngine.SearchStatus.FAILED
                        ? buildRecipeValidationFailureReply(normalizedTitle, ragData.status())
                        : "죄송합니다. 신뢰할 수 있는 레시피 정보를 찾지 못했습니다. 다른 음식이나 정통 레시피를 물어봐 주세요.";
                saveChatMessage(chatSession, "model", rejectReply);
                return Mono.just(new ChatDto.Response(sessionIdForWork, rejectReply, false, false));
            }

            if (!ragData.systemContextSnippet().isEmpty()) {
                systemContext.append(ragData.systemContextSnippet());
            }

            final String finalMessage = systemContext.length() > 0 ? request.getMessage() + systemContext : request.getMessage();
            List<ChatDto.Message> history = resolveHistoryForAi(chatSession, request);

            // 레시피 요청: 구조화 레시피 생성 파이프라인(생성 → 알레르기 검사 → 검증 → 복구 → 저장)으로 처리합니다.
            if (isRecipeRequestIntent && !normalizedTitle.isBlank()) {
                RecipeGenerationRequest generationRequest = recipeGenerationCoordinator.buildCreationRequest(
                        request,
                        normalizedTitle,
                        trustedRecipes,
                        ragData.rawSearchContext(),
                        ragData.source(),
                        safetyContext);
                return buildStructuredRecipeResponse(
                        generationRequest,
                        safetyContext,
                        authenticatedUserId,
                        sessionIdForWork,
                        ragData.status())
                        .map(response -> {
                            if (chatSession != null) {
                                chatRecipeCardService.saveModelReply(chatSession, response,
                                        ChatRecipeCardService.CardContext.aiGenerated(ragData, trustedRecipes));
                            }
                            chatSafetyContextService.withBasis(response, authenticatedUserId, safetyContext,
                                    PersonalizationBasis.Path.GENERATED);
                            return response;
                        });
            }

            // 일반 대화: LLM 답변을 그대로 쓰되, 레시피 요청이 아닌데 레시피 형태로 답했다면 검증되지 않은 레시피이므로 안내 문구로 바꿉니다.
            // 레시피 요청인데 요리 이름을 못 뽑은 경우만 검색 근거 레시피 지시문을 쓰고, 나머지는 일반 대화 지시문을 씁니다.
            LlmService.Task task = isRecipeRequestIntent ? LlmService.Task.RECIPE_FROM_SEARCH : LlmService.Task.CONVERSATION;
            boolean stream = onDelta != null && task == LlmService.Task.CONVERSATION
                    && intent == ChatIntentClassifier.ChatIntent.GENERAL_CHAT && !isDetailFollowUp
                    && !safetyContext.hasAny() && ChatTextPreview.isEligible(userText(request), history);
            Mono<String> answer = stream
                    ? llmService.streamConversation(finalMessage, history, new ChatTextPreview(this::looksLikeRecipeResponse, onDelta)::accept)
                    : llmService.getChatResponse(task, finalMessage, history);
            return answer
                    .map(reply -> {
                        String responseReply = reply;
                        if (!isLlmUnavailableReply(reply) && looksLikeRecipeResponse(reply)) {
                            logRequestFailure(intent.name(), request.getMessage(), "NON_RECIPE_INTENT_RECIPE_OUTPUT", null);
                            responseReply = buildNonRecipeIntentReply(intent, request.getMessage(),
                                    previousDishFromHistory(request.getHistory()));
                        }
                        // 일반 대화 답변은 검증기를 거치지 않으므로 등록 알레르겐이 보이면 주의 문구를 붙입니다.
                        if (!isLlmUnavailableReply(reply)) {
                            responseReply = chatSafetyContextService.appendAllergyCautionIfMentioned(
                                    safetyContext, responseReply);
                        }
                        if (chatSession != null) {
                            saveChatMessage(chatSession, "model", responseReply);
                        }
                        return new ChatDto.Response(sessionIdForWork, responseReply, false, false);
                    });
        });
    }

    /** 후속 응답과 개인화 문맥만 준비합니다. 답변의 DB 저장은 호출자의 폴백 경계 밖에서 수행합니다. */
    private Optional<ChatDto.Response> preparePersonalizedReply(
            Long userIdLong, ChatSession chatSession, ChatDto.Request request, SafetyContext safetyContext,
            boolean isDetailFollowUp, boolean isRecipeRequestIntent, StringBuilder systemContext) {
        if (isAlternativeExclusionRecipeRequest(request.getMessage())) {
            Optional<ChatDto.Response> alternativeResponse = buildAlternativeRecipeExcludingIngredients(userIdLong, chatSession, request, safetyContext);
            if (alternativeResponse.isPresent()) {
                return alternativeResponse;
            }
        }

        if (isIngredientSubstitutionFollowUp(request.getMessage())) {
            Optional<ChatDto.Response> substitutionResponse = buildRecipeSubstitutionFollowUp(
                    userIdLong, chatSession, request, safetyContext);
            if (substitutionResponse.isPresent()) {
                return substitutionResponse;
            }
        }

        // "양파 빼줘", "깻잎 말고 상추 넣어줘", "치즈 넣어줘": 직전 레시피에 규칙으로 적용합니다.
        // 일반 대화로 넘기면 LLM이 검증 없는 레시피를 새로 써서 막히고 70~100초가 걸렸습니다(2026-10-09).
        Optional<ChatDto.Response> ingredientEditResponse = chatFollowUpService.buildIngredientEditFollowUp(
                userIdLong, chatSession, request, safetyContext);
        if (ingredientEditResponse.isPresent()) {
            return ingredientEditResponse;
        }

        if (isDetailFollowUp) {
            Optional<ChatDto.Response> detailedResponse = buildDetailedRecipeFollowUp(userIdLong, chatSession, request);
            if (detailedResponse.isPresent()) {
                return allergyBlockedFollowUp(detailedResponse.get(), safetyContext,
                        chatFollowUpService.previousRecipeTexts(userIdLong, chatSession, request)).or(() -> detailedResponse);
            }
        }

        // 1. 건강검진 분석
        if (!chatSafetyContextService.appendLatestCheckupContext(systemContext, userIdLong)) {
            String unavailableReply = "건강 정보를 안전하게 확인하지 못해 개인화 레시피를 제공하지 않았습니다. 잠시 후 다시 시도해 주세요.";
            return Optional.of(new ChatDto.Response(
                    chatSession != null ? chatSession.getId() : null,
                    unavailableReply,
                    false,
                    false));
        }

        // 2. 작업 세션
        chatFollowUpService.appendWorkSessionContext(
                userIdLong, chatSession.getId(), request.getMessage(), systemContext);

        if (!isRecipeRequestIntent) {
            systemContext.append("\n=== 일반 대화 ===\n");
            systemContext.append("사용자가 인사, 자기소개 요청, 잡담을 한 경우 레시피를 만들지 말고 Salus를 짧게 소개하며 자연스럽게 답하세요.\n");
            systemContext.append("사용자가 메뉴 추천만 원하면 조리법을 쓰지 말고 메뉴 후보와 이유만 짧게 답하세요. 사용자가 불만을 말하면 인정하고 더 쉬운 대안으로 전환하세요.\n");
            systemContext.append("정체를 묻지 않은 일반 질문에는 자기소개를 반복하지 마세요.\n");
            systemContext.append("================\n");
        }
        return Optional.empty();
    }

    private boolean hasStructuredAgentSession(Long userId, Long chatSessionId) {
        return chatFollowUpService.hasStructuredAgentSession(userId, chatSessionId);
    }

    private boolean isRecipeAgentFollowUpCandidate(String message) {
        return chatFollowUpService.isRecipeAgentFollowUpCandidate(message);
    }

    /**
     * 요청 실패를 로그로 남깁니다.
     * 개인정보 보호를 위해 메시지 원문 대신 길이와 SHA-256 해시만 기록합니다(같은 메시지인지 비교는 가능).
     */
    private void logRequestFailure(String intent, String message, String failureCategory, Throwable error) {
        String value = message == null ? "" : message;
        log.warn("[ChatEvent] requestId={}, intent={}, messageLength={}, messageHash={}, failureCategory={}, exceptionClass={}",
                requestId(),
                intent == null || intent.isBlank() ? "UNKNOWN" : intent,
                value.length(),
                messageHash(value),
                failureCategory,
                error == null ? "none" : error.getClass().getSimpleName());
    }

    // RequestIdFilter가 MDC에 넣어 둔 요청 ID를 꺼냅니다.
    private String requestId() {
        String requestId = MDC.get("requestId");
        return requestId == null || requestId.isBlank() ? "unavailable" : requestId;
    }

    private String messageHash(String message) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((message == null ? "" : message).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return "hash-unavailable";
        }
    }

    // 이하 private 메서드들은 대부분 전담 서비스로 호출을 넘기는 위임 메서드입니다.
    private Mono<ChatDto.Response> buildStructuredRecipeResponse(
            RecipeGenerationRequest generationRequest,
            SafetyContext safetyContext,
            Optional<Long> authenticatedUserId,
            Long sessionId,
            SearchEngine.SearchStatus ragStatus) {
        return recipeGenerationCoordinator.buildStructuredRecipeResponse(
                generationRequest, safetyContext, authenticatedUserId, sessionId, ragStatus);
    }

    public List<ChatDto.Message> resolveHistoryForAi(ChatSession session, ChatDto.Request request) {
        return chatSessionService.resolveHistoryForAi(session, request);
    }

    private SafetyContext buildSafetyContext(Optional<Long> authenticatedUserId, ChatDto.Request request) {
        return chatSafetyContextService.build(authenticatedUserId, request);
    }

    private void appendSafetyContext(StringBuilder systemContext, SafetyContext safetyContext) {
        chatSafetyContextService.appendPromptContext(systemContext, safetyContext);
    }

    private Optional<String> buildAllergyConflictReply(
            String requestedTitle,
            List<Recipe> trustedRecipes,
            SafetyContext safetyContext,
            String requestMessage) {
        return chatSafetyContextService.buildAllergyConflictReply(
                requestedTitle, trustedRecipes, safetyContext, requestMessage);
    }

    private List<String> findAllergyConflicts(
            SafetyContext safetyContext,
            String title,
            Recipe recipe,
            String requestMessage) {
        return chatSafetyContextService.findAllergyConflicts(
                safetyContext, title, recipe, requestMessage);
    }

    // 저장된 레시피를 다시 쓰는 후속 답변이 이번 요청의 알레르기와 충돌하면 차단 답변으로 바꿉니다(2026-11-06 보안 점검).
    // 답변 본문뿐 아니라 레시피 카드의 제목·재료·조리 순서도 봅니다.
    // 바탕이 된 직전 레시피(제목·재료·조리 순서)도 함께 봅니다. 재료가 빠진 짧은 답(시간·불 세기)도 바탕 레시피가 충돌하면 막습니다.
    private Optional<ChatDto.Response> allergyBlockedFollowUp(ChatDto.Response response, SafetyContext safetyContext,
            List<String> previousRecipeTexts) {
        List<String> texts = new ArrayList<>(previousRecipeTexts == null ? List.of() : previousRecipeTexts);
        String title = null;
        if (response.getReply() != null) {
            texts.add(response.getReply());
        }
        if (response.getRecipe() != null) {
            title = response.getRecipe().getTitle();
            if (title != null) {
                texts.add(title);
            }
            if (response.getRecipe().getIngredients() != null) {
                texts.addAll(response.getRecipe().getIngredients());
            }
            if (response.getRecipe().getSteps() != null) {
                texts.addAll(response.getRecipe().getSteps());
            }
        }
        return chatSafetyContextService.blockFollowUpIfAllergyConflict(safetyContext, title, texts)
                .map(reply -> new ChatDto.Response(response.getSessionId(), reply, false, false));
    }

    private Optional<ChatDto.Response> buildDetailedRecipeFollowUp(
            Long userId, ChatSession chatSession, ChatDto.Request request) {
        return chatFollowUpService.buildDetailedRecipeFollowUp(userId, chatSession, request);
    }

    private Optional<ChatDto.Response> buildRecipeSubstitutionFollowUp(
            Long userId,
            ChatSession chatSession,
            ChatDto.Request request,
            SafetyContext safetyContext) {
        return chatFollowUpService.buildRecipeSubstitutionFollowUp(
                userId, chatSession, request, safetyContext);
    }

    private Optional<ChatDto.Response> buildAlternativeRecipeExcludingIngredients(
            Long userId,
            ChatSession chatSession,
            ChatDto.Request request,
            SafetyContext safetyContext) {
        return chatFollowUpService.buildAlternativeRecipeExcludingIngredients(
                userId, chatSession, request, safetyContext);
    }

    public Optional<ChatDto.Response> saveCurrentRecommendation(
            Long userId, ChatSession chatSession, String saveRequest) {
        return chatFollowUpService.saveCurrentRecommendation(userId, chatSession, saveRequest);
    }

    private boolean isAlternativeExclusionRecipeRequest(String message) {
        return chatFollowUpService.isAlternativeExclusionRecipeRequest(message);
    }

    private boolean isRecipeDetailFollowUp(String message) {
        return chatFollowUpService.isRecipeDetailFollowUp(message);
    }

    private boolean isIngredientSubstitutionFollowUp(String message) {
        return chatFollowUpService.isIngredientSubstitutionFollowUp(message);
    }

    private boolean isSaveToCalendarRequest(String message) {
        return chatFollowUpService.isSaveToCalendarRequest(message);
    }

    private void appendTrustedRecipeContext(StringBuilder systemContext, List<Recipe> recipes) {
        recipeEvidenceService.appendTrustedRecipeContext(systemContext, recipes);
    }

    private Mono<SearchEngine.SearchResponse> searchOfficialThenWeb(String requestedTitle) {
        return recipeEvidenceService.searchOfficialThenWeb(requestedTitle);
    }

    private List<Recipe> findTrustedRecipesSafely(String message) {
        return recipeEvidenceService.findTrustedRecipesSafely(message);
    }

    private List<String> cleanRecipeValues(List<String> values) {
        return recipeResponseSanitizer.cleanRecipeValues(values);
    }

    private List<String> beginnerFriendlySteps(Recipe recipe) {
        return recipeResponseSanitizer.beginnerFriendlySteps(recipe);
    }

    private boolean looksLikeRecipeResponse(String reply) {
        return recipeResponseSanitizer.looksLikeRecipeResponse(reply);
    }

    // "알려줘", "만들어줘" 같은 직접 요청 표현이나 승인 레시피 조정 표현이 있으면 true입니다.
    /**
     * "로제떡볶이로 바꿔줘"는 직전 레시피 수정이 아니라 다른 요리 요청입니다. 바꿀 이름이 승인 레시피(또는 그 변형)이거나
     * 웹 근거가 저장된 요리일 때만 "로제떡볶이 레시피 알려줘"로 바꿔 레시피 요청 경로로 보냅니다.
     * 일반 대화로 두면 LLM이 검증 없는 레시피를 써서 막혔습니다(2026-10-09 실전 평가).
     */
    private void rewriteDishSwitchRequest(ChatDto.Request request) {
        if (request == null) {
            return;
        }
        IngredientEdits.dishSwitchTarget(request.getMessage())
                .filter(target -> approvedRecipeService.namesApprovedDishOrVariant(target)
                        || knownWebDishLookup.hasStoredSource(target))
                .ifPresent(target -> request.setMessage(target + " 레시피 알려줘"));
    }

    /**
     * 직전 레시피의 핵심 재료를 빼 달라는 후속 요청을 "돼지고기 빼고 김치찌개 2인분 레시피 알려줘"로 바꿔 레시피 요청 경로로 보냅니다.
     * 규칙으로 지우면 그 재료를 위한 단계가 남기 때문입니다(판단은 {@link ChatFollowUpService#coreRemovalRecipeRequest}).
     * 로그인 사용자는 본인의 작업 세션이나 최근 저장 카드에서, 게스트는 대화 기록에서 읽습니다.
     */
    private void rewriteCoreRemovalRequest(Optional<Long> authenticatedUserId, ChatDto.Request request) {
        if (request == null) {
            return;
        }
        Long userId = authenticatedUserId.orElse(null);
        chatFollowUpService.coreRemovalRecipeRequest(userId, userId == null ? null : request.getSessionId(), request)
                .ifPresent(request::setMessage);
    }

    // 조리 도구를 바꾸는 질문입니다: "오븐 없는데 전자레인지로는 안돼?", "에어프라이어로 해도 돼?". 새로 쓸 도구를 잡습니다.
    private static final Pattern EQUIPMENT_SWITCH = Pattern.compile(
            "(전자레인지|에어\\s*프라이어|에프|프라이팬|후라이팬|냄비|찜기|밥솥|토스터\\s*오븐|토스터기|오븐|그릴)\\s*(?:으로|로)"
                    + "\\s*(?:는|도|만)?\\s*(?:안\\s*돼|안\\s*되|돼|되|해도|하면|가능|만들|구워|구울|할\\s*수|어떻게|\\?|$)");
    private static final Pattern PREVIOUS_DISH_LINE = Pattern.compile("요리명:\\s*([^\\n]+)");

    /**
     * 직전 레시피의 조리 도구를 바꾸는 질문을 "전자레인지 마늘빵 레시피 알려줘"로 바꿔 출처에서 다시 찾게 합니다.
     * 원문에 없는 조리법을 LLM이 지어내지 않게 하기 위해서입니다(2026-10-14 마늘빵: 일반 대화로 가서 안내문만 받음).
     */
    private void rewriteEquipmentSwitchRequest(ChatDto.Request request) {
        if (request == null || request.getMessage() == null || request.getMessage().contains("레시피")) {
            return;
        }
        Matcher matcher = EQUIPMENT_SWITCH.matcher(request.getMessage());
        if (!matcher.find()) {
            return;
        }
        String dish = previousDishFromHistory(request.getHistory());
        if (dish == null || dish.isBlank()) {
            return;
        }
        String equipment = matcher.group(1).replaceAll("\\s+", "");
        equipment = equipment.equals("에프") ? "에어프라이어" : equipment.equals("후라이팬") ? "프라이팬" : equipment;
        request.setMessage(equipment + " " + dish + " 레시피 알려줘");
    }

    // 인분을 바꿔 달라는 말("1인분으로", "두 인분", "3인용", "혼자 먹을")
    private static final Pattern SERVINGS_CHANGE = Pattern.compile(
            "(?:\\d{1,2}|한|두|세|네|다섯)\\s*(?:인분|인용)|혼자\\s*(?:먹|만들)");

    /**
     * 요리 이름 없이 인분만 바꿔 달라는 말("1인분으로 다시 알려줘")을 직전 요리의 레시피 요청으로 바꿔 출처에서 다시 찾게 합니다
     * (출처 레시피는 원문 인분을 알면 분량을 비율대로 바꿈). 2026-10-17 로컬 확인: 게스트의 이 말이 일반 대화로 가서
     * 54초 뒤 "조금만 더 말해 주세요" 안내만 나감.
     */
    private void rewriteServingsRequest(ChatDto.Request request) {
        String message = request == null ? null : request.getMessage();
        if (message == null || message.length() > 40 || message.contains("레시피")
                || !SERVINGS_CHANGE.matcher(message).find()) {
            return;
        }
        // "양파 빼고 1인분으로"처럼 재료 수정이 함께 있으면 재료 수정 처리가 인분까지 반영하므로 여기서 바꾸지 않습니다
        // (Codex 검토: 바꾸면 "레시피"가 들어가 재료 수정 처리에 닿지 못함).
        if (IngredientEdits.parse(message).isPresent()) {
            return;
        }
        String dish = previousDishFromHistory(request.getHistory());
        if (dish == null || dish.isBlank() || message.replaceAll("\\s+", "").contains(dish.replaceAll("\\s+", ""))) {
            return;
        }
        request.setMessage(dish + " 레시피 " + message.trim());
    }

    // 대화 기록의 마지막 레시피 답에서 요리 이름을 찾습니다("- 요리명: 마늘빵"). 없으면 null입니다.
    static String previousDishFromHistory(List<ChatDto.Message> history) {
        if (history == null) {
            return null;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ChatDto.Message message = history.get(i);
            if (message == null || !"model".equals(message.getRole()) || message.getContent() == null) {
                continue;
            }
            Matcher matcher = PREVIOUS_DISH_LINE.matcher(message.getContent());
            if (matcher.find()) {
                return matcher.group(1).trim();
            }
        }
        return null;
    }

    // 대화 기록에 남길 사용자 문장입니다. 멈춘 질문과 합친 요청이면 사용자가 실제로 보낸 새 메시지를 남깁니다
    // (멈춘 질문은 이미 따로 저장되어 있어 화면과 기록이 같게 됩니다).
    private static String userText(ChatDto.Request request) {
        return request.getOriginalMessage() != null && !request.getOriginalMessage().isBlank()
                ? request.getOriginalMessage()
                : request.getMessage();
    }

    // 메뉴 추천 요청에 구체적인 요리 이름이 있는지 봅니다. 요청 표현을 뗀 뒤 남은 말이 없거나 메뉴 종류만 가리키면 false입니다.
    private boolean namesDish(String message) {
        String dish = recipeNormalizer.normalize(message);
        return !dish.isBlank() && !GENERIC_MENU_WORDS.matcher(dish).find();
    }

    // 메뉴 추천 답의 후보 줄입니다: "1. **계란말이** – 단백질이…", "2. 오트밀 - …".
    private static final Pattern MENU_CANDIDATE_LINE = Pattern.compile(
            "(?m)^\\s*([1-9])[.)]\\s*\\**\\s*([가-힣a-zA-Z0-9][가-힣a-zA-Z0-9 +&]{1,19}?)\\s*\\**\\s*(?:[–—:-]|\\(|$)");
    private static final Pattern MENU_PICK_ORDINAL = Pattern.compile("([1-9])\\s*번|(첫|두|세|네|다섯)\\s*번\\s*째");
    private static final List<String> ORDINAL_WORDS = List.of("첫", "두", "세", "네", "다섯");
    private static final String ASK_RECIPE_TARGET = "어떤 요리의 레시피를 알려드릴까요?";
    private static final Pattern RECIPE_REFERENCE_WORDS = Pattern.compile(
            "(?:그래|응|네|예|좋아|좋아요|그럼|그러면|그(?:거|것|음식|요리)(?:으로|의)?|그걸|좀|다시)(?=$|[\\s,])");

    private static boolean isUnnamedRecipeRequest(String normalized) {
        if (normalized == null) return false;
        String words = SERVINGS_CHANGE.matcher(normalized).replaceAll(" ");
        return RECIPE_REFERENCE_WORDS.matcher(words).replaceAll("").replaceAll("[\\s,]+", "").isEmpty();
    }

    /**
     * 메뉴 추천 바로 뒤에 후보 하나를 고른 말("계란말이로 할게", "2번 알려줘")을 "계란말이 레시피 알려줘"로 바꿔 출처에서 찾게 합니다.
     * 일반 대화로 가면 "음식명과 함께 '레시피'라고 말해 주세요" 안내만 받았습니다(2026-10-15).
     * 짧은 후속 메시지에서 바로 앞 답의 후보를 찾습니다.
     */
    static String menuPickFromHistory(String message, List<ChatDto.Message> history) {
        if (message == null || message.isBlank() || message.length() > 45) {
            return null;
        }
        java.util.Map<Integer, String> candidates = menuCandidates(history);
        if (candidates.isEmpty()) {
            return null;
        }
        // 두 후보를 함께 말하면("2번 말고 1번", "샌드위치 말고 계란말이로") 마지막에 말한 후보를 고릅니다.
        // 예전에는 목록 순서대로 처음 맞은 후보를 골라 "말고" 앞의 후보를 답했습니다(2026-10-17 리뷰).
        String compact = message.replaceAll("\\s+", "");
        String picked = null;
        int pickedAt = -1;
        // 요리명을 적은 레시피 요청은 원래 문장을 유지합니다.
        int recipeWord = message.indexOf("레시피");
        for (String candidate : recipeWord >= 0 ? List.<String>of() : candidates.values()) {
            int at = compact.lastIndexOf(candidate.replaceAll("\\s+", ""));
            if (at > pickedAt) {
                picked = candidate;
                pickedAt = at;
            }
        }
        Matcher ordinal = MENU_PICK_ORDINAL.matcher(message);
        if (recipeWord >= 0) {
            String prefix = message.substring(0, recipeWord).trim();
            if (!MENU_PICK_ORDINAL.matcher(prefix).lookingAt()) return null;
            String remainder = MENU_PICK_ORDINAL.matcher(prefix).replaceAll("");
            remainder = SERVINGS_CHANGE.matcher(remainder).replaceAll("");
            if (!remainder.replaceAll("(?:으로|에서|의|거|것|말고|대신|[\\s,])", "").isEmpty()) return null;
            ordinal.region(0, recipeWord);
        }
        while (ordinal.find()) {
            int index = ordinal.group(1) != null
                    ? Integer.parseInt(ordinal.group(1))
                    : ORDINAL_WORDS.indexOf(ordinal.group(2)) + 1;
            int at = compact.indexOf(ordinal.group().replaceAll("\\s+", ""));
            if (candidates.containsKey(index) && at >= pickedAt) {
                picked = candidates.get(index);
                pickedAt = at;
            }
        }
        return picked;
    }

    // 바로 앞 답의 메뉴 후보 번호와 이름입니다.
    private static java.util.Map<Integer, String> menuCandidates(List<ChatDto.Message> history) {
        String lastModelReply = lastModelReply(history);
        if (lastModelReply == null || lastModelReply.contains("요리명:")) {
            return java.util.Map.of();
        }
        java.util.Map<Integer, String> candidates = new java.util.LinkedHashMap<>();
        Matcher line = MENU_CANDIDATE_LINE.matcher(lastModelReply);
        while (line.find()) {
            candidates.putIfAbsent(Integer.parseInt(line.group(1)), line.group(2).trim());
        }
        return candidates;
    }

    private static String lastModelReply(List<ChatDto.Message> history) {
        if (history == null) {
            return null;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            ChatDto.Message item = history.get(i);
            if (item != null && "model".equals(item.getRole()) && item.getContent() != null) {
                return item.getContent();
            }
        }
        return null;
    }

    private void rewriteMenuPickRequest(ChatDto.Request request) {
        if (request == null) {
            return;
        }
        String rewritten = menuPickRequest(request.getMessage(), request.getHistory());
        if (rewritten != null) {
            request.setMessage(rewritten);
        }
    }

    private static String resolveRecipeReference(ChatDto.Request request) {
        String previous = lastModelReply(request.getHistory());
        if (previous == null) return null;
        Matcher dish = PREVIOUS_DISH_LINE.matcher(previous);
        if (dish.find()) {
            return namedRecipeRequest(dish.group(1).trim(), request.getMessage()).toString();
        }
        if (previous.contains("추천")) {
            var candidates = menuCandidates(request.getHistory());
            if (candidates.size() == 1) {
                return namedRecipeRequest(candidates.values().iterator().next(), request.getMessage()).toString();
            }
        }
        return null;
    }

    /**
     * 후보를 고른 말을 레시피 요청 문장으로 바꿉니다. 같은 말에 있던 빼기 조건("양파 빼고 1번")은 요청 문장에 그대로 남깁니다.
     * 알레르기 언급은 SafetyContext가 원문(sentUserTexts)에서 읽습니다. 후보를 고른 말이 아니면 null입니다.
     */
    static String menuPickRequest(String message, List<ChatDto.Message> history) {
        String pick = menuPickFromHistory(message, history);
        if (pick == null || pick.isBlank()) {
            return null;
        }
        StringBuilder rewritten = namedRecipeRequest(pick, message);
        String compactPick = pick.replaceAll("\\s+", "");
        // "계란말이 말고 오트밀 빵으로"의 "계란말이"는 뺄 재료가 아니라 고르지 않은 후보입니다.
        java.util.Set<String> candidateNames = menuCandidates(history).values().stream()
                .map(name -> name.replaceAll("\\s+", ""))
                .collect(java.util.stream.Collectors.toSet());
        for (String ingredient : InterruptedRequestMerger.exclusions(message)) {
            if (!compactPick.contains(ingredient) && candidateNames.stream().noneMatch(name -> name.contains(ingredient))) {
                rewritten.append(", ").append(ingredient).append(" 빼고");
            }
        }
        return rewritten.toString();
    }

    private static StringBuilder namedRecipeRequest(String dish, String original) {
        var rewritten = new StringBuilder(dish);
        com.salus.healthytable.service.recipeagent.RecipeServingsScaler.requestedServings(original)
                .ifPresent(servings -> rewritten.append(' ').append(servings).append("인분"));
        return rewritten.append(" 레시피 알려줘");
    }

    private static String askForRecipeTarget(java.util.Map<Integer, String> candidates) {
        if (candidates.isEmpty()) return ASK_RECIPE_TARGET;
        return ASK_RECIPE_TARGET + "\n" + candidates.entrySet().stream()
                .map(entry -> entry.getKey() + ". " + entry.getValue())
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    // 이번 요청에서 사용자가 보낸 원문(멈춘 질문 + 새 메시지)을 재작성 전에 한 번만 남깁니다.
    private static void rememberSentUserTexts(ChatDto.Request request) {
        if (request == null || request.getSentUserTexts() != null) {
            return;
        }
        List<String> texts = new ArrayList<>();
        if (request.getInterruptedMessages() != null) {
            request.getInterruptedMessages().stream()
                    .filter(text -> text != null && !text.isBlank())
                    .forEach(texts::add);
        }
        String latest = request.getOriginalMessage() != null ? request.getOriginalMessage() : request.getMessage();
        if (latest != null && !latest.isBlank()) {
            texts.add(latest);
        }
        request.setSentUserTexts(List.copyOf(texts));
    }

    // 요리 이름만 있는 메시지인지 봅니다. 끝의 느낌표·물음표·웃음 표기는 무시하고, 세 단어·20자 이내만 이름으로 봅니다.
    private boolean isBareKnownDishName(String message, boolean approvedMatch) {
        if (message == null) {
            return false;
        }
        // "명란이 안 들어간 계란말이!"처럼 앞에 제외 구절이 있어도 남는 말이 아는 요리면 레시피 요청으로 봅니다.
        String withoutExclusion = BARE_DISH_EXCLUSION.matcher(message.trim()).replaceAll("");
        String name = BARE_DISH_TRAILING.matcher(withoutExclusion.trim()).replaceAll("").trim().replaceAll("\\s+", " ");
        if (!BARE_DISH_NAME.matcher(name).matches() || name.replaceAll("\\s+", "").length() > 20) {
            return false;
        }
        return approvedMatch
                || (!name.equals(message.trim()) && approvedRecipeService.findApprovedMatch(name).isPresent())
                || knownWebDishLookup.hasStoredSource(name);
    }

    /**
     * 요리 이름만 보냈는데 최근 사용자 메시지(3개)에서 같은 요리의 레시피를 물었으면 레시피 요청으로 봅니다.
     * 2026-10-14 "삼겹살 배추찜 레시피 알려줘" 답을 기다리다 화면이 초기화되어 "삼겹살 배추찜"을 다시 보냈더니
     * 일반 대화 LLM으로 감(첫 요청이 아직 저장 전이라 저장된 요리로도 못 찾음).
     */
    private boolean repeatsRecentRecipeRequest(ChatDto.Request request) {
        String message = request.getMessage();
        if (message == null || request.getHistory() == null) {
            return false;
        }
        String name = BARE_DISH_TRAILING.matcher(message.trim()).replaceAll("").trim();
        if (!BARE_DISH_NAME.matcher(name).matches()) {
            return false;
        }
        String compactName = name.replaceAll("\\s+", "");
        if (compactName.length() < 2 || compactName.length() > 20) {
            return false;
        }
        List<ChatDto.Message> userMessages = request.getHistory().stream()
                .filter(item -> item != null && "user".equals(item.getRole()) && item.getContent() != null)
                .toList();
        return userMessages.subList(Math.max(0, userMessages.size() - 3), userMessages.size()).stream()
                .map(item -> item.getContent().replaceAll("\\s+", ""))
                .anyMatch(previous -> previous.contains(compactName)
                        && (previous.contains("레시피") || previous.contains("만드는") || previous.contains("조리법")));
    }

    private boolean isDirectApprovedRecipeRequest(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        if (approvedRecipeService.parseAdjustment(message).isPresent()) {
            return true;
        }
        String compact = message.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        return List.of("알려줘", "알려주세요", "해줘", "해주세요", "만들어줘", "끓여줘")
                .stream()
                .anyMatch(compact::contains);
    }

    private boolean isLlmUnavailableReply(String reply) {
        return recipeResponseSanitizer.isLlmUnavailableReply(reply);
    }

    private String buildRecipeValidationFailureReply(String title, SearchEngine.SearchStatus searchStatus) {
        return recipeGenerationCoordinator.buildRecipeValidationFailureReply(title, searchStatus);
    }

    // 레시피 요청이 아닌데 LLM이 레시피를 쓴 경우, 의도에 맞춰 대신 보여 줄 안내 문구를 고릅니다.
    // 직전 레시피가 있으면 그 요리로 다시 묻는 방법을 알려 줍니다(2026-10-14 마늘빵 "오븐 없는데 전자레인지로는 안돼?"에
    // 질문과 상관없는 "음식명과 함께 '레시피'라고 말해 주세요"가 나감).
    // 직전 레시피의 조리 방법·재료를 바꾸려는 질문("오븐 없는데 전자레인지로는?", "버터 대신 뭐 넣어?")
    private static final Pattern RECIPE_CHANGE_QUESTION = Pattern.compile(
            "대신|바꿔|바꾸|없는데|없으면|없이|빼고|빼면|(?:으로|로)\\s*(?:는|도)?\\s*(?:해도|하면|안\\s*돼|돼|되|가능|만들|구워)");

    private String buildNonRecipeIntentReply(ChatIntentClassifier.ChatIntent intent, String message, String previousDish) {
        // "로메인이 뭐야?"처럼 바꾸려는 질문이 아니면 조리 방법 변경 안내를 붙이지 않습니다(2026-10-17 베타).
        if (previousDish != null && !previousDish.isBlank()
                && message != null && RECIPE_CHANGE_QUESTION.matcher(message).find()) {
            return "조리 방법이나 재료를 바꾸는 내용은 출처 없이 지어서 알려 드리지 않아요. '" + previousDish
                    + "'을(를) 다르게 만드는 방법이 궁금하면 '전자레인지 " + previousDish + " 레시피 알려줘'처럼 말씀해 주시면 출처에서 찾아 드릴게요.";
        }
        if (intent == ChatIntentClassifier.ChatIntent.MENU_RECOMMENDATION) {
            return "좋아요. 메뉴 추천으로만 짧게 도와드릴게요. 상세 레시피가 필요하면 음식명과 함께 '레시피'나 '만드는 법'이라고 말씀해 주세요.";
        }
        if (intent == ChatIntentClassifier.ChatIntent.COOKING_QUESTION) {
            return "요리 관련 질문으로 이해했어요. 상세 레시피가 필요하면 '레시피'나 '만드는 법'을 붙여 요청해 주세요.";
        }
        if (message != null && message.replaceAll("\\s+", "").contains("알려줘")) {
            return "어떤 점이 궁금한지 조금만 더 말해 주세요. 상세 레시피가 필요하면 음식명과 함께 '레시피 알려줘'처럼 요청해 주세요.";
        }
        return "자연스럽게 도와드릴게요. 상세 레시피가 필요하면 음식명과 함께 '레시피'나 '만드는 법'이라고 말씀해 주세요.";
    }

    private void saveToRecipeDbSafely(Recipe parsedRecipe) {
        recipeGenerationCoordinator.saveToRecipeDbSafely(parsedRecipe);
    }
}
