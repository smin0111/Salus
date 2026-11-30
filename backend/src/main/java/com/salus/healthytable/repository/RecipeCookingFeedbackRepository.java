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
    @Query("""
            select f from RecipeCookingFeedback f, ChatRecipeCard c
            where f.cardId = c.id and c.userId = :userId
                and f.confirmed = true and f.preferred = true
            order by f.messageId desc
            """)
    List<RecipeCookingFeedback> findPreferred(Long userId, Pageable page);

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

    @Modifying
    @Query("""
            update RecipeCookingFeedback f set f.cookedServings = :servings
            where f.messageId = :messageId and f.confirmed = true and f.cookedServings is null
            """)
    int confirmServings(Long messageId, int servings);
}
