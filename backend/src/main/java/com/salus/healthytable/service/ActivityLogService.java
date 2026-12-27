package com.salus.healthytable.service;

import com.salus.healthytable.domain.ActivityLog;
import com.salus.healthytable.domain.User;
import com.salus.healthytable.repository.ActivityLogRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

/**
 * 사용자의 일별 활동 기록을 남기는 서비스입니다.
 * 기록된 값은 관리자 대시보드의 DAU(일일 활동 사용자)와 AI 사용량 통계에 사용됩니다.
 */
@Service
@RequiredArgsConstructor
public class ActivityLogService {

    private final ActivityLogRepository activityLogRepository;
    private final Clock clock;

    // 로그인 후 서버가 접수한 채팅 요청 수. 모델 호출 횟수나 결제 한도와 무관하다.
    @Transactional
    public void recordChatRequest(Long userId) {
        activityLogRepository.recordChatRequest(userId, LocalDate.now(clock));
    }

    // 사용자의 전체 활동 기록을 조회합니다.
    public List<ActivityLog> getActivityLogs(User user) {
        return activityLogRepository.findByUser(user);
    }

    /**
     * 오늘 활동을 기록합니다. 하루에 한 행만 유지합니다.
     * 같은 날의 요청이 겹쳐도 DB에서 삽입과 AI 사용 표시를 한 번에 처리합니다.
     */
    @Transactional
    public ActivityLog logActivity(User user, boolean isAiInteraction) {
        LocalDate today = LocalDate.now(clock);
        activityLogRepository.recordDay(user.getId(), today, isAiInteraction);
        return activityLogRepository.findByUserAndActivityDate(user, today).orElseThrow();
    }
}
