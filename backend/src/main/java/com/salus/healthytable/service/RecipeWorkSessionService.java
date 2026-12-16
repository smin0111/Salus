package com.salus.healthytable.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.salus.healthytable.dto.RecipeWorkSessionDTO;
import com.salus.healthytable.repository.ChatSessionRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 채팅 레시피 작업 세션을 저장·조회하는 서비스입니다.
 *
 * 사용자가 레시피 추천 후 "덜 맵게", "2인분으로" 같은 후속 요청을 보낼 때 직전 레시피 상태를 알아야 하므로
 * (사용자 ID + 채팅방 ID) 단위로 상태를 6시간 동안 보관합니다.
 *
 * 서버 메모리에 저장하고, Redis 저장이 켜진 환경에서는 Redis 사본도 유지합니다.
 */
@Slf4j
@Service
public class RecipeWorkSessionService {

    // TTL(Time To Live): 저장 후 6시간이 지나면 자동으로 만료됩니다.
    static final Duration TTL = Duration.ofHours(6);
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ChatSessionRepository chatSessions;
    private final boolean redisEnabled;
    private final Map<String, StoredWorkSession> fallbackStore = new ConcurrentHashMap<>();

    @Autowired
    public RecipeWorkSessionService(StringRedisTemplate redisTemplate, ObjectMapper objectMapper, Clock clock,
            ChatSessionRepository chatSessions,
            @Value("${app.recipe-work.redis-enabled:true}") boolean redisEnabled) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.chatSessions = chatSessions;
        this.redisEnabled = redisEnabled;
    }

    /**
     * 작업 세션을 조회합니다. Redis에 없거나 Redis 호출이 실패하면 메모리 저장소에서 찾습니다.
     */
    public Optional<RecipeWorkSessionDTO> find(Long userId, Long chatSessionId) {
        if (userId == null || chatSessionId == null) {
            return Optional.empty();
        }

        String key = key(userId, chatSessionId);
        if (!redisEnabled) return findFallback(key);
        try {
            String json = redisTemplate.opsForValue().get(key);
            if (json == null || json.isBlank()) {
                return findFallback(key);
            }
            return Optional.of(objectMapper.readValue(json, RecipeWorkSessionDTO.class));
        } catch (Exception e) {
            return findFallback(key);
        }
    }

    /**
     * 새 레시피를 추천했을 때 호출합니다.
     * 이전 레시피의 ID/버전/인분/맵기 값은 새 추천과 맞지 않으므로 초기화합니다.
     */
    @Transactional
    public RecipeWorkSessionDTO saveRecommendation(Long userId, Long chatSessionId, String recommendation) {
        RecipeWorkSessionDTO state = newRecommendation(userId, chatSessionId, recommendation);
        save(state);
        return state;
    }

    private RecipeWorkSessionDTO newRecommendation(Long userId, Long chatSessionId, String recommendation) {
        RecipeWorkSessionDTO state = find(userId, chatSessionId)
                .orElseGet(() -> RecipeWorkSessionDTO.builder()
                        .userId(userId)
                        .chatSessionId(chatSessionId)
                        .status("RECOMMENDING")
                        .build());

        state.setLastRecommendation(recommendation);
        // 새 추천이 생기면 이전 Recipe Agent 세션은 더는 직전 레시피가 아닙니다. 남겨 두면 승인 레시피 다음의
        // 후속 요청("양파 빼줘")이 예전 Agent 레시피로 처리됩니다. Agent 추천은 saveAgentSession이 다시 채웁니다.
        state.setAgentSession(null);
        state.setRecipeId(null);
        state.setRecipeVersion(null);
        state.setServings(null);
        state.setSpiceLevel(null);
        state.setStatus("RECOMMENDING");
        state.setUpdatedAt(LocalDateTime.now(clock));
        return state;
    }

    /**
     * 승인 카탈로그 레시피를 추천했을 때 호출합니다. 레시피 ID, 버전, 인분 수, 맵기 정도를 함께 저장합니다.
     */
    @Transactional
    public RecipeWorkSessionDTO saveApprovedRecommendation(
            Long userId,
            Long chatSessionId,
            String recommendation,
            Long recipeId,
            Integer recipeVersion,
            Integer servings,
            ApprovedRecipeService.SpiceLevel spiceLevel) {
        RecipeWorkSessionDTO state = newRecommendation(userId, chatSessionId, recommendation);
        state.setRecipeId(recipeId);
        state.setRecipeVersion(recipeVersion);
        state.setServings(servings);
        state.setSpiceLevel(spiceLevel == null ? ApprovedRecipeService.SpiceLevel.NORMAL.name() : spiceLevel.name());
        state.setStatus("APPROVED_RECIPE");
        state.setUpdatedAt(LocalDateTime.now(clock));
        save(state);
        return state;
    }

    /**
     * Recipe Agent 경로의 추천 결과를 저장합니다. agentSession 객체는 JSON으로 저장할 수 있게 Map으로 변환합니다.
     */
    @Transactional
    public RecipeWorkSessionDTO saveAgentSession(
            Long userId,
            Long chatSessionId,
            String recommendation,
            Object agentSession) {
        RecipeWorkSessionDTO state = newRecommendation(userId, chatSessionId, recommendation);
        state.setStatus("RECIPE_AGENT");
        state.setAgentSession(objectMapper.convertValue(agentSession, Map.class));
        state.setUpdatedAt(LocalDateTime.now(clock));
        save(state);
        return state;
    }

    /**
     * "덜 맵게" 같은 수정 요청을 누적하고 상태를 REVISING(수정 중)으로 바꿉니다.
     */
    @Transactional
    public RecipeWorkSessionDTO addModifier(Long userId, Long chatSessionId, String modifier) {
        RecipeWorkSessionDTO state = find(userId, chatSessionId)
                .orElseGet(() -> RecipeWorkSessionDTO.builder()
                        .userId(userId)
                        .chatSessionId(chatSessionId)
                        .status("REVISING")
                        .build());

        state.getModifiers().add(modifier);
        state.setStatus("REVISING");
        state.setUpdatedAt(LocalDateTime.now(clock));
        save(state);
        return state;
    }

    // 작업 세션을 메모리와 Redis 양쪽에서 삭제합니다. Redis 삭제 실패는 무시합니다.
    public void clear(Long userId, Long chatSessionId) {
        String key = key(userId, chatSessionId);
        fallbackStore.remove(key);
        if (!redisEnabled) return;
        try {
            redisTemplate.delete(key);
        } catch (Exception ignored) {
        }
    }

    public void clearAfterCommit(Long userId, Long chatSessionId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            clear(userId, chatSessionId);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                clear(userId, chatSessionId);
            }
        });
    }

    /**
     * 회원 탈퇴 때 그 사용자의 작업 세션을 메모리와 Redis에서 모두 지웁니다.
     * 메모리 사본은 사용자 키 접두어로 모두 지웁니다(만료돼 다시 조회되지 않던 사본 포함).
     * Redis는 넘겨받은 채팅방 키를 먼저 지우고, 예전에 지우지 못한 키가 남았을 수 있어 접두어 SCAN으로 한 번 더 찾습니다.
     * Redis 호출이 실패하면 남은 키는 6시간 TTL로 사라집니다. 실패해도 탈퇴는 되돌리지 않습니다.
     */
    public void clearAllForUser(Long userId, Collection<Long> chatSessionIds) {
        if (userId == null) {
            return;
        }
        String prefix = userKeyPrefix(userId);
        fallbackStore.keySet().removeIf(key -> key.startsWith(prefix));
        if (!redisEnabled) return;

        List<String> knownKeys = chatSessionIds == null ? List.of() : chatSessionIds.stream()
                .filter(Objects::nonNull)
                .map(chatSessionId -> key(userId, chatSessionId))
                .toList();
        try {
            if (!knownKeys.isEmpty()) {
                redisTemplate.delete(knownKeys);
            }
        } catch (Exception e) {
            log.warn("탈퇴 사용자 작업 세션 Redis 삭제 실패(TTL로 만료됨): userId={}", userId);
        }
        try (Cursor<String> cursor = redisTemplate.scan(ScanOptions.scanOptions().match(prefix + "*").count(100).build())) {
            List<String> leftovers = new ArrayList<>();
            while (cursor.hasNext()) {
                leftovers.add(cursor.next());
            }
            if (!leftovers.isEmpty()) {
                redisTemplate.delete(leftovers);
            }
        } catch (Exception e) {
            log.warn("탈퇴 사용자 작업 세션 Redis 검색 실패(TTL로 만료됨): userId={}", userId);
        }
    }

    /**
     * 만료된 메모리 사본을 10분마다 지웁니다. 메모리 사본은 같은 키를 다시 조회할 때만 지워지므로,
     * 다시 조회되지 않는 사본도 TTL을 넘겨 남지 않게 합니다.
     */
    @Scheduled(fixedDelayString = "PT10M", initialDelayString = "PT10M")
    public void purgeExpiredFallbackSessions() {
        fallbackStore.entrySet().removeIf(entry -> entry.getValue().isExpired(clock));
    }

    /**
     * 메모리 저장소에 먼저 저장한 뒤 Redis에도 저장합니다.
     * Redis 저장이 실패해도 요청 자체는 실패시키지 않습니다(메모리 사본으로 계속 동작).
     */
    private void save(RecipeWorkSessionDTO state) {
        // 대화 삭제와 같은 행을 사용합니다. 삭제가 먼저 끝났으면 늦은 요청은 임시 사본을 만들 수 없습니다.
        if (state.getUserId() == null || state.getChatSessionId() == null
                || chatSessions.lockOwnedSession(state.getChatSessionId(), state.getUserId()).isEmpty()) {
            return;
        }
        String key = key(state.getUserId(), state.getChatSessionId());
        fallbackStore.put(key, new StoredWorkSession(copy(state), Instant.now(clock).plus(TTL)));
        if (!redisEnabled) return;
        try {
            redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(state), TTL);
        } catch (JsonProcessingException ignored) {
        } catch (Exception ignored) {
        }
    }

    // 메모리 저장소에서 찾습니다. 만료된 항목이면 지우고 빈 값을 반환합니다.
    private Optional<RecipeWorkSessionDTO> findFallback(String key) {
        StoredWorkSession stored = fallbackStore.get(key);
        if (stored == null) {
            return Optional.empty();
        }
        if (stored.isExpired(clock)) {
            fallbackStore.remove(key, stored);
            return Optional.empty();
        }
        return Optional.of(copy(stored.state()));
    }

    // 저장된 객체를 호출자가 직접 수정하지 못하도록 깊은 복사본을 만듭니다.
    private RecipeWorkSessionDTO copy(RecipeWorkSessionDTO state) {
        return objectMapper.convertValue(state, RecipeWorkSessionDTO.class);
    }

    // Redis 키 형식: salus:recipe-session:{userId}:{chatSessionId}
    private String key(Long userId, Long chatSessionId) {
        return userKeyPrefix(userId) + chatSessionId;
    }

    // 사용자 한 명의 키 접두어. 끝의 ":" 때문에 사용자 1의 접두어가 사용자 10의 키와 겹치지 않습니다.
    private String userKeyPrefix(Long userId) {
        return "salus:recipe-session:" + userId + ":";
    }

    // 메모리 저장소에 보관하는 값(세션 상태 + 만료 시각)
    private record StoredWorkSession(RecipeWorkSessionDTO state, Instant expiresAt) {
        private boolean isExpired(Clock clock) {
            return !Instant.now(clock).isBefore(expiresAt);
        }
    }
}
