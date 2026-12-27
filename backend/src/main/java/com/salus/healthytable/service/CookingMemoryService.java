package com.salus.healthytable.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.salus.healthytable.domain.ChatRecipeCard;
import com.salus.healthytable.domain.RecipeCookingFeedback;
import com.salus.healthytable.dto.CookingMemoryDto;
import com.salus.healthytable.repository.ChatRecipeCardRepository;
import com.salus.healthytable.repository.RecipeCookingFeedbackRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 대화에서 저장한 조리 기억을 본인이 보고 지우는 서비스입니다.
 * 대화 이어 가기(salus.recipe-continuity.enabled)를 꺼도 이미 저장된 기록은 보고 지울 수 있습니다.
 */
@Service
@RequiredArgsConstructor
public class CookingMemoryService {

    static final int PAGE_SIZE = 20;

    private final RecipeCookingFeedbackRepository feedback;
    private final ChatRecipeCardRepository cards;
    private final ObjectMapper mapper;

    @Transactional(readOnly = true)
    public CookingMemoryDto.Page list(Long userId, Long before) {
        // 한 건 더 읽어 다음 쪽이 있는지 봅니다.
        List<RecipeCookingFeedback> rows = feedback.findConfirmedOwned(
                userId, before == null ? Long.MAX_VALUE : before, PageRequest.of(0, PAGE_SIZE + 1));
        boolean more = rows.size() > PAGE_SIZE;
        List<RecipeCookingFeedback> page = more ? rows.subList(0, PAGE_SIZE) : rows;
        Map<Long, String> dishes = new HashMap<>();
        for (ChatRecipeCard card : cards.findAllById(page.stream().map(RecipeCookingFeedback::getCardId).distinct().toList())) {
            dishes.put(card.getId(), title(card));
        }
        return new CookingMemoryDto.Page(page.stream()
                .map(row -> new CookingMemoryDto.Item(row.getMessageId(), dishes.get(row.getCardId()),
                        RecipeContinuityService.changeLabel(row), row.getCookedOn(), row.getCookedServings(),
                        row.isPreferred()))
                .toList(), more ? page.get(page.size() - 1).getMessageId() : null);
    }

    /** 기억만 지웁니다(대화와 레시피 카드는 그대로). 남의 기록이거나 없으면 같은 404입니다. */
    @Transactional
    public void delete(Long userId, Long id) {
        if (feedback.deleteConfirmedOwned(userId, id) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "저장된 조리 기억을 찾을 수 없습니다.");
        }
    }

    private String title(ChatRecipeCard card) {
        try {
            String title = mapper.readTree(card.getCardJson()).path("title").asText("").trim();
            return title.isEmpty() ? null : title;
        } catch (JsonProcessingException | IllegalArgumentException e) {
            return null;
        }
    }
}
