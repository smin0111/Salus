package com.salus.healthytable.service;

import com.salus.healthytable.repository.ActivityLogRepository;
import com.salus.healthytable.repository.PaymentOrderRepository;
import com.salus.healthytable.repository.PaymentRepository;
import com.salus.healthytable.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.boot.actuate.health.Status;

import java.time.Clock;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DashboardStatsServiceTest {

    private final HealthEndpoint healthEndpoint = mock(HealthEndpoint.class);
    private final DashboardStatsService service = new DashboardStatsService(mock(UserRepository.class),
            mock(ActivityLogRepository.class), mock(PaymentRepository.class),
            mock(PaymentOrderRepository.class), healthEndpoint, Clock.systemUTC());

    // 점검하지 못한 상태(UNKNOWN·항목 없음·예외)를 정상이나 장애로 바꾸지 않습니다.
    @Test
    void healthResultsKeepUnknownSeparateFromFailure() {
        for (var expected : Map.of(Status.UP, "healthy", Status.DOWN, "unhealthy",
                Status.OUT_OF_SERVICE, "unhealthy", Status.UNKNOWN, "unknown").entrySet()) {
            when(healthEndpoint.healthForPath("db")).thenReturn(Health.status(expected.getKey()).build());
            assertThat(service.getStats().getServerStatus()).containsEntry("db", expected.getValue());
        }

        when(healthEndpoint.healthForPath("redis")).thenThrow(new IllegalStateException("down"));
        assertThat(service.getStats().getServerStatus())
                .containsEntry("application", "unknown").containsEntry("redis", "unknown");
    }
}
