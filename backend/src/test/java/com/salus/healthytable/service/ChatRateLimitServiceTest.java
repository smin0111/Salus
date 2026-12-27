package com.salus.healthytable.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link ChatRateLimitService} 테스트입니다. 조작 가능한 가짜 Clock으로 1분 윈도우를 검증합니다.
 */
class ChatRateLimitServiceTest {

    private final MutableClock clock = new MutableClock();

    // 게스트는 IP 기준으로 분당 요청 수가 제한되고, 초과하면 429 예외가 나야 합니다.
    @Test
    void guestRequestsAreLimitedByClientIpPerMinute() {
        ChatRateLimitService service = new ChatRateLimitService(true, 2, 60, clock);
        MockHttpServletRequest request = requestFrom("203.0.113.10");

        service.checkAllowed(Optional.empty(), request);
        service.checkAllowed(Optional.empty(), request);

        assertThatThrownBy(() -> service.checkAllowed(Optional.empty(), request))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
                    assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(ex.getReason()).isEqualTo("AI 요청이 너무 많습니다. 60초 후 다시 시도해 주세요.");
                    assertThat(ex.getHeaders().getFirst("Retry-After")).isEqualTo("60");
                });
    }

    @Test
    void guestSearchQuotaFollowsTheBrowserButMinuteLimitFollowsTheNetwork() {
        ChatRateLimitService service = new ChatRateLimitService(true, 1, 60, clock);
        var first = requestFrom("203.0.113.10");
        var second = requestFrom("203.0.113.10");
        var moved = requestFrom("198.51.100.9");
        String firstId = "0123456789abcdef0123456789abcdef";
        String secondId = "fedcba9876543210fedcba9876543210";
        first.addHeader("X-Salus-Guest-Id", firstId);
        second.addHeader("X-Salus-Guest-Id", secondId);
        moved.addHeader("X-Salus-Guest-Id", firstId);

        assertThat(service.resolveSearchQuotaSubject(Optional.empty(), first)).isEqualTo("guest-client:" + firstId);
        assertThat(service.resolveSearchQuotaSubject(Optional.empty(), second)).isEqualTo("guest-client:" + secondId);
        assertThat(service.resolveSearchQuotaSubject(Optional.empty(), moved)).isEqualTo("guest-client:" + firstId);
        assertThat(service.resolveSearchQuotaSubject(Optional.of(42L), first)).isEqualTo("user:42");

        service.checkAllowed(Optional.empty(), first);
        assertThatThrownBy(() -> service.checkAllowed(Optional.empty(), second))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
    }

    @Test
    void missingAndMalformedGuestIdsUseTheIpFallback() {
        ChatRateLimitService service = new ChatRateLimitService(true, 1, 60, clock);
        var request = requestFrom("203.0.113.10");
        assertThat(service.resolveSearchQuotaSubject(Optional.empty(), request)).isEqualTo("guest:203.0.113.10");
        request.addHeader("X-Salus-Guest-Id", "user:42");
        assertThat(service.resolveSearchQuotaSubject(Optional.empty(), request)).isEqualTo("guest:203.0.113.10");
    }

    // 1분이 지나면 게스트 제한이 초기화되어야 합니다.
    @Test
    void guestLimitResetsAfterOneMinuteWindow() {
        ChatRateLimitService service = new ChatRateLimitService(true, 1, 60, clock);
        MockHttpServletRequest request = requestFrom("203.0.113.11");

        service.checkAllowed(Optional.empty(), request);
        clock.advanceMillis(60_000L);

        service.checkAllowed(Optional.empty(), request);
    }

    // 로그인 사용자는 같은 IP를 공유해도 사용자 ID 기준으로 따로 제한되어야 합니다.
    @Test
    void authenticatedRequestsAreLimitedByUserIdNotSharedIp() {
        ChatRateLimitService service = new ChatRateLimitService(true, 1, 1, clock);
        MockHttpServletRequest request = requestFrom("203.0.113.12");

        service.checkAllowed(Optional.of(1L), request);
        service.checkAllowed(Optional.of(2L), request);

        assertThatThrownBy(() -> service.checkAllowed(Optional.of(1L), request))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex ->
                        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
    }

    // 제한 기능이 꺼져 있으면 반복 요청을 모두 허용해야 합니다.
    @Test
    void disabledLimiterAllowsRepeatedRequests() {
        ChatRateLimitService service = new ChatRateLimitService(false, 1, 1, clock);
        MockHttpServletRequest request = requestFrom("203.0.113.13");

        service.checkAllowed(Optional.empty(), request);
        service.checkAllowed(Optional.empty(), request);
        service.checkAllowed(Optional.of(1L), request);
        service.checkAllowed(Optional.of(1L), request);
    }

    // 사용자가 X-Forwarded-For에 아무 IP나 적어도 게스트 제한을 피하지 못합니다(2026-10-17 리뷰: 헤더만 바꾼 3회 요청이 모두 통과).
    @Test
    void spoofedForwardedForDoesNotBypassGuestLimit() {
        MutableClock clock = new MutableClock();
        ChatRateLimitService service = new ChatRateLimitService(true, 1, 60, clock);

        // 믿을 수 있는 프록시를 거치지 않은 요청: 헤더는 무시하고 접속 주소로 셉니다.
        MockHttpServletRequest first = requestFrom("203.0.113.9");
        first.addHeader("X-Forwarded-For", "1.1.1.1");
        service.checkAllowed(Optional.empty(), first);
        MockHttpServletRequest second = requestFrom("203.0.113.9");
        second.addHeader("X-Forwarded-For", "2.2.2.2");
        assertThatThrownBy(() -> service.checkAllowed(Optional.empty(), second))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(service.resolveClientKey(Optional.empty(), second)).isEqualTo("guest:203.0.113.9");
    }

    // 믿을 수 있는 프록시(nginx)를 거친 요청은 프록시가 붙인 오른쪽 주소를 씁니다. 사용자가 앞에 적은 왼쪽 값은 무시합니다.
    @Test
    void trustedProxyUsesRightmostUntrustedAddress() {
        ChatRateLimitService service = new ChatRateLimitService(true, 10, 60, "127.0.0.1/32,::1/128,172.16.0.0/12", new MutableClock());

        MockHttpServletRequest viaNginx = requestFrom("172.18.0.5");
        viaNginx.addHeader("X-Forwarded-For", "9.9.9.9, 198.51.100.7");
        assertThat(service.resolveClientKey(Optional.empty(), viaNginx)).isEqualTo("guest:198.51.100.7");

        MockHttpServletRequest twoProxies = requestFrom("127.0.0.1");
        twoProxies.addHeader("X-Forwarded-For", "198.51.100.7, 172.18.0.1");
        assertThat(service.resolveClientKey(Optional.empty(), twoProxies)).isEqualTo("guest:198.51.100.7");

        MockHttpServletRequest garbage = requestFrom("172.18.0.5");
        garbage.addHeader("X-Forwarded-For", "not-an-ip");
        assertThat(service.resolveClientKey(Optional.empty(), garbage)).isEqualTo("guest:172.18.0.5");
    }

    private MockHttpServletRequest requestFrom(String ip) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(ip);
        return request;
    }

    private static class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-07-04T00:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }

        void advanceMillis(long millis) {
            now = now.plusMillis(millis);
        }
    }
}
