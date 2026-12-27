package com.salus.healthytable.repository;

import com.salus.healthytable.domain.FeedPost;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface FeedPostRepository extends JpaRepository<FeedPost, Long> {

    // 최신순 첫 페이지와 다음 페이지(커서 = 앞 페이지 마지막 ID). ID는 저장 순서대로 커지므로 최신순과 같습니다.
    // 관리자가 숨긴 공유본은 작성자 본인에게만 보입니다(조회 조건에서 걸러 빈 페이지가 생기지 않음).
    // 보는 사람이 차단한 사람의 공유본도 조회 조건에서 뺍니다(차단한 사람 화면에만 적용).
    @Query("""
            SELECT p FROM FeedPost p WHERE (p.hidden = false OR p.userId = :viewerId)
              AND NOT EXISTS (SELECT b.id FROM UserBlock b WHERE b.blockerId = :viewerId AND b.blockedId = p.userId)
            ORDER BY p.id DESC
            """)
    List<FeedPost> findVisibleLatest(@Param("viewerId") Long viewerId, Pageable pageable);

    @Query("""
            SELECT p FROM FeedPost p WHERE (p.hidden = false OR p.userId = :viewerId) AND p.id < :before
              AND NOT EXISTS (SELECT b.id FROM UserBlock b WHERE b.blockerId = :viewerId AND b.blockedId = p.userId)
            ORDER BY p.id DESC
            """)
    List<FeedPost> findVisibleLatestBefore(@Param("viewerId") Long viewerId, @Param("before") Long before, Pageable pageable);

    /**
     * 요리 이름·재료·작성자 닉네임 검색(최신순). 보이는 범위는 목록과 같습니다(숨긴 글은 본인만, 내가 차단한 사람 제외).
     * 조리 단계와 설명은 일부 출처에서 비공개라 찾지 않습니다. 찾으면 결과 유무로 비공개 내용을 짐작할 수 있습니다.
     * pattern은 띄어쓰기를 뺀 LIKE 패턴이고 와일드카드 이스케이프 문자는 '!'입니다.
     */
    @Query(value = """
            SELECT p.* FROM feed_posts p JOIN users u ON u.id = p.user_id
            WHERE (p.hidden = 0 OR p.user_id = :viewerId) AND p.id < :before
              AND NOT EXISTS (SELECT 1 FROM user_blocks b WHERE b.blocker_id = :viewerId AND b.blocked_id = p.user_id)
              AND (LOWER(REPLACE(p.title, ' ', '')) LIKE :pattern ESCAPE '!'
                OR LOWER(REPLACE(CAST(JSON_EXTRACT(p.snapshot_json, '$.ingredients') AS CHAR), ' ', '')) LIKE :pattern ESCAPE '!'
                OR LOWER(REPLACE(u.nickname, ' ', '')) LIKE :pattern ESCAPE '!')
            ORDER BY p.id DESC LIMIT :limit
            """, nativeQuery = true)
    List<FeedPost> search(@Param("viewerId") Long viewerId, @Param("pattern") String pattern,
                          @Param("before") long before, @Param("limit") int limit);

    /** 내가 공유한 글(최신순, 숨긴 글 포함). 첫 페이지는 before에 Long.MAX_VALUE를 넣습니다. */
    List<FeedPost> findByUserIdAndIdLessThanOrderByIdDesc(Long userId, Long before, Pageable pageable);

    /** 관리자 조치용: 공유본 행을 잠가 읽습니다(SELECT ... FOR UPDATE). 트랜잭션 안에서만 부릅니다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM FeedPost p WHERE p.id = :id")
    Optional<FeedPost> findByIdForUpdate(@Param("id") Long id);

    // 공유 재전송 판별: 같은 사용자의 같은 요청 ID로 이미 만든 공유본
    Optional<FeedPost> findByUserIdAndClientRequestId(Long userId, String clientRequestId);
}
