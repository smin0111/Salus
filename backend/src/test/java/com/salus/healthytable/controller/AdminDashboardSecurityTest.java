package com.salus.healthytable.controller;

import com.salus.healthytable.config.CoopHeaderFilter;
import com.salus.healthytable.config.SecurityConfig;
import com.salus.healthytable.domain.UserGrade;
import com.salus.healthytable.repository.ActivityLogRepository;
import com.salus.healthytable.repository.PaymentOrderRepository;
import com.salus.healthytable.repository.PaymentRepository;
import com.salus.healthytable.repository.UserRepository;
import com.salus.healthytable.security.ApiSecurityErrorHandler;
import com.salus.healthytable.security.IpWhitelistFilter;
import com.salus.healthytable.security.JwtAuthenticationFilter;
import com.salus.healthytable.security.JwtTokenProvider;
import com.salus.healthytable.service.DashboardStatsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 관리자 대시보드 API의 보안 규칙과 통계 응답 테스트입니다.
 */
@WebMvcTest(AdminDashboardController.class)
@Import({
        SecurityConfig.class,
        JwtAuthenticationFilter.class,
        CoopHeaderFilter.class,
        IpWhitelistFilter.class,
        ApiSecurityErrorHandler.class,
        DashboardStatsService.class
})
@TestPropertySource(properties = {
        "app.cors.allowed-origins=http://localhost:3000",
        "app.admin.ip-whitelist.enabled=false"
})
class AdminDashboardSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private UserRepository userRepository;

    @MockBean
    private ActivityLogRepository activityLogRepository;

    @MockBean
    private PaymentRepository paymentRepository;

    @MockBean
    private PaymentOrderRepository paymentOrderRepository;

    @MockBean
    private HealthEndpoint healthEndpoint;

    @MockBean
    private Clock clock;

    @MockBean
    private JwtTokenProvider jwtTokenProvider;

    // 날짜 경계 계산을 검증할 수 있도록 고정 Clock을 설정합니다.
    @org.junit.jupiter.api.BeforeEach
    void setUpClock() {
        when(clock.instant()).thenReturn(Instant.parse("2026-07-05T03:00:00Z"));
        when(clock.getZone()).thenReturn(ZoneId.of("Asia/Seoul"));
    }

    // 로그인하지 않은 사용자는 관리자 권한 확인 API에 401을 받아야 합니다.
    @Test
    void unauthenticatedUserCannotCheckAdminAuth() throws Exception {
        mockMvc.perform(get("/api/admin/dashboard/auth-check"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").value("로그인이 필요합니다."))
                .andExpect(jsonPath("$.path").value("/api/admin/dashboard/auth-check"));
    }

    // 일반 사용자는 관리자 권한 확인 API에 403을 받아야 합니다.
    @Test
    void ordinaryUserCannotCheckAdminAuth() throws Exception {
        mockMvc.perform(get("/api/admin/dashboard/auth-check").with(user("1").roles("USER")))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("접근 권한이 없습니다."))
                .andExpect(jsonPath("$.path").value("/api/admin/dashboard/auth-check"));
    }

    // 관리자는 통계를 조회하지 않고도 권한 확인에 성공해야 합니다.
    @Test
    void adminCanCheckAdminAuthWithoutLoadingStats() throws Exception {
        mockMvc.perform(get("/api/admin/dashboard/auth-check").with(user("1").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true));

        verifyNoInteractions(userRepository, activityLogRepository, paymentRepository);
    }

    // 로그인하지 않은 사용자는 통계를 볼 수 없어야 합니다.
    @Test
    void unauthenticatedUserCannotReadAdminStats() throws Exception {
        mockMvc.perform(get("/api/admin/dashboard/stats"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").value("로그인이 필요합니다."))
                .andExpect(jsonPath("$.path").value("/api/admin/dashboard/stats"));
    }

    // 일반 사용자는 통계를 볼 수 없어야 합니다.
    @Test
    void ordinaryUserCannotReadAdminStats() throws Exception {
        mockMvc.perform(get("/api/admin/dashboard/stats").with(user("1").roles("USER")))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("접근 권한이 없습니다."))
                .andExpect(jsonPath("$.path").value("/api/admin/dashboard/stats"));
    }

    // 이용 흐름 집계도 관리자만 보고, 재이용 7일이 다 지난 최근 30일 가입자만 셉니다.
    @Test
    void onlyAdminCanReadUsageFunnel() throws Exception {
        mockMvc.perform(get("/api/admin/dashboard/usage-funnel")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/dashboard/usage-funnel").with(user("1").roles("USER"))).andExpect(status().isForbidden());

        com.salus.healthytable.repository.UserRepository.UsageFunnelRow row =
                org.mockito.Mockito.mock(com.salus.healthytable.repository.UserRepository.UsageFunnelRow.class);
        when(row.getMembers()).thenReturn(4L);
        when(row.getReturned()).thenReturn(2L);
        org.mockito.ArgumentCaptor<LocalDateTime> from = org.mockito.ArgumentCaptor.forClass(LocalDateTime.class);
        org.mockito.ArgumentCaptor<LocalDateTime> before = org.mockito.ArgumentCaptor.forClass(LocalDateTime.class);
        when(userRepository.countUsageFunnel(from.capture(), before.capture())).thenReturn(row);
        mockMvc.perform(get("/api/admin/dashboard/usage-funnel").with(user("1").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members").value(4))
                .andExpect(jsonPath("$.returned").value(2));
        org.assertj.core.api.Assertions.assertThat(from.getValue()).isEqualTo(before.getValue().minusDays(30));
    }

    // 관리자는 통계를 조회할 수 있어야 합니다.
    @Test
    void adminCanReadAdminStats() throws Exception {
        when(userRepository.count()).thenReturn(10L);
        when(userRepository.countByGradeAndPlusExpiresAtAfter(org.mockito.ArgumentMatchers.eq(UserGrade.PLUS), org.mockito.ArgumentMatchers.any())).thenReturn(2L);
        when(userRepository.countByCreatedAtAfter(any(LocalDateTime.class))).thenReturn(1L);
        when(activityLogRepository.countByActivityDate(any(LocalDate.class))).thenReturn(5L);
        when(activityLogRepository.countByActivityDateAndHasAiInteraction(any(LocalDate.class), eq(true)))
                .thenReturn(3L);
        when(paymentRepository.countByPaidAtBetweenAndStatus(
                any(LocalDateTime.class), any(LocalDateTime.class), eq("paid")))
                .thenReturn(1L, 7L);
        when(paymentRepository.sumAmountByPaidAtBetweenAndStatus(
                any(LocalDateTime.class), any(LocalDateTime.class), eq("paid")))
                .thenReturn(9900L, 69300L);
        when(paymentRepository.findDailyPaymentStats(any(LocalDateTime.class))).thenReturn(List.of());

        mockMvc.perform(get("/api/admin/dashboard/stats").with(user("1").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalUsers").value(10))
                .andExpect(jsonPath("$.plusUsers").value(2))
                .andExpect(jsonPath("$.todayPaymentAmount").value(9900))
                .andExpect(jsonPath("$.monthPaymentAmount").value(69300));
    }

    // 통계 응답에 개인정보나 원본 로그가 포함되면 안 됩니다.
    @Test
    void adminStatsDoesNotExposePersonalDataOrRawLogs() throws Exception {
        mockMvc.perform(get("/api/admin/dashboard/stats").with(user("1").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.users").doesNotExist())
                .andExpect(jsonPath("$.allergies").doesNotExist())
                .andExpect(jsonPath("$.healthProfiles").doesNotExist())
                .andExpect(jsonPath("$.payments").doesNotExist())
                .andExpect(jsonPath("$.errorLogs").doesNotExist());
    }

    // 서버 상태는 Actuator 헬스 체크 결과만 반영하고, 점검하지 못한 항목을 정상으로 적지 않아야 합니다.
    @Test
    void adminStatsUsesActuatorHealthForApplicationStatus() throws Exception {
        when(healthEndpoint.health()).thenReturn(Health.down().build());
        when(healthEndpoint.healthForPath("db")).thenReturn(Health.up().build());
        when(healthEndpoint.healthForPath("redis")).thenReturn(null);

        mockMvc.perform(get("/api/admin/dashboard/stats").with(user("1").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serverStatus.application").value("unhealthy"))
                .andExpect(jsonPath("$.serverStatus.auth").doesNotExist())
                .andExpect(jsonPath("$.serverStatus.redis").value("unknown"))
                .andExpect(jsonPath("$.serverStatus.db").value("healthy"))
                .andExpect(jsonPath("$.serverStatus.chat").doesNotExist())
                .andExpect(jsonPath("$.serverStatus.recipe").doesNotExist())
                .andExpect(jsonPath("$.serverStatus.payment").doesNotExist());
    }

    // 오늘/어제 경계는 주입한 Clock 기준으로 계산해야 합니다.
    @Test
    void adminStatsUsesConfiguredClockForDailyBoundaries() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-07-05T15:30:00Z"));
        when(clock.getZone()).thenReturn(ZoneId.of("Asia/Seoul"));

        mockMvc.perform(get("/api/admin/dashboard/stats").with(user("1").roles("ADMIN")))
                .andExpect(status().isOk());

        LocalDate expectedToday = LocalDate.of(2026, 7, 6);
        LocalDateTime expectedTodayStart = LocalDateTime.of(2026, 7, 6, 0, 0);
        LocalDateTime expectedTodayEnd = LocalDateTime.of(2026, 7, 7, 0, 0);

        verify(userRepository).countByCreatedAtAfter(expectedTodayStart);
        verify(activityLogRepository).countByActivityDate(expectedToday);
        verify(paymentRepository).countByPaidAtBetweenAndStatus(expectedTodayStart, expectedTodayEnd, "paid");
        verify(paymentRepository).sumAmountByPaidAtBetweenAndStatus(expectedTodayStart, expectedTodayEnd, "paid");
    }

    // 일별 결제 통계 날짜를 MM-dd 형식으로 안전하게 변환해야 합니다.
    @Test
    void adminStatsFormatsDailyPaymentStatsSafely() throws Exception {
        when(paymentRepository.findDailyPaymentStats(any(LocalDateTime.class))).thenReturn(Arrays.asList(
                new Object[] { LocalDate.of(2026, 7, 3), 2L, 9900L },
                null,
                new Object[] { "bad", null, "ignored" }));

        mockMvc.perform(get("/api/admin/dashboard/stats").with(user("1").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dailyPaymentStats[0].date").value("07-03"))
                .andExpect(jsonPath("$.dailyPaymentStats[0].count").value(2))
                .andExpect(jsonPath("$.dailyPaymentStats[0].amount").value(9900))
                .andExpect(jsonPath("$.dailyPaymentStats[1].date").value("??-??"))
                .andExpect(jsonPath("$.dailyPaymentStats[2].date").value("bad"))
                .andExpect(jsonPath("$.dailyPaymentStats[2].count").value(0))
                .andExpect(jsonPath("$.dailyPaymentStats[2].amount").value(0));
    }
}
