package com.salus.healthytable.repository;

import com.salus.healthytable.domain.RecipeCookingFeedback;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface RecipeCookingFeedbackRepository extends JpaRepository<RecipeCookingFeedback, Long> {
    @Query("""
            select f from RecipeCookingFeedback f, ChatRecipeCard c
            where f.cardId = c.id and c.userId = :userId
                and f.confirmed = true and f.cookedOn = :date
            order by f.messageId desc
            """)
    List<RecipeCookingFeedback> findCookedOn(Long userId, LocalDate date,
            Pageable page);
    // 날짜 없이 조회하면 요리별 선호, 날짜를 주면 그날 실제 조리한 기록입니다.
    @Query(value = """
            select f.* from recipe_cooking_feedback f join chat_recipe_cards c on f.card_id = c.id
            where c.user_id = :userId and f.confirmed = true and c.provenance = 'APPROVED_CATALOG'
                and ((:date is null and f.preferred = true) or f.cooked_on = :date)
                and locate(
                    nullif(regexp_replace(c.card_json->>'$.title', '[[:space:]]+', ''), '') collate utf8mb4_bin,
                    cast(:text as char character set utf8mb4) collate utf8mb4_bin
                ) > 0
            order by f.message_id desc
            """, nativeQuery = true)
    List<RecipeCookingFeedback> findNamedConfirmed(Long userId, LocalDate date, String text, Pageable page);

    @Query("""
            select f from RecipeCookingFeedback f, ChatRecipeCard c
            where f.cardId = c.id and c.userId = :userId and c.chatSessionId = :sessionId
                and f.confirmed = false
            """)
    List<RecipeCookingFeedback> findUnconfirmed(Long userId, Long sessionId);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select f from RecipeCookingFeedback f, ChatRecipeCard c
            where f.cardId = c.id and c.userId = :userId and c.chatSessionId = :sessionId
                and f.messageId = :messageId
            """)
    Optional<RecipeCookingFeedback> lockOwned(Long userId, Long sessionId, Long messageId);

    // 사용자가 저장을 확인한 조리 기억만, 최근 것부터 :before 앞의 것을 읽습니다.
    @Query("""
            select f from RecipeCookingFeedback f, ChatRecipeCard c
            where f.cardId = c.id and c.userId = :userId and f.confirmed = true and f.messageId < :before
            order by f.messageId desc
            """)
    List<RecipeCookingFeedback> findConfirmedOwned(Long userId, Long before, Pageable page);

    @Modifying
    @Query("""
            delete from RecipeCookingFeedback f
            where f.messageId = :id and f.confirmed = true
                and f.cardId in (select c.id from ChatRecipeCard c where c.userId = :userId)
            """)
    int deleteConfirmedOwned(Long userId, Long id);

    @Modifying
    @Query("""
            update RecipeCookingFeedback f set f.cookedServings = :servings
            where f.messageId = :messageId and f.confirmed = true and f.cookedServings is null
            """)
    int confirmServings(Long messageId, int servings);
}
