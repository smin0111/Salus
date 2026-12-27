package com.salus.healthytable.controller;

import com.salus.healthytable.config.RestTemplateConfig;
import com.salus.healthytable.exception.GlobalExceptionHandler;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.PaymentService;
import com.salus.healthytable.service.PaymentTxHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DataJpaTest(properties = {
        "payment.enabled=true",
        "payment.portone.store-id=store-test",
        "payment.portone.channel-key=test-channel",
        "payment.portone.channel-type=TEST",
        "portone.api.secret=test-api-only",
        "portone.webhook.secret=whsec_c2FsdXMtaW50ZWdyYXRpb24tdGVzdA=="
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@Import({PaymentController.class, PaymentService.class, PaymentTxHelper.class, RestTemplateConfig.class,
        PaymentWebhookMySqlIT.TestClock.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@EnabledIfEnvironmentVariable(named = "SALUS_IT_MYSQL_URL", matches = "jdbc:mysql:.+")
class PaymentWebhookMySqlIT {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-07-06T00:00:00Z"), ZoneId.of("Asia/Seoul"));

    @TestConfiguration(proxyBeanMethods = false)
    static class TestClock {
        @Bean
        Clock clock() {
            return CLOCK;
        }
    }

    @DynamicPropertySource
    static void mysql(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("SALUS_IT_MYSQL_URL")
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul&characterEncoding=UTF-8");
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("SALUS_IT_MYSQL_USER", "root"));
        registry.add("spring.datasource.password", () -> System.getenv("SALUS_IT_MYSQL_PASSWORD"));
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private PaymentController controller;
    @Autowired private RestTemplate restTemplate;
    @MockBean private AuthenticatedUserProvider authenticatedUserProvider;

    private MockMvc mvc;
    private MockRestServiceServer portOne;
    private String orderId;
    private Long userId;

    @BeforeEach
    void createOrder() {
        mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
        portOne = MockRestServiceServer.bindTo(restTemplate).build();
        orderId = "it_hook_" + UUID.randomUUID();
        jdbc.update("INSERT INTO users (name, grade, role) VALUES (?, 'BASIC', 'USER')", orderId);
        userId = jdbc.queryForObject("SELECT id FROM users WHERE name = ?", Long.class, orderId);
        jdbc.update("""
                INSERT INTO payment_orders (merchant_uid, user_id, product_code, amount, plus_days, status, created_at)
                VALUES (?, ?, 'PLUS_30', 9900, 30, 'PENDING', ?)
                """, orderId, userId, LocalDateTime.now(CLOCK));
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM payments WHERE merchant_uid = ?", orderId);
        jdbc.update("DELETE FROM payment_orders WHERE merchant_uid = ?", orderId);
        jdbc.update("DELETE FROM users WHERE id = ?", userId);
    }

    @Test
    void underpaymentKeepsTheOrderPendingAndDoesNotGrantThirtyDays() throws Exception {
        expectLookup().andRespond(withSuccess(paid(1000), MediaType.APPLICATION_JSON));
        String underpaid = paid(9900).replace("\"paid\":9900", "\"paid\":1000");
        expectLookup().andRespond(withSuccess(underpaid, MediaType.APPLICATION_JSON));
        mvc.perform(webhook("Transaction.Paid")).andExpect(status().isOk());

        assertPendingWithoutEntitlement();
        when(authenticatedUserProvider.requireUserId()).thenReturn(userId);
        mvc.perform(verifyRequest()).andExpect(status().isBadRequest());
        assertPendingWithoutEntitlement();
        portOne.verify();
    }

    @Test
    void lookupNotFoundCanBeRetriedAndFullPaymentIsGrantedExactlyOnce() throws Exception {
        expectLookup().andRespond(withResourceNotFound());
        expectLookup().andRespond(withSuccess(paid(9900), MediaType.APPLICATION_JSON));
        expectLookup().andRespond(withSuccess(paid(9900), MediaType.APPLICATION_JSON));

        mvc.perform(webhook("Transaction.Paid")).andExpect(status().isBadGateway());
        assertPendingWithoutEntitlement();

        mvc.perform(webhook("Transaction.Paid")).andExpect(status().isOk());
        mvc.perform(webhook("Transaction.Paid")).andExpect(status().isOk());

        assertThat(orderStatus()).isEqualTo("PAID");
        assertThat(jdbc.queryForList("SELECT amount FROM payments WHERE merchant_uid = ?", Integer.class, orderId))
                .containsExactly(9900);
        assertThat(jdbc.queryForObject("SELECT grade FROM users WHERE id = ?", String.class, userId)).isEqualTo("PLUS");
        assertThat(plusExpiry()).isEqualTo(LocalDateTime.now(CLOCK).plusDays(30));
        portOne.verify();
    }

    @Test
    void verifyAndSignedWebhookConfirmTheSameOrderConcurrentlyOnlyOnce() throws Exception {
        when(authenticatedUserProvider.requireUserId()).thenReturn(userId);
        var lookedUp = new CountDownLatch(2);
        var paidResponse = withSuccess(paid(9900), MediaType.APPLICATION_JSON);
        org.springframework.test.web.client.ResponseCreator concurrentResponse = request -> {
            lookedUp.countDown();
            try {
                assertThat(lookedUp.await(10, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException("Interrupted while waiting for both payment lookups", error);
            }
            return paidResponse.createResponse(request);
        };
        expectLookup().andRespond(concurrentResponse);
        expectLookup().andRespond(concurrentResponse);

        var requests = Executors.newFixedThreadPool(2);
        try {
            var browser = requests.submit(() -> mvc.perform(verifyRequest()).andExpect(status().isOk()));
            var webhook = requests.submit(() -> mvc.perform(webhook("Transaction.Paid")).andExpect(status().isOk()));
            browser.get(20, TimeUnit.SECONDS);
            webhook.get(20, TimeUnit.SECONDS);
        } finally {
            requests.shutdownNow();
        }
        assertThat(orderStatus()).isEqualTo("PAID");
        assertThat(jdbc.queryForList("SELECT amount FROM payments WHERE merchant_uid = ?", Integer.class, orderId))
                .containsExactly(9900);
        assertThat(plusExpiry()).isEqualTo(LocalDateTime.now(CLOCK).plusDays(30));
        portOne.verify();
    }

    @Test
    void refundConfirmedBeforeDelayedBrowserVerificationCannotGrantPlus() throws Exception {
        when(authenticatedUserProvider.requireUserId()).thenReturn(userId);
        var browserLookingUp = new CountDownLatch(1);
        var refundApplied = new CountDownLatch(1);
        var stalePaid = withSuccess(paid(9900), MediaType.APPLICATION_JSON);
        expectLookup().andRespond(request -> {
            browserLookingUp.countDown();
            try {
                assertThat(refundApplied.await(10, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException("Interrupted while waiting for the refund", error);
            }
            return stalePaid.createResponse(request);
        });
        expectLookup().andRespond(withSuccess(cancelledPayment(), MediaType.APPLICATION_JSON));

        var requests = Executors.newSingleThreadExecutor();
        try {
            var browser = requests.submit(() -> mvc.perform(verifyRequest()).andExpect(status().isConflict()));
            assertThat(browserLookingUp.await(10, TimeUnit.SECONDS)).isTrue();
            mvc.perform(webhook("Transaction.Cancelled")).andExpect(status().isOk());
            assertThat(orderStatus()).isEqualTo("CANCELLED");
            refundApplied.countDown();
            browser.get(20, TimeUnit.SECONDS);
        } finally {
            refundApplied.countDown();
            requests.shutdownNow();
        }
        assertThat(orderStatus()).isEqualTo("CANCELLED");
        assertNoEntitlement();
        portOne.verify();
    }

    @Test
    void fullCancellationRetriesWithoutRevokingPlusUntilProviderConfirms() throws Exception {
        expectLookup().andRespond(withSuccess(paid(9900), MediaType.APPLICATION_JSON));
        expectLookup().andRespond(withResourceNotFound());
        expectLookup().andRespond(withSuccess(cancelledPayment(), MediaType.APPLICATION_JSON));

        mvc.perform(webhook("Transaction.Paid")).andExpect(status().isOk());
        mvc.perform(webhook("Transaction.Cancelled")).andExpect(status().isBadGateway());
        assertThat(orderStatus()).isEqualTo("PAID");
        assertThat(plusExpiry()).isEqualTo(LocalDateTime.now(CLOCK).plusDays(30));

        mvc.perform(webhook("Transaction.Cancelled")).andExpect(status().isOk());
        assertThat(orderStatus()).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT status FROM payments WHERE merchant_uid = ?", String.class, orderId))
                .isEqualTo("cancelled");
        assertThat(jdbc.queryForObject("SELECT grade FROM users WHERE id = ?", String.class, userId)).isEqualTo("BASIC");
        assertThat(plusExpiry()).isEqualTo(LocalDateTime.now(CLOCK));
        portOne.verify();
    }

    @Test
    void cancellationLookupMustIdentifyTheOriginalPaymentBeforeChangingEntitlement() throws Exception {
        String cancelled = cancelledPayment();
        expectLookup().andRespond(withSuccess(paid(9900), MediaType.APPLICATION_JSON));
        expectLookup().andRespond(withSuccess(cancelled.replace("\"id\":\"" + orderId + "\"", "\"id\":\"other-payment\""),
                MediaType.APPLICATION_JSON));
        expectLookup().andRespond(withSuccess(cancelled.replace("store-test", "other-store"), MediaType.APPLICATION_JSON));
        expectLookup().andRespond(withSuccess(cancelled.replace("\"KRW\"", "\"USD\""), MediaType.APPLICATION_JSON));
        expectLookup().andRespond(withSuccess(cancelled.replace("\"transactionId\":\"tx-" + orderId + "\"", "\"transactionId\":\"\""),
                MediaType.APPLICATION_JSON));
        expectLookup().andRespond(withSuccess(cancelled.replace("\"CANCELLED\"", "\"PARTIAL_CANCELLED\""), MediaType.APPLICATION_JSON));
        expectLookup().andRespond(withSuccess(cancelled, MediaType.APPLICATION_JSON));

        mvc.perform(webhook("Transaction.Paid")).andExpect(status().isOk());
        for (int attempt = 0; attempt < 4; attempt++) {
            mvc.perform(webhook("Transaction.Cancelled")).andExpect(status().isBadGateway());
            assertThat(orderStatus()).isEqualTo("PAID");
            assertThat(plusExpiry()).isEqualTo(LocalDateTime.now(CLOCK).plusDays(30));
        }
        mvc.perform(webhook("Transaction.PartialCancelled")).andExpect(status().isOk());
        assertThat(orderStatus()).isEqualTo("PAID");
        assertThat(plusExpiry()).isEqualTo(LocalDateTime.now(CLOCK).plusDays(30));

        mvc.perform(webhook("Transaction.Cancelled")).andExpect(status().isOk());
        assertThat(orderStatus()).isEqualTo("CANCELLED");
        assertThat(plusExpiry()).isEqualTo(LocalDateTime.now(CLOCK));
        portOne.verify();
    }

    @Test
    void cancellationWebhookNeverGrantsPlusFromAStalePaidLookup() throws Exception {
        expectLookup().andRespond(withSuccess(paid(9900), MediaType.APPLICATION_JSON));
        expectLookup().andRespond(withSuccess(cancelledPayment(), MediaType.APPLICATION_JSON));

        mvc.perform(webhook("Transaction.Cancelled")).andExpect(status().isBadGateway());
        assertPendingWithoutEntitlement();
        mvc.perform(webhook("Transaction.Cancelled")).andExpect(status().isOk());
        assertThat(orderStatus()).isEqualTo("CANCELLED");
        assertNoEntitlement();
        portOne.verify();
    }

    private ResponseActions expectLookup() {
        return portOne.expect(requestTo("https://api.portone.io/payments/" + orderId + "?storeId=store-test"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "PortOne test-api-only"));
    }

    private String paid(int amount) {
        return """
                {"status":"PAID","id":"%s","transactionId":"tx-%s","storeId":"store-test","currency":"KRW","channel":{"type":"TEST","key":"test-channel"},
                 "amount":{"total":%d,"paid":%d,"cancelled":0}}
                """.formatted(orderId, orderId, amount, amount);
    }

    private String cancelledPayment() {
        return paid(9900).replace("\"PAID\"", "\"CANCELLED\"").replace("\"cancelled\":0", "\"cancelled\":9900");
    }

    private MockHttpServletRequestBuilder webhook(String type) throws Exception {
        byte[] body = """
                {"type":"%s","data":{"paymentId":"%s","storeId":"store-test"}}
                """.formatted(type, orderId).getBytes(StandardCharsets.UTF_8);
        String id = type + "-" + orderId;
        String timestamp = Long.toString(CLOCK.instant().getEpochSecond());
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("salus-integration-test".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((id + "." + timestamp + ".").getBytes(StandardCharsets.UTF_8));
        String signature = "v1," + Base64.getEncoder().encodeToString(mac.doFinal(body));
        return post("/api/payments/webhook").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("webhook-id", id).header("webhook-timestamp", timestamp).header("webhook-signature", signature);
    }

    private MockHttpServletRequestBuilder verifyRequest() {
        return post("/api/payments/verify").contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentId\":\"%s\"}".formatted(orderId));
    }

    private void assertPendingWithoutEntitlement() {
        assertThat(orderStatus()).isEqualTo("PENDING");
        assertNoEntitlement();
    }

    private void assertNoEntitlement() {
        assertThat(jdbc.queryForList("SELECT amount FROM payments WHERE merchant_uid = ?", Integer.class, orderId)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT grade FROM users WHERE id = ?", String.class, userId)).isEqualTo("BASIC");
        assertThat(plusExpiry()).isNull();
    }

    private String orderStatus() {
        return jdbc.queryForObject("SELECT status FROM payment_orders WHERE merchant_uid = ?", String.class, orderId);
    }

    private LocalDateTime plusExpiry() {
        return jdbc.queryForObject("SELECT plus_expires_at FROM users WHERE id = ?", LocalDateTime.class, userId);
    }
}
