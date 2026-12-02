package com.salus.healthytable.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.stereotype.Component;
import org.springframework.web.client.*;
import java.util.Map;

@Component
public class MonthlyBillingGateway {
    record PaymentState(String status, String transactionId) {}
    private final RestTemplate client;
    private final String secret;
    final String store;
    final String channel;
    private final String encryptionPassword;

    MonthlyBillingGateway(RestTemplate client, @Value("${portone.api.secret:}") String secret,
            @Value("${payment.portone.store-id:}") String store,
            @Value("${payment.monthly.channel-key:}") String channel,
            @Value("${payment.monthly.encryption-secret:}") String encryptionPassword) {
        this.client = client;
        this.secret = secret;
        this.store = store;
        this.channel = channel;
        this.encryptionPassword = encryptionPassword;
    }

    boolean configured() {
        return !secret.isBlank() && !store.isBlank() && !channel.isBlank() && encryptionPassword.length() >= 32;
    }

    // 발급 시도별 난수로 키 암호화 salt와 본인 확인용 고객 식별자를 분리합니다.
    String encrypt(String issue, String key) {
        return Encryptors.delux(encryptionPassword, issue).encrypt(key);
    }

    String decrypt(String issue, String ciphertext) {
        return Encryptors.delux(encryptionPassword, issue).decrypt(ciphertext);
    }

    boolean matches(String key, String issue) {
        if (key == null || !key.matches("[a-zA-Z0-9_:.=-]{1,256}")) return false;
        JsonNode info;
        try {
            info = call(HttpMethod.GET, "/billing-keys/{id}?storeId={store}", key, null);
        } catch (RestClientException ex) {
            // 외부 예외 메시지에 포함될 수 있는 빌링키 URL을 로그/응답에 노출하지 않습니다.
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_GATEWAY, "결제수단 확인에 실패했어요.");
        }
        return info != null && "ISSUED".equals(info.path("status").asText())
                && key.equals(info.path("billingKey").asText())
                && store.equals(info.path("storeId").asText())
                && issue.equals(info.path("customer").path("id").asText())
                && java.util.stream.StreamSupport.stream(info.path("channels").spliterator(), false)
                        .anyMatch(c -> channel.equals(c.path("key").asText()));
    }

    PaymentState paymentStatus(String order) {
        try {
            JsonNode payment = call(HttpMethod.GET, "/payments/{id}?storeId={store}", order, null);
            if (payment == null || !order.equals(payment.path("id").textValue())
                    || !store.equals(payment.path("storeId").textValue())) {
                return new PaymentState("UNKNOWN", null);
            }
            String status = payment.path("status").asText();
            return switch (status) {
                case "PAID", "FAILED", "CANCELLED" -> new PaymentState(status, payment.path("transactionId").textValue());
                default -> new PaymentState("UNKNOWN", null);
            };
        } catch (HttpClientErrorException.NotFound e) {
            return new PaymentState("ABSENT", null);
        }
    }

    void charge(String order, String key, String customer) {
        call(HttpMethod.POST, "/payments/{id}/billing-key", order,
                Map.of("billingKey", key, "storeId", store, "channelKey", channel,
                        "orderName", "SALUS PLUS 월 구독", "customer", Map.of("id", customer),
                        "amount", Map.of("total", MonthlySubscriptionService.PRICE), "currency", "KRW"));
    }

    private JsonNode call(HttpMethod method, String path, String id, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, "PortOne " + secret);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return client.exchange("https://api.portone.io" + path, method, new HttpEntity<>(body, headers),
                JsonNode.class, id, store).getBody();
    }
}
