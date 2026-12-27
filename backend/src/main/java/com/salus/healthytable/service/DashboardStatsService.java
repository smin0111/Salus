package com.salus.healthytable.service;

import com.salus.healthytable.domain.UserGrade;
import com.salus.healthytable.dto.AdminDashboardDTO;
import com.salus.healthytable.repository.ActivityLogRepository;
import com.salus.healthytable.repository.PaymentOrderRepository;
import com.salus.healthytable.repository.PaymentRepository;
import com.salus.healthytable.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.actuate.health.HealthComponent;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.boot.actuate.health.Status;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Supplier;

/**
 * 관리자 대시보드와 24시간 관제 화면이 함께 쓰는 집계 통계를 만듭니다.
 */
@Service
@RequiredArgsConstructor
public class DashboardStatsService {

    static final int UNCONFIRMED_DAYS = 7;
    static final int UNCONFIRMED_LIMIT = 50;
    static final int FUNNEL_DAYS = 30;
    static final int RETURN_DAYS = 7;

    private final UserRepository userRepository;
    private final ActivityLogRepository activityLogRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentOrderRepository paymentOrderRepository;
    private final HealthEndpoint healthEndpoint;
    private final Clock clock;

    /**
     * 대시보드 통계(회원, DAU, AI 사용량, 결제, 서버 상태)를 한 번에 조회합니다.
     * 모두 집계값이며 개인 단위 데이터(이메일, 이름, 건강 정보)는 담지 않습니다.
     */
    @Transactional(readOnly = true)
    public AdminDashboardDTO getStats() {
        LocalDate today = LocalDate.now(clock);
        LocalDateTime todayStart = today.atStartOfDay();
        LocalDateTime todayEnd = today.plusDays(1).atStartOfDay();

        LocalDate yesterday = today.minusDays(1);

        // ─── 사용자 통계 ───
        long totalUsers = userRepository.count();
        // 이용권 기간이 남은 PLUS만 셉니다(만료된 PLUS 등급은 BASIC으로 봄).
        long plusUsers = userRepository.countByGradeAndPlusExpiresAtAfter(UserGrade.PLUS, LocalDateTime.now(clock));
        long newUsers = userRepository.countByCreatedAtAfter(todayStart);

        // DAU (오늘 활동자)
        long dau = activityLogRepository.countByActivityDate(today);
        long dauYesterday = activityLogRepository.countByActivityDate(yesterday);
        // 전일 대비 증감률(%)을 소수점 첫째 자리까지 계산합니다. 어제 활동자가 0명이면 나눌 수 없으므로 0으로 둡니다.
        double dauTrend = dauYesterday > 0
                ? Math.round(((double) (dau - dauYesterday) / dauYesterday) * 1000.0) / 10.0
                : 0;

        // ─── AI API 비용 ───
        long aiInteractions = activityLogRepository.countByActivityDateAndHasAiInteraction(today, true);
        // 실제 청구 금액이 아니라, AI 사용 건수 × 건당 0.15로 계산한 추정치입니다.
        double apiCost = Math.round(aiInteractions * 0.15 * 100.0) / 100.0;

        // ─── 결제 통계 ───
        long todayPaymentCount = paymentRepository.countByPaidAtBetweenAndStatus(todayStart, todayEnd, "paid");
        long todayPaymentAmount = paymentRepository.sumAmountByPaidAtBetweenAndStatus(todayStart, todayEnd, "paid");

        LocalDateTime monthStart = today.withDayOfMonth(1).atStartOfDay();
        long monthPaymentCount = paymentRepository.countByPaidAtBetweenAndStatus(monthStart, todayEnd, "paid");
        long monthPaymentAmount = paymentRepository.sumAmountByPaidAtBetweenAndStatus(monthStart, todayEnd, "paid");

        // 최근 7일 일별 통계
        // 오늘을 포함해 7일이 되도록 6일 전 0시부터 조회합니다.
        LocalDateTime sevenDaysAgo = today.minusDays(6).atStartOfDay();
        List<Object[]> rawStats = paymentRepository.findDailyPaymentStats(sevenDaysAgo);
        List<AdminDashboardDTO.DailyPaymentStat> dailyStats = new ArrayList<>();
        for (Object[] row : safeRows(rawStats)) {
            dailyStats.add(AdminDashboardDTO.DailyPaymentStat.builder()
                    .date(formatDailyStatDate(valueAt(row, 0)))
                    .count(toLong(valueAt(row, 1)))
                    .amount(toLong(valueAt(row, 2)))
                    .build());
        }

        // ─── 서버 상태 ───
        Map<String, String> serverStatus = new LinkedHashMap<>();
        // 실제로 점검한 항목만 담습니다. 점검하지 않는 항목을 정상으로 적지 않습니다.
        serverStatus.put("application", healthStatus(healthEndpoint::health));
        serverStatus.put("db", healthStatus(() -> healthEndpoint.healthForPath("db")));
        serverStatus.put("redis", healthStatus(() -> healthEndpoint.healthForPath("redis")));

        return AdminDashboardDTO.builder()
                .totalUsers(totalUsers)
                .plusUsers(plusUsers)
                .dau(dau)
                .dauTrend(dauTrend)
                .newUsers(newUsers)
                .apiCost(apiCost)
                .serverStatus(serverStatus)
                .todayPaymentCount(todayPaymentCount)
                .todayPaymentAmount(todayPaymentAmount)
                .monthPaymentCount(monthPaymentCount)
                .monthPaymentAmount(monthPaymentAmount)
                .dailyPaymentStats(dailyStats)
                .build();
    }

