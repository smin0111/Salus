package com.salus.healthytable.service;

import com.salus.healthytable.domain.*;
import com.salus.healthytable.dto.PaymentDto;
import com.salus.healthytable.repository.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.support.*;
import org.springframework.web.client.RestTemplate;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MonthlySubscriptionServiceTest {
    final LocalDateTime jan = LocalDateTime.of(2027,1,31,13,0);
    final PlusSubscriptionRepository subs = mock(PlusSubscriptionRepository.class);
    final UserRepository users = mock(UserRepository.class);
    final PaymentOrderRepository orders = mock(PaymentOrderRepository.class);
    final PaymentService payments = mock(PaymentService.class);
    final PaymentTxHelper paymentTx = mock(PaymentTxHelper.class);
    final MonthlyBillingGateway gateway = mock(MonthlyBillingGateway.class);
    final TransactionTemplate tx = mock(TransactionTemplate.class);
    final Clock clock = mock(Clock.class);
    final User user = new User();
    final PlusSubscription sub = new PlusSubscription();
    final Map<String, PaymentOrder> stored = new HashMap<>();
    final MonthlySubscriptionService service = new MonthlySubscriptionService(subs, users, orders, payments, paymentTx, gateway, tx, clock);

    private static MonthlyBillingGateway.PaymentState result(String status) {
        return new MonthlyBillingGateway.PaymentState(status, "test-transaction");
    }

    void time(LocalDateTime date) { when(clock.instant()).thenReturn(date.toInstant(ZoneOffset.UTC)); }

    @BeforeEach void setup() {
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        time(jan);
        when(tx.execute(any())).thenAnswer(inv -> ((TransactionCallback<?>)inv.getArgument(0)).doInTransaction(null));
        when(gateway.configured()).thenReturn(true);
        when(payments.productInfo()).thenReturn(new PaymentDto.PlusStatus(true,false,null,"pass",9900,30,false,true));
        ReflectionTestUtils.setField(service,"enabled",true);
        user.setId(1L);
        when(users.findByIdForUpdate(1L)).thenReturn(Optional.of(user));
        when(subs.findById(1L)).thenReturn(Optional.of(sub));
        sub.setUserId(1L);
        when(orders.save(any())).thenAnswer(inv -> {
            PaymentOrder order = inv.getArgument(0);
            stored.put(order.getMerchantUid(), order);
            return order;
        });
        when(orders.findByMerchantUid(anyString())).thenAnswer(inv -> Optional.ofNullable(stored.get(inv.getArgument(0))));
        when(payments.verify(anyString(),eq(1L))).thenAnswer(inv -> {
            stored.get(inv.getArgument(0)).setStatus(PaymentOrderStatus.PAID);
            return null;
        });
        when(subs.findTop50ByRetryAtLessThanEqualOrderByRetryAt(any())).thenReturn(List.of(sub));
    }

    @Test void monthlyRenewalClampsFebruaryAndReturnsToMarch31ThenStopsOnCancellation() {
        String issue = service.setup(1L).issueId();
        when(gateway.matches("key",issue)).thenReturn(true);
        when(gateway.encrypt(issue,"key")).thenReturn("cipher");
        when(gateway.decrypt(issue,"cipher")).thenReturn("key");
        when(gateway.paymentStatus(anyString())).thenReturn(result("ABSENT"), result("PAID"), result("ABSENT"), result("PAID"));
        assertThat(service.activate(1L,"key",issue).nextChargeAt()).isEqualTo(jan.plusMonths(1));
        time(jan.plusMonths(1));
        service.renewDue();
        assertThat(sub.getNextChargeAt()).isEqualTo(jan.plusMonths(2));
        assertThat(stored.values()).extracting(PaymentOrder::getPlusDays).containsExactlyInAnyOrder(28,31);
        service.cancel(1L);
        time(jan.plusMonths(2));
        service.renewDue();
        verify(gateway,times(2)).charge(anyString(),eq("key"),eq(issue));
        assertThat(sub.getEncryptedKey()).isNull();
    }

    @Test void lostChargeResponseReconcilesSameOrderWithoutChargingAgain() {
        String issue = service.setup(1L).issueId();
        when(gateway.matches("key",issue)).thenReturn(true);
        when(gateway.encrypt(issue,"key")).thenReturn("cipher");
        when(gateway.decrypt(issue,"cipher")).thenReturn("key");
        when(gateway.paymentStatus(anyString())).thenReturn(result("ABSENT"), result("PAID"));
        doThrow(new org.springframework.web.client.ResourceAccessException("timeout"))
                .when(gateway).charge(anyString(),eq("key"),eq(issue));
        assertThat(service.activate(1L,"key",issue).state()).isEqualTo("PROCESSING");
        service.cancel(1L);
        time(jan.plusMinutes(3));
        service.renewDue();
        assertThat(sub.getState()).isEqualTo(PlusSubscription.State.CANCELLED);
        assertThat(sub.getNextChargeAt()).isNull();
        verify(payments).verify(sub.getCurrentOrder(),1L);
        verify(gateway).charge(sub.getCurrentOrder(),"key",issue);
        assertThat(stored).hasSize(1);
    }

    @Test void keyOfAnotherCustomerCannotCreateOrder() {
        String issue = service.setup(1L).issueId();
        assertThatThrownBy(() -> service.activate(1L,"foreign",issue)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        verify(orders,never()).save(any());
    }

    @Test void unresolvedEarlierPaymentBlocksTheFirstSubscriptionCharge() {
        String issue = service.setup(1L).issueId();
        when(gateway.matches("key", issue)).thenReturn(true);
        doThrow(new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT))
                .when(payments).requirePriorPaymentsConfirmed(1L);

        assertThatThrownBy(() -> service.activate(1L, "key", issue))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);

        assertThat(sub.getState()).isEqualTo(PlusSubscription.State.SETUP);
        verify(orders, never()).save(any());
        verify(gateway, never()).charge(anyString(), anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"FAILED", "CANCELLED", "UNKNOWN"})
    void closesOnlyConfirmedUnsuccessfulOrders(String outcome) {
        String issue = service.setup(1L).issueId();
        when(gateway.matches("key", issue)).thenReturn(true);
        when(gateway.paymentStatus(anyString())).thenReturn(result(outcome));
        when(paymentTx.closeUnsuccessfulMonthlyOrder(anyString(), eq(1L), eq(result(outcome)))).thenReturn(true);

        var status = service.activate(1L, "key", issue);

        verify(gateway, never()).charge(anyString(), anyString(), anyString());
        verify(payments, never()).verify(anyString(), anyLong());
        if ("UNKNOWN".equals(outcome)) {
            assertThat(status.state()).isEqualTo("PROCESSING");
            verifyNoInteractions(paymentTx);
        } else {
            assertThat(status.state()).isEqualTo("FAILED");
            verify(paymentTx).closeUnsuccessfulMonthlyOrder(sub.getCurrentOrder(), 1L, result(outcome));
        }
    }

    @Test
    void paidStatusWithRejectedAmountKeepsTheMonthlyOrderUnconfirmed() {
        String issue = service.setup(1L).issueId();
        when(gateway.matches("key", issue)).thenReturn(true);
        when(gateway.paymentStatus(anyString())).thenReturn(result("PAID"));
        doThrow(new IllegalArgumentException("금액이 일치하지 않습니다")).when(payments).verify(anyString(), eq(1L));

        assertThat(service.activate(1L, "key", issue).state()).isEqualTo("PROCESSING");
        assertThat(stored.get(sub.getCurrentOrder()).getStatus()).isEqualTo(PaymentOrderStatus.PENDING);
        assertThat(user.getPlusExpiresAt()).isNull();
        verify(gateway, never()).charge(anyString(), anyString(), anyString());
        verifyNoInteractions(paymentTx);
    }

    @Test
    void monthlyGatewayAcceptsOnlyMatchingSnapshotsAndActualNotFound() {
        var restTemplate = new RestTemplate();
        var provider = MockRestServiceServer.bindTo(restTemplate).build();
        var billing = new MonthlyBillingGateway(restTemplate, "test-only", "store-test", "channel-test", "");
        String uri = "https://api.portone.io/payments/order-test?storeId=store-test";
        for (String json : List.of(
                "{\"id\":\"other-order\",\"storeId\":\"store-test\",\"status\":\"FAILED\"}",
                "{\"id\":\"order-test\",\"storeId\":\"some-store\",\"status\":\"CANCELLED\"}",
                "{\"id\":\"order-test\",\"storeId\":\"store-test\",\"status\":\"ABSENT\"}",
                "{\"id\":\"order-test\",\"storeId\":\"store-test\",\"status\":\"CANCELLED\",\"transactionId\":\"tx1\"}")) {
            provider.expect(requestTo(uri)).andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
        }
        provider.expect(requestTo(uri)).andRespond(withResourceNotFound());

        for (int i = 0; i < 3; i++) {
            assertThat(billing.paymentStatus("order-test").status()).isEqualTo("UNKNOWN");
        }
        assertThat(billing.paymentStatus("order-test")).isEqualTo(new MonthlyBillingGateway.PaymentState("CANCELLED", "tx1"));
        assertThat(billing.paymentStatus("order-test").status()).isEqualTo("ABSENT");
        provider.verify();
    }

    @Test void leapYearAndYearBoundary() {
        LocalDateTime anchor = jan.withYear(2023).withMonth(12);
        assertThat(MonthlySubscriptionService.nextDate(anchor,anchor)).isEqualTo(anchor.plusMonths(1));
        assertThat(MonthlySubscriptionService.nextDate(anchor,anchor.plusMonths(1)).getDayOfMonth()).isEqualTo(29);
        assertThat(MonthlySubscriptionService.nextDate(anchor,anchor.plusMonths(2)).getDayOfMonth()).isEqualTo(31);
    }
}
