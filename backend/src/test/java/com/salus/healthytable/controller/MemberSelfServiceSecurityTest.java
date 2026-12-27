package com.salus.healthytable.controller;

import com.salus.healthytable.config.CoopHeaderFilter;
import com.salus.healthytable.config.SecurityConfig;
import com.salus.healthytable.dto.CookingMemoryDto;
import com.salus.healthytable.dto.PaymentDto;
import com.salus.healthytable.dto.SearchUsageDto;
import com.salus.healthytable.repository.UserRepository;
import com.salus.healthytable.security.ApiSecurityErrorHandler;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.security.IpWhitelistFilter;
import com.salus.healthytable.security.JwtAuthenticationFilter;
import com.salus.healthytable.security.JwtTokenProvider;
import com.salus.healthytable.service.ChatRateLimitService;
import com.salus.healthytable.service.CookingMemoryService;
import com.salus.healthytable.service.PaymentService;
import com.salus.healthytable.service.recipeagent.NewDishSearchQuota;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 본인 조회 API(조리 기억·결제 내역·새 요리 찾기 횟수)의 접근 규칙 테스트입니다(실제 SecurityConfig 적용).
 */
@WebMvcTest({CookingMemoryController.class, PaymentController.class, ChatUsageController.class})
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, CoopHeaderFilter.class, IpWhitelistFilter.class,
        ApiSecurityErrorHandler.class})
@TestPropertySource(properties = {
        "app.cors.allowed-origins=http://localhost:3000",
        "app.admin.ip-whitelist.enabled=false",
        "recipe.agent.web-source-enabled=true"
})
class MemberSelfServiceSecurityTest {

    @Autowired private MockMvc mockMvc;
    @MockBean private AuthenticatedUserProvider authenticatedUserProvider;
    @MockBean private CookingMemoryService cookingMemoryService;
    @MockBean private PaymentService paymentService;
    @MockBean private ChatRateLimitService chatRateLimitService;
    @MockBean private NewDishSearchQuota newDishSearchQuota;
    @MockBean private JwtTokenProvider jwtTokenProvider;
    @MockBean private UserRepository userRepository;

    @Test
    void personalRecordsNeedLogin() throws Exception {
        mockMvc.perform(get("/api/users/me/cooking-memories")).andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/users/me/cooking-memories/1")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/payments/orders")).andExpect(status().isUnauthorized());
        verifyNoInteractions(cookingMemoryService, paymentService);
    }

    @Test
    void recordsAreReadAndDeletedAsTheSignedInMember() throws Exception {
        when(authenticatedUserProvider.requireUserId()).thenReturn(7L);
        when(cookingMemoryService.list(7L, 30L)).thenReturn(new CookingMemoryDto.Page(List.of(), null));
        when(paymentService.history(7L)).thenReturn(new PaymentDto.History(List.of(), false));

        mockMvc.perform(get("/api/users/me/cooking-memories?before=30").with(user("7")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isArray());
        mockMvc.perform(get("/api/payments/orders").with(user("7")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.truncated").value(false));
        mockMvc.perform(delete("/api/users/me/cooking-memories/3").with(user("7"))).andExpect(status().isNoContent());
        verify(cookingMemoryService).delete(7L, 3L);

        doThrow(new ResponseStatusException(HttpStatus.NOT_FOUND)).when(cookingMemoryService).delete(7L, 9L);
        mockMvc.perform(delete("/api/users/me/cooking-memories/9").with(user("7"))).andExpect(status().isNotFound());
    }

    @Test
    void guestsSeeOnlyTheirOwnRemainingSearches() throws Exception {
        when(authenticatedUserProvider.getCurrentUserId()).thenReturn(Optional.empty());
        when(chatRateLimitService.resolveSearchQuotaSubject(eq(Optional.empty()), any())).thenReturn("guest-client:a");
        when(newDishSearchQuota.usage("guest-client:a"))
                .thenReturn(SearchUsageDto.counted(3, 1, LocalDateTime.of(2026, 12, 28, 0, 0)));

        mockMvc.perform(get("/api/chat/usage"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.remaining").value(2))
                .andExpect(jsonPath("$.resetsAt").value("2026-12-28T00:00:00"));
    }

    // 잘못된 요청 방식·본문 형식은 서버 오류(500)가 아니라 405·415로 답해야 합니다.
    @Test
    void wrongMethodAndMediaTypeAreClientErrors() throws Exception {
        mockMvc.perform(get("/api/payments/verify").with(user("7")))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "POST"))
                .andExpect(jsonPath("$.error").value("METHOD_NOT_ALLOWED"));
        mockMvc.perform(post("/api/payments/verify").with(user("7")).contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType());
    }
}