    /** 결제창을 닫을 시간이 지났는데도 결과가 확정되지 않은 주문입니다(저장된 주문만 읽고 결제사에는 묻지 않음). */
    @Transactional(readOnly = true)
    public AdminDashboardDTO.UnconfirmedOrders unconfirmedOrders() {
        LocalDateTime now = LocalDateTime.now(clock);
        var rows = paymentOrderRepository.findUnconfirmed(now.minus(PaymentService.PAYMENT_IN_PROGRESS_WINDOW),
                now.minusDays(UNCONFIRMED_DAYS), UNCONFIRMED_LIMIT + 1);
        return new AdminDashboardDTO.UnconfirmedOrders(rows.stream().limit(UNCONFIRMED_LIMIT)
                .map(row -> new AdminDashboardDTO.UnconfirmedOrder(row.getPaymentId(), row.getMonthly() == 1,
                        row.getAmount(), row.getOrderedAt()))
                .toList(), rows.size() > UNCONFIRMED_LIMIT);
    }

    /** 재이용을 볼 7일이 다 지난 최근 30일 가입자의 이용 흐름입니다. 이미 저장된 기록의 유무만 세며 새로 수집하는 것은 없습니다. */
    @Transactional(readOnly = true)
    public AdminDashboardDTO.UsageFunnel usageFunnel() {
        LocalDate before = LocalDate.now(clock).minusDays(RETURN_DAYS);
        LocalDate from = before.minusDays(FUNNEL_DAYS);
        UserRepository.UsageFunnelRow row = userRepository.countUsageFunnel(from.atStartOfDay(), before.atStartOfDay());
        return new AdminDashboardDTO.UsageFunnel(from, before.minusDays(1), row.getMembers(), row.getViewed(),
                row.getSaved(), row.getLogged(), row.getReturned());
    }

    // 아래 메서드들은 네이티브 집계 결과(Object[])를 안전하게 꺼내기 위한 도우미입니다.
    private List<Object[]> safeRows(List<Object[]> rows) {
        return rows == null ? List.of() : rows;
    }

    private Object valueAt(Object[] row, int index) {
        if (row == null || row.length <= index) {
            return null;
        }
        return row[index];
    }

    private long toLong(Object value) {
        return value instanceof Number number ? number.longValue() : 0;
    }

    // Spring Boot Actuator의 헬스 체크 결과를 대시보드용 문자열(healthy/unhealthy/unknown)로 바꿉니다.
    // 점검 항목이 없거나 결과를 읽지 못하면 unknown입니다.
    private String healthStatus(Supplier<HealthComponent> check) {
        try {
            HealthComponent health = check.get();
            if (health == null || health.getStatus() == null || Status.UNKNOWN.equals(health.getStatus())) {
                return "unknown";
            }
            return Status.UP.equals(health.getStatus()) ? "healthy" : "unhealthy";
        } catch (RuntimeException ex) {
            return "unknown";
        }
    }

    // DB 드라이버에 따라 날짜가 LocalDate 또는 문자열(yyyy-MM-dd)로 올 수 있어 두 경우 모두 MM-dd로 맞춥니다.
    private String formatDailyStatDate(Object value) {
        if (value instanceof LocalDate date) {
            return date.format(DateTimeFormatter.ofPattern("MM-dd"));
        }
        if (value == null) {
            return "??-??";
        }

        String text = value.toString();
        return text.length() >= 10 ? text.substring(5, 10) : text;
    }
}
