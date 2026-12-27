package com.salus.healthytable.repository;

import com.salus.healthytable.domain.PaymentOrder;
import com.salus.healthytable.domain.PaymentOrderStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * {@link PaymentOrder} 결제 주문 DB 접근 인터페이스입니다.
 */
@Repository
public interface PaymentOrderRepository extends JpaRepository<PaymentOrder, Long> {

    @Query(value = "SELECT COUNT(*) FROM plus_subscriptions WHERE user_id = :id AND state = 'PROCESSING'", nativeQuery = true)
    int countMonthlyChargeInProgress(@Param("id") Long id);

    Optional<PaymentOrder> findByMerchantUid(String merchantUid);

    // 결제 확인·웹훅·재확인이 동시에 같은 주문을 처리해도 한 번만 PLUS를 주도록 행을 잠그고 읽습니다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM PaymentOrder o WHERE o.id = :id")
    Optional<PaymentOrder> findByIdForUpdate(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM PaymentOrder o WHERE o.merchantUid = :merchantUid")
    Optional<PaymentOrder> findByMerchantUidForUpdate(@Param("merchantUid") String merchantUid);

    // 결제 후 확인 요청이 빠진 주문을 다시 확인할 때 씁니다(최근 것만).
    List<PaymentOrder> findByUserIdAndStatusAndCreatedAtAfterOrderByCreatedAtDesc(
            Long userId, PaymentOrderStatus status, LocalDateTime after);

    // 계정의 결제 내역입니다. 결제창만 열고 끝내지 않은 오래된 주문(:pendingAfter 이전)은 뺍니다.
    @Query("""
            SELECT o FROM PaymentOrder o
            WHERE o.user.id = :userId AND (o.status <> :pending OR o.createdAt > :pendingAfter)
            ORDER BY o.createdAt DESC, o.id DESC
            """)
    List<PaymentOrder> findHistory(@Param("userId") Long userId, @Param("pending") PaymentOrderStatus pending,
                                   @Param("pendingAfter") LocalDateTime pendingAfter, Pageable page);

    /**
     * 관리자 확인용: 결제 결과가 확정되지 않은 주문입니다(회원 정보는 읽지 않음). 월 결제가 처리 중에 멈춘 주문은 기간과 상관없이
     * 먼저 나오고, 1회 결제는 :after 이후 것만 나옵니다(결제창만 열고 그만둔 주문도 섞여 있음).
     * 두 표의 문자 정렬이 DB 기본값에 따라 다를 수 있어 비교할 정렬을 적습니다(없으면 Illegal mix of collations 오류).
     */
    @Query(value = """
            SELECT o.merchant_uid AS paymentId, o.amount AS amount, o.created_at AS orderedAt,
                   CASE WHEN s.user_id IS NULL THEN 0 ELSE 1 END AS monthly
            FROM payment_orders o
            LEFT JOIN plus_subscriptions s ON s.current_order = o.merchant_uid COLLATE utf8mb4_bin AND s.state = 'PROCESSING'
            WHERE o.status = 'PENDING' AND o.created_at < :before AND (s.user_id IS NOT NULL OR o.created_at >= :after)
            ORDER BY monthly DESC, o.id DESC LIMIT :limit
            """, nativeQuery = true)
    List<UnconfirmedRow> findUnconfirmed(@Param("before") LocalDateTime before, @Param("after") LocalDateTime after,
                                         @Param("limit") int limit);

    interface UnconfirmedRow {
        String getPaymentId();

        Integer getAmount();

        LocalDateTime getOrderedAt();

        Integer getMonthly();
    }

    @Modifying
    @Query(value = """
            UPDATE payment_orders SET plus_starts_at = TIMESTAMPADD(SECOND, :shiftSeconds, plus_starts_at)
            WHERE user_id = :userId AND status = 'PAID' AND plus_starts_at >= :endAt
            """, nativeQuery = true)
    int advanceQueuedPeriods(@Param("userId") Long userId, @Param("endAt") LocalDateTime endAt,
                             @Param("shiftSeconds") long shiftSeconds);

    // 결제창을 열고 끝내지 않은 주문 수(하루 생성 한도 확인용)입니다.
    long countByUserIdAndStatusAndCreatedAtAfter(Long userId, PaymentOrderStatus status, LocalDateTime after);
}
