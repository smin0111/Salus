package com.salus.healthytable.service;

import com.salus.healthytable.domain.ActivityLog;
import com.salus.healthytable.domain.User;
import com.salus.healthytable.repository.ActivityLogRepository;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ActivityLogService} 테스트입니다.
 */
class ActivityLogServiceTest {

    private final ActivityLogRepository activityLogRepository = mock(ActivityLogRepository.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-07-05T03:00:00Z"), ZoneId.of("Asia/Seoul"));
    private final ActivityLogService service = new ActivityLogService(activityLogRepository, clock);

    // 활동 기록 조회는 해당 사용자의 기록만 읽어야 합니다.
    @Test
    void getActivityLogsReadsOnlyCurrentUsersLogs() {
        User user = user(1L);
        ActivityLog log = new ActivityLog();
        when(activityLogRepository.findByUser(user)).thenReturn(List.of(log));

        List<ActivityLog> response = service.getActivityLogs(user);

        assertThat(response).containsExactly(log);
        verify(activityLogRepository).findByUser(user);
    }

    @Test
    void logActivityWritesSeoulDateAndReturnsThePersistedRow() {
        User user = user(1L);
        LocalDate seoulDate = LocalDate.of(2026, 7, 6);
        Clock seoulClock = Clock.fixed(Instant.parse("2026-07-05T15:30:00Z"), ZoneId.of("Asia/Seoul"));
        ActivityLogService seoulService = new ActivityLogService(activityLogRepository, seoulClock);
        ActivityLog stored = new ActivityLog();
        when(activityLogRepository.findByUserAndActivityDate(user, seoulDate)).thenReturn(Optional.of(stored));

        ActivityLog saved = seoulService.logActivity(user, true);

        assertThat(saved).isSameAs(stored);
        var calls = inOrder(activityLogRepository);
        calls.verify(activityLogRepository).recordDay(user.getId(), seoulDate, true);
        calls.verify(activityLogRepository).findByUserAndActivityDate(user, seoulDate);
    }

    private User user(Long id) {
        User user = new User();
        user.setId(id);
        return user;
    }
}
