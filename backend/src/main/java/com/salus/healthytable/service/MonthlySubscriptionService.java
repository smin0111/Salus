package com.salus.healthytable.service;

import com.salus.healthytable.domain.*;
import com.salus.healthytable.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.function.Function;
import static com.salus.healthytable.domain.PlusSubscription.State.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class MonthlySubscriptionService {
    public static final int PRICE = 9900;
    static final String PRODUCT_CODE = "PLUS_MONTHLY";
    private final PlusSubscriptionRepository subscriptions;
    private final UserRepository users;
    private final PaymentOrderRepository orders;
    private final PaymentService payments;
    private final PaymentTxHelper paymentTxHelper;
    private final MonthlyBillingGateway gateway;
    private final TransactionTemplate tx;
    private final Clock clock;
    @Value("${payment.monthly.enabled:false}") private boolean enabled;

    public record Status(boolean available, int amount, String state, LocalDateTime nextChargeAt, boolean stopping) {}
    public record Setup(String issueId, String storeId, String channelKey) {}
    private record Submission(String order, String encryptedKey, String issueId) {}

    static LocalDateTime nextDate(LocalDateTime joined, LocalDateTime cycle) {
        YearMonth month = YearMonth.from(cycle).plusMonths(1);
        return month.atDay(Math.min(joined.getDayOfMonth(), month.lengthOfMonth())).atTime(joined.toLocalTime());
    }

    private LocalDateTime now() { return LocalDateTime.now(clock).withNano(0); }
    private boolean available() { return enabled && gateway.configured() && payments.productInfo().paymentEnabled(); }
    private void requireAvailable() {
        if (!available()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "월 구독을 준비 중이에요.");
    }

    public Status status(Long id) {
        PlusSubscription s = subscriptions.findById(id).orElse(null);
        return new Status(available(), PRICE, s == null ? "NONE" : s.getState().name(),
                s != null && s.getState() == ACTIVE ? s.getNextChargeAt() : null, s != null && s.isStopRequested());
    }

    // 회원 탈퇴 및 결제 작업과 같은 회원 잠금을 사용합니다. 외부 결제 호출은 잠금 밖에서 수행합니다.
    private <T> T locked(Long id, Function<User,T> action) {
        return tx.execute(st -> action.apply(users.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND))));
    }

    public Setup setup(Long id) {
        requireAvailable();
        payments.requirePriorPaymentsConfirmed(id);
        return locked(id, user -> {
            PlusSubscription s = subscriptions.findById(id).orElseGet(PlusSubscription::new);
            if (user.hasActivePlus(now()) || s.getState() == ACTIVE || s.getState() == PROCESSING)
                throw conflict("이미 이용 중인 상품이 있어요.");
            if (s.getState() != SETUP) {
                s.setUserId(id);
                s.setState(SETUP);
                s.setIssueId(UUID.randomUUID().toString().replace("-", ""));
                s.setStopRequested(false);
                subscriptions.save(s);
            }
            return new Setup(s.getIssueId(), gateway.store, gateway.channel);
        });
    }

    public Status activate(Long id, String key, String issue) {
        requireAvailable();
        PlusSubscription current = subscriptions.findById(id).orElseThrow(() -> conflict("구독 등록을 다시 시작해 주세요."));
        if (!current.getIssueId().equals(issue)) throw conflict("결제 등록을 다시 시작해 주세요.");
        if (current.getState() == ACTIVE || current.getState() == PROCESSING) return status(id);
        if (current.getState() != SETUP || !gateway.matches(key, issue)) throw conflict("등록된 결제수단을 확인할 수 없어요.");
        payments.requirePriorPaymentsConfirmed(id);
        locked(id, user -> {
            PlusSubscription s = subscriptions.findById(id).orElseThrow();
            if (s.getState() != SETUP || !issue.equals(s.getIssueId()) || user.hasActivePlus(now()))
                throw conflict("구독 상태가 변경되었어요. 다시 확인해 주세요.");
            s.setEncryptedKey(gateway.encrypt(issue, key));
            s.setJoinedAt(now());
            s.setNextChargeAt(s.getJoinedAt());
            prepare(s, user);
            return null;
        });
        process(id);
        return status(id);
    }

    public Status cancel(Long id) {
        locked(id, user -> {
            subscriptions.findById(id).ifPresent(s -> {
                s.setStopRequested(true);
                if (s.getState() != PROCESSING) finish(s, CANCELLED);
            });
            return null;
        });
        return status(id);
    }

    private void prepare(PlusSubscription s, User user) {
        LocalDateTime start = s.getNextChargeAt();
        int days = (int) ChronoUnit.DAYS.between(start, nextDate(s.getJoinedAt(), start));
        String orderId = "salus_" + UUID.randomUUID().toString().replace("-", "");
        orders.save(PaymentOrder.builder().merchantUid(orderId).user(user).productCode(PRODUCT_CODE)
                .amount(PRICE).plusDays(days).plusStartsAt(start).status(PaymentOrderStatus.PENDING)
                .createdAt(now()).build());
        s.setCurrentOrder(orderId);
        s.setState(PROCESSING);
        s.setRetryAt(now());
    }

    private void finish(PlusSubscription s, PlusSubscription.State state) {
        s.setState(state);
        s.setEncryptedKey(null);
        s.setRetryAt(null);
        s.setNextChargeAt(null);
    }

    @Scheduled(fixedDelayString = "PT30S", initialDelayString = "PT30S")
    public void renewDue() {
        if (!available()) return;
        for (PlusSubscription s : subscriptions.findTop50ByRetryAtLessThanEqualOrderByRetryAt(now())) {
            try { process(s.getUserId()); }
            catch (RuntimeException ex) { log.warn("Monthly renewal deferred. reason={}", ex.getClass().getSimpleName()); }
        }
    }

    private void process(Long id) {
        Submission attempt = locked(id, user -> {
            PlusSubscription s = subscriptions.findById(id).orElse(null);
            if (s == null || s.getRetryAt() == null || s.getRetryAt().isAfter(now())) return null;
            if (s.getState() == ACTIVE) {
                // 장기 장애 뒤 지난 회차를 소급 청구하지 않습니다.
                if (orders.findByMerchantUid(s.getCurrentOrder()).map(PaymentOrder::getStatus)
                        .orElse(null) != PaymentOrderStatus.PAID || s.getNextChargeAt().plusDays(1).isBefore(now())
                        || user.hasActivePlus(now())) {
                    finish(s, FAILED);
                    return null;
                }
                prepare(s, user);
            }
            if (s.getState() != PROCESSING) return null;
            s.setRetryAt(now().plusMinutes(2));
            return new Submission(s.getCurrentOrder(), s.getEncryptedKey(), s.getIssueId());
        });
        if (attempt == null) return;
        try {
            MonthlyBillingGateway.PaymentState payment = gateway.paymentStatus(attempt.order());
            if ("ABSENT".equals(payment.status())) {
                PlusSubscription current = subscriptions.findById(id).orElseThrow();
                if (current.isStopRequested() || now().isAfter(current.getNextChargeAt().plusDays(1))) {
                    locked(id, user -> {
                        PlusSubscription s = subscriptions.findById(id).orElseThrow();
                        if (s.getState() == PROCESSING && attempt.order().equals(s.getCurrentOrder()))
                            finish(s, s.isStopRequested() ? CANCELLED : FAILED);
                        return null;
                    });
                    return;
                }
                gateway.charge(attempt.order(), gateway.decrypt(attempt.issueId(), attempt.encryptedKey()), attempt.issueId());
                payment = gateway.paymentStatus(attempt.order());
            }
            boolean paid = "PAID".equals(payment.status());
            if (paid) {
                // 결제 상태만으로 이용 기간을 부여하지 않습니다. 공통 확인에서 금액까지 대조합니다.
                try {
                    payments.verify(attempt.order(), id);
                } catch (IllegalArgumentException | ResponseStatusException ex) {
                    log.warn("Monthly payment awaiting verification. reason={}", ex.getClass().getSimpleName());
                    return;
                }
            } else if ("FAILED".equals(payment.status()) || "CANCELLED".equals(payment.status())) {
                if (!paymentTxHelper.closeUnsuccessfulMonthlyOrder(attempt.order(), id, payment)) return;
            } else {
                return;
            }
            locked(id, user -> {
                PlusSubscription s = subscriptions.findById(id).orElseThrow();
                if (s.getState() != PROCESSING || !attempt.order().equals(s.getCurrentOrder())) return null;
                if (!paid || s.isStopRequested()) finish(s, paid ? CANCELLED : FAILED);
                else {
                    s.setState(ACTIVE);
                    s.setNextChargeAt(nextDate(s.getJoinedAt(), s.getNextChargeAt()));
                    s.setRetryAt(s.getNextChargeAt());
                }
                return null;
            });
        } catch (org.springframework.web.client.RestClientException ex) {
            // 응답 유실 시 동일 주문번호로 조회 후 재처리합니다. 빌링키·PG 오류 본문은 기록하지 않습니다.
            log.warn("Monthly charge awaiting verification. reason={}", ex.getClass().getSimpleName());
        }
    }

    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
