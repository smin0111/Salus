package com.salus.healthytable.repository;

import com.salus.healthytable.domain.UserRecipe;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * {@link UserRecipe} 엔티티의 DB 접근 인터페이스입니다. 모든 조회는 사용자 ID를 함께 걸어 남의 레시피를 읽지 않게 합니다.
 */
@Repository
public interface UserRecipeRepository extends JpaRepository<UserRecipe, Long> {
    Optional<UserRecipe> findByIdAndUserId(Long id, Long userId);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select r from UserRecipe r where r.id = :id and r.userId = :owner")
    Optional<UserRecipe> lockForShare(@Param("id") Long id, @Param("owner") Long owner);

    // 계정 화면 "저장된 내 데이터"의 내 레시피 개수입니다.
    long countByUserId(Long userId);

    Optional<UserRecipe> findByUserIdAndSourceCardId(Long userId, Long sourceCardId);

    @Modifying
    @Query("update UserRecipe r set r.favorite = :favorite where r.id = :id and r.userId = :owner")
    int setFavorite(@Param("owner") Long owner, @Param("id") Long id, @Param("favorite") boolean favorite);

    // 현재 제목과 각 재료 안에서만 문자 그대로 검색한다. 원본·메모·조리 과정은 제외한다.
    @Query(value = """
            SELECT r.* FROM user_recipes r
            WHERE r.user_id = :owner
              AND (:origin IS NULL OR r.origin_type = :origin)
              AND (:favorites = false OR r.favorite = 1)
              AND (:afterId IS NULL OR r.updated_at < :stamp OR (r.updated_at = :stamp AND r.id < :afterId))
              AND (:term = '' OR INSTR(LOWER(JSON_UNQUOTE(JSON_EXTRACT(r.current_recipe, '$.title'))), LOWER(:term)) > 0
                   OR EXISTS (SELECT 1 FROM JSON_TABLE(r.current_recipe, '$.ingredients[*]'
                       COLUMNS (ingredient TEXT PATH '$')) AS parts
                       WHERE INSTR(LOWER(parts.ingredient), LOWER(:term)) > 0))
            ORDER BY r.updated_at DESC, r.id DESC LIMIT :pageSize
            """, nativeQuery = true)
    List<UserRecipe> search(@Param("owner") Long owner, @Param("term") String term,
                            @Param("origin") String origin, @Param("favorites") boolean favorites,
                            @Param("stamp") LocalDateTime stamp, @Param("afterId") Long afterId,
                            @Param("pageSize") int pageSize);

    // 최근 수정순 첫 페이지입니다(같은 시각이면 ID 큰 것부터).
    List<UserRecipe> findByUserIdOrderByUpdatedAtDescIdDesc(Long userId, Pageable pageable);

    // 커서 다음 페이지: (updatedAt, id)가 커서보다 앞선(더 오래된) 것만 가져옵니다.
    @Query("""
            SELECT r FROM UserRecipe r
            WHERE r.userId = :userId
              AND (r.updatedAt < :updatedAt OR (r.updatedAt = :updatedAt AND r.id < :id))
            ORDER BY r.updatedAt DESC, r.id DESC
            """)
    List<UserRecipe> findPageAfter(@Param("userId") Long userId,
                                   @Param("updatedAt") LocalDateTime updatedAt,
                                   @Param("id") Long id,
                                   Pageable pageable);
}
