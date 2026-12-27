package com.salus.healthytable.controller;

import com.salus.healthytable.dto.SearchUsageDto;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.ChatRateLimitService;
import com.salus.healthytable.service.recipeagent.NewDishSearchQuota;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 채팅 이용량 조회 API입니다. 조회만 하며 횟수를 차감하지 않습니다.
 */
@RestController
@RequiredArgsConstructor
public class ChatUsageController {

    private final AuthenticatedUserProvider authenticatedUserProvider;
    private final ChatRateLimitService chatRateLimitService;
    private final NewDishSearchQuota newDishSearchQuota;

    @Value("${recipe.agent.web-source-enabled:false}")
    private boolean webSourceEnabled;

    /** 오늘의 새 요리 찾기 이용량입니다. 채팅과 같은 기준(회원 ID, 게스트 저장소 ID)으로 셉니다. 웹 검색을 쓰지 않는 서버면 204입니다. */
    @GetMapping("/api/chat/usage")
    public ResponseEntity<SearchUsageDto> usage(HttpServletRequest request) {
        if (!webSourceEnabled) {
            return ResponseEntity.noContent().build();
        }
        String subject = chatRateLimitService.resolveSearchQuotaSubject(
                authenticatedUserProvider.getCurrentUserId(), request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(newDishSearchQuota.usage(subject));
    }
}
