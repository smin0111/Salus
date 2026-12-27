package com.salus.healthytable.dto;

import java.time.LocalDateTime;

/**
 * 오늘의 새 요리 찾기 이용량입니다.
 *
 * @param known     횟수를 확인했는지. false면 used·remaining은 null이고, 화면은 남은 횟수를 숫자로 보여 주지 않습니다.
 * @param unlimited 횟수 제한이 없는 PLUS 회원인지
 * @param resetsAt  횟수가 다시 채워지는 시각(한국 시간 자정). 제한이 없으면 null
 */
public record SearchUsageDto(boolean known, boolean unlimited, Integer limit, Integer used, Integer remaining,
                             LocalDateTime resetsAt) {

    public static SearchUsageDto unlimitedUse() {
        return new SearchUsageDto(true, true, null, null, null, null);
    }

    public static SearchUsageDto counted(int limit, int used, LocalDateTime resetsAt) {
        return new SearchUsageDto(true, false, limit, used, Math.max(0, limit - used), resetsAt);
    }

    public static SearchUsageDto unknown(Integer limit, LocalDateTime resetsAt) {
        return new SearchUsageDto(false, false, limit, null, null, resetsAt);
    }
}
