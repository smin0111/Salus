package com.salus.healthytable.service;

import com.salus.healthytable.domain.Payment;
import com.salus.healthytable.domain.PaymentOrder;
import com.salus.healthytable.domain.PaymentOrderStatus;
import com.salus.healthytable.domain.User;
import com.salus.healthytable.domain.UserGrade;
import com.salus.healthytable.repository.PaymentOrderRepository;
import com.salus.healthytable.repository.PaymentRepository;
import com.salus.healthytable.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * 결제 주문 생성, 결제 완료(PLUS 기간 추가), 취소(PLUS 기간 회수)를 DB 트랜잭션으로 처리하는 도우미 클래스입니다.
 *
 * 포트원 V2의 거래 번호(transactionId)는 V1 때 만든 imp_uid 컬럼에 그대로 저장합니다(컬럼 이름만 V1 시절 것).
 *
 * PaymentService와 분리한 이유: 스프링의 {@code @Transactional}은 프록시로 동작하므로,
 * 같은 클래스 안에서 자기 메서드를 호출하면 트랜잭션이 적용되지 않습니다.
 * 별도 Bean으로 두면 외부 결제 조회(느린 네트워크 호출)는 트랜잭션 밖에서, DB 저장만 트랜잭션 안에서 처리할 수 있습니다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PaymentTxHelper {

    static final int MAX_PENDING_ORDERS_PER_DAY = 10;

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final PaymentRepository paymentRepository;
    private final PaymentOrderRepository paymentOrderRepository;
    private final UserRepository userRepository;
    private final Clock clock;

    /** 회원의 결제 주문을 만듭니다. 주문번호·금액·기간은 서버가 정합니다. 이미 PLUS 이용 중이면 409입니다. */
    @Transactional
    public PaymentOrder createOrder(Long userId, String productCode, int amount, int plusDays) {
        // 회원 행을 잠가 같은 회원의 주문 생성을 한 줄로 세웁니다. 그래야 아래 하루 건수 확인을 동시 요청으로 넘지 못합니다.
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "사용자를 찾을 수 없습니다."));
        LocalDateTime now = LocalDateTime.now(clock).withNano(0);
        if (user.hasActivePlus(now)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "이미 PLUS를 이용 중이에요(" + user.getPlusExpiresAt().format(DATE) + "까지). 기간이 끝난 뒤 다시 결제할 수 있어요.");
        }
        // 결제창만 열고 끝내지 않은 주문을 끝없이 만들지 못하게 하루 10건으로 제한합니다(2026-11-06 보안 점검).
        if (paymentOrderRepository.countByUserIdAndStatusAndCreatedAtAfter(
                userId, PaymentOrderStatus.PENDING, now.minusDays(1)) >= MAX_PENDING_ORDERS_PER_DAY) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "결제를 너무 여러 번 시작했어요. 진행 중인 결제를 마치거나 내일 다시 시도해 주세요.");
        }
        PaymentOrder order = PaymentOrder.builder()
                // 추측할 수 없는 무작위 주문번호입니다(앱이 시각으로 만들던 번호를 대신함).
                .merchantUid("salus_" + UUID.randomUUID().toString().replace("-", ""))
                .user(user)
                .productCode(productCode)
                .amount(amount)
                .plusDays(plusDays)
                .status(PaymentOrderStatus.PENDING)
                .createdAt(now)
                .build();
        return paymentOrderRepository.save(order);
    }

    /**
     * 포트원에서 결제가 확인된 주문을 완료하고 PLUS 기간을 더합니다. 결제 확인·웹훅·재확인이 동시에 와도
     * 주문 행을 잠그고 상태를 다시 보므로 한 번만 처리됩니다. 같은 결제로 이미 완료된 주문이면 아무것도 하지 않습니다.
     */
    @Transactional
    public void completeOrder(Long orderId, String transactionId, int paidAmount) {
        PaymentOrder order = paymentOrderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "주문을 찾을 수 없습니다."));
        if (order.getStatus() == PaymentOrderStatus.PAID) {
            if (transactionId.equals(order.getImpUid())) {
                return;
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 처리된 주문입니다.");
        }
        if (order.getStatus() != PaymentOrderStatus.PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "취소된 주문입니다.");
        }
        if (order.getAmount() != paidAmount) {
            throw new IllegalArgumentException("결제 금액이 일치하지 않습니다. 의심되는 거래입니다.");
        }
        // 다른 주문에 이미 쓰인 결제 번호는 받지 않습니다.
        if (paymentRepository.findByImpUid(transactionId).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 처리된 결제입니다.");
        }

        // 결제 시각은 클라이언트 시간이 아니라 서버 Clock을 기준으로 저장합니다.
        LocalDateTime now = LocalDateTime.now(clock).withNano(0);
        order.setStatus(PaymentOrderStatus.PAID);
        order.setImpUid(transactionId);
        order.setPaidAt(now);

        // 회원 행을 잠근 뒤 만료일을 읽습니다. 같은 회원의 다른 주문 완료·취소가 동시에 와도 기간 계산이 덮어쓰이지 않습니다(2026-11-06 보안 점검).
        User user = lockedUser(order);
        if (user != null) {
            // 남은 기간이 있으면 그 뒤에 이어 붙이고, 없으면 지금부터 셉니다.
            LocalDateTime base = order.getPlusStartsAt() != null ? order.getPlusStartsAt() : now;
            if (user.hasActivePlus(now) && user.getPlusExpiresAt().isAfter(base)) {
                base = user.getPlusExpiresAt();
            }
            order.setPlusStartsAt(base);
            user.setPlusExpiresAt(base.plusDays(order.getPlusDays()));
            user.setGrade(UserGrade.PLUS);
            userRepository.save(user);
        }

        Payment payment = Payment.builder()
                .impUid(transactionId)
                .merchantUid(order.getMerchantUid())
                .amount(paidAmount)
                .status("paid")
                .user(user)
                .paidAt(now)
                .build();
        try {
            paymentOrderRepository.save(order);
            paymentRepository.save(payment);
        // DB unique 제약 위반(동시에 같은 결제가 저장된 경우)은 중복 결제로 보고 409로 응답합니다.
        } catch (DataIntegrityViolationException ex) {
            log.warn("Payment save failed. reason=duplicate_payment_constraint, orderId={}", orderId);
            log.debug("Payment duplicate constraint failure details", ex);
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 처리된 결제입니다.");
        }
    }

    /**
     * 포트원에서 전액 취소(환불)된 주문을 취소로 바꾸고 그 주문으로 더한 PLUS 기간을 되돌립니다.
     * 남는 기간이 없으면 바로 BASIC이 됩니다. 처리할 주문이 아니면(이미 취소, 다른 결제) false입니다.
     */
    @Transactional
    public boolean cancelOrder(Long orderId, String transactionId) {
        PaymentOrder order = paymentOrderRepository.findByIdForUpdate(orderId).orElse(null);
        return order != null && cancelLockedOrder(order, transactionId);
    }

    @Transactional
    public boolean closeUnsuccessfulMonthlyOrder(String orderId, Long userId, MonthlyBillingGateway.PaymentState payment) {
        PaymentOrder order = paymentOrderRepository.findByMerchantUidForUpdate(orderId).orElse(null);
        if (order == null || order.getUser() == null || !userId.equals(order.getUser().getId())
                || !MonthlySubscriptionService.PRODUCT_CODE.equals(order.getProductCode())) {
            return false;
        }
        if (order.getStatus() == PaymentOrderStatus.CANCELLED) return true;
        if ("FAILED".equals(payment.status())) {
            if (order.getStatus() != PaymentOrderStatus.PENDING) return false;
            order.setStatus(PaymentOrderStatus.CANCELLED);
            order.setCancelledAt(LocalDateTime.now(clock).withNano(0));
            return true;
        }
        return "CANCELLED".equals(payment.status()) && payment.transactionId() != null && !payment.transactionId().isBlank()
                && cancelLockedOrder(order, payment.transactionId());
    }

    private boolean cancelLockedOrder(PaymentOrder order, String transactionId) {
        LocalDateTime now = LocalDateTime.now(clock).withNano(0);
        // 결제 확인(verify)이 PAID를 본 직후 환불되고, 취소 알림이 완료 저장보다 먼저 오면 주문은 아직 PENDING입니다.
        // 이때 무시하면 뒤이어 완료가 저장돼 환불받은 결제로 PLUS가 생깁니다. 주문을 취소로 바꿔 두면 완료가 거절됩니다(2026-11-06 보안 점검).
        if (order.getStatus() == PaymentOrderStatus.PENDING) {
            order.setStatus(PaymentOrderStatus.CANCELLED);
            order.setCancelledAt(now);
            paymentOrderRepository.save(order);
            return true;
        }
        if (order.getStatus() != PaymentOrderStatus.PAID || !transactionId.equals(order.getImpUid())) {
            return false;
        }
        order.setStatus(PaymentOrderStatus.CANCELLED);
        order.setCancelledAt(now);
        paymentOrderRepository.save(order);

        paymentRepository.findByImpUid(transactionId).ifPresent(payment -> {
            payment.setStatus("cancelled");
            paymentRepository.save(payment);
        });

        User user = lockedUser(order);
        if (user == null || !user.hasActivePlus(now)) {
            return true;
        }
        LocalDateTime start = order.getPlusStartsAt();
        if (start == null) {
            log.warn("Refund recorded; entitlement requires review. orderId={}", order.getId());
            return true;
        }
        LocalDateTime end = start.plusDays(order.getPlusDays());
        if (!end.isAfter(now)) {
            return true;
        }
        LocalDateTime remainingStart = start.isAfter(now) ? start : now;
        long remainingSeconds = Duration.between(remainingStart, end).getSeconds();
        if (user.getPlusExpiresAt().isAfter(end)) {
            paymentOrderRepository.advanceQueuedPeriods(user.getId(), end, -remainingSeconds);
        }
        LocalDateTime expiry = user.getPlusExpiresAt().minusSeconds(remainingSeconds);
        user.setPlusExpiresAt(expiry);
        if (!expiry.isAfter(now)) {
            user.setGrade(UserGrade.BASIC);
        }
        userRepository.save(user);
        return true;
    }

    private User lockedUser(PaymentOrder order) {
        User user = order.getUser();
        return user == null ? null : userRepository.findByIdForUpdate(user.getId()).orElse(null);
    }
}
