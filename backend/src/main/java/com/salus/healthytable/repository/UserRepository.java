package com.salus.healthytable.repository;

import com.salus.healthytable.domain.User;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * {@link User} 엔티티의 DB 접근 인터페이스입니다.
 */
@Repository
public interface UserRepository extends JpaRepository<User, Long> {

    // 회원 탈퇴: 회원 행을 잠가, 탈퇴가 끝날 때까지 이 회원의 새 결제 주문(외래 키로 회원 행을 참조)이 끼어들지 못하게 합니다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.id = :id")
    java.util.Optional<User> findByIdForUpdate(@Param("id") Long id);

    @Modifying
    @Query("UPDATE User u SET u.sessionVersion = u.sessionVersion + 1 WHERE u.id = :id")
    int advanceSessionVersion(@Param("id") Long id);

    // 계정 연결 후보 찾기: 같은 이메일(검증된 이메일만 저장됨)의 회원을 모두 가져옵니다.
    // 여러 명이면 임의로 고르지 않고 연결을 보류해야 하므로 목록으로 받습니다.
    List<User> findAllByEmail(String email);

    // ID 목록으로 사용자 조회
    List<User> findByIdIn(List<Long> ids);

    // 닉네임 중복 확인(정규화 값 기준)
    java.util.Optional<User> findByNicknameNormalized(String nicknameNormalized);

    // 특정 시각 이후 가입한 사용자 수 (관리자 대시보드의 오늘 신규 가입자 수)
    long countByCreatedAtAfter(java.time.LocalDateTime dateTime);

    // PLUS 구독자 수
    long countByGrade(com.salus.healthytable.domain.UserGrade grade);

    // 기간 내 가입한 사용자 수 (활동 사용자 수가 아니라 createdAt 기준 가입자 수입니다)
    long countByCreatedAtBetween(java.time.LocalDateTime from, java.time.LocalDateTime to);

    // 지금 PLUS 이용권이 유효한 회원 수(만료 시각이 지난 PLUS는 세지 않음)
    long countByGradeAndPlusExpiresAtAfter(com.salus.healthytable.domain.UserGrade grade, java.time.LocalDateTime now);

    /**
     * 가입한 회원이 첫 레시피 → 저장 → 식사 기록으로 이어졌는지 센 집계입니다(관리자용). 이미 저장된 기록의 유무만 세고
     * 질문·레시피·식사 내용은 읽지 않습니다. 회원이 지운 기록은 셀 수 없어 실제보다 적을 수 있습니다.
     * returned는 가입 다음 날부터 7일 안에 다시 쓴 회원이라, 7일이 다 지난 가입자만(:before 이전) 넣어야 합니다.
     */
    @Query(value = """
            SELECT COUNT(*) AS members,
                   COALESCE(SUM(m.viewed), 0) AS viewed,
                   COALESCE(SUM(m.viewed AND m.saved), 0) AS saved,
                   COALESCE(SUM(m.viewed AND m.saved AND m.logged), 0) AS logged,
                   COALESCE(SUM(m.returned), 0) AS returned
            FROM (
                SELECT EXISTS (SELECT 1 FROM chat_recipe_cards c WHERE c.user_id = u.id) AS viewed,
                       EXISTS (SELECT 1 FROM user_recipes r WHERE r.user_id = u.id) AS saved,
                       EXISTS (SELECT 1 FROM meal_logs l WHERE l.user_id = u.id) AS logged,
                       EXISTS (SELECT 1 FROM activity_logs a WHERE a.user_id = u.id
                               AND a.activity_date > DATE(u.created_at)
                               AND a.activity_date <= DATE(u.created_at) + INTERVAL 7 DAY) AS returned
                FROM users u
                WHERE u.role = 'USER' AND u.created_at >= :from AND u.created_at < :before
            ) m
            """, nativeQuery = true)
    UsageFunnelRow countUsageFunnel(@Param("from") java.time.LocalDateTime from,
                                    @Param("before") java.time.LocalDateTime before);

    interface UsageFunnelRow {
        long getMembers();
        long getViewed();
        long getSaved();
        long getLogged();
        long getReturned();
    }
}
