package com.salus.healthytable.dto;

import com.salus.healthytable.domain.PaymentOrderStatus;

import java.time.LocalDateTime;
import java.util.List;

/**
 * PLUS 이용권 결제 API(/api/payments)의 요청·응답 DTO입니다.
 */
public final class PaymentDto {

    private PaymentDto() {
    }

    /**
     * PLUS 이용 상태와 결제 상품 정보입니다. 결제 화면이 이 값으로 버튼·안내를 정합니다.
     *
     * @param paymentEnabled 이 서버에서 결제를 받는지(베타 서버는 false)
     * @param plusActive     지금 PLUS 혜택을 쓸 수 있는지
     * @param plusExpiresAt  PLUS가 끝나는 시각(없으면 null)
     * @param testPayment    테스트 채널로 결제하는 서버인지. 결제 화면이 실제 대금이 청구되지 않는다고 알립니다.
     */
    public record PlusStatus(
            boolean paymentEnabled,
            boolean plusActive,
            LocalDateTime plusExpiresAt,
            String productName,
            int amount,
            int plusDays,
            boolean paymentConfirmationPending,
            boolean testPayment) {
    }

    public record OrderConfirmation(Boolean confirmed, Integer amount, Integer plusDays) {}

    /**
     * 계정 화면의 결제 내역 한 건입니다.
     *
     * @param paymentId    주문번호(문의할 때 쓰는 번호)
     * @param monthly      월 구독의 자동결제인지(아니면 1회 이용권)
     * @param status       PENDING(결제 확인 안 됨), PAID, CANCELLED
     * @param plusStartsAt 이 주문으로 받은 이용 기간의 시작(결제 완료 건만, 예전 주문은 null일 수 있음)
     * @param plusEndsAt   이용 기간의 끝
     */
    public record HistoryItem(String paymentId, boolean monthly, int amount, int plusDays, PaymentOrderStatus status,
                              LocalDateTime orderedAt, LocalDateTime paidAt, LocalDateTime cancelledAt,
                              LocalDateTime plusStartsAt, LocalDateTime plusEndsAt) {
    }

    /** @param truncated 최근 건만 담겨 더 오래된 내역이 남아 있는지 */
    public record History(List<HistoryItem> orders, boolean truncated) {
    }

    /**
     * 서버가 만든 결제 주문입니다. 앱은 이 값 그대로 포트원 V2 결제창(PortOne.requestPayment)을 엽니다.
     *
     * @param paymentId  서버가 만든 주문번호(포트원 paymentId)
     * @param storeId    포트원 상점 ID
     * @param channelKey 결제 채널 키(예: 카카오페이 테스트 채널)
     * @param payMethod  결제 수단(EASY_PAY, CARD 등)
     */
    public record Order(String paymentId, int amount, String productName,
                        String storeId, String channelKey, String payMethod) {
    }
}
