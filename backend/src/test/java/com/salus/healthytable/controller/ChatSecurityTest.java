package com.salus.healthytable.controller;

import com.salus.healthytable.config.CoopHeaderFilter;
import com.salus.healthytable.config.SecurityConfig;
import com.salus.healthytable.dto.ChatDto;
import com.salus.healthytable.repository.ChatMessageRepository;
import com.salus.healthytable.repository.ChatSessionRepository;
import com.salus.healthytable.repository.UserRepository;
import com.salus.healthytable.security.ApiSecurityErrorHandler;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.security.IpWhitelistFilter;
import com.salus.healthytable.security.JwtAuthenticationFilter;
import com.salus.healthytable.security.JwtTokenProvider;
import com.salus.healthytable.service.ActivityLogService;
import com.salus.healthytable.service.ChatRateLimitService;
import com.salus.healthytable.service.ChatRecipeCardService;
import com.salus.healthytable.service.ChatService;
import com.salus.healthytable.service.InterruptedRequestMerger;
import com.salus.healthytable.service.RecipeWorkSessionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import reactor.core.publisher.Mono;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 채팅 API 보안 규칙 테스트입니다(실제 SecurityConfig 적용, 서비스는 Mock).
 */
@WebMvcTest(ChatController.class)
@Import({
        SecurityConfig.class,
        JwtAuthenticationFilter.class,
        CoopHeaderFilter.class,
        IpWhitelistFilter.class,
        ApiSecurityErrorHandler.class
})
@TestPropertySource(properties = {
        "app.cors.allowed-origins=http://localhost:3000",
        "app.admin.ip-whitelist.enabled=false"
})
class ChatSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    // 동의 확인은 이 테스트의 관심사(인증 규칙)가 아니라 가짜로 둡니다(아무것도 하지 않음 = 동의함).
    @MockBean
    private com.salus.healthytable.service.ConsentService consentService;

    @MockBean
    private AuthenticatedUserProvider authenticatedUserProvider;

    @MockBean
    private ChatSessionRepository chatSessionRepository;

    @MockBean
    private ChatMessageRepository chatMessageRepository;

    @MockBean
    private RecipeWorkSessionService recipeWorkSessionService;

    @MockBean
    private ChatService chatService;

    @MockBean
    private ActivityLogService activityLogService;

    @MockBean
    private ChatRateLimitService chatRateLimitService;

    @MockBean
    private InterruptedRequestMerger interruptedRequestMerger;

    @MockBean
    private ChatRecipeCardService chatRecipeCardService;

    @MockBean
    private JwtTokenProvider jwtTokenProvider;

    @MockBean
    private UserRepository userRepository;

    // 게스트도 채팅 메시지는 보낼 수 있어야 합니다(비동기 응답).
    @Test
    void guestCanSendChatMessage() throws Exception {
        when(authenticatedUserProvider.getCurrentUserId()).thenReturn(Optional.empty());
        String guestId = "0123456789abcdef0123456789abcdef";
        String quotaSubject = "guest-client:" + guestId;
        when(chatRateLimitService.resolveSearchQuotaSubject(eq(Optional.empty()), any()))
                .thenReturn(quotaSubject);
        when(chatService.processChat(eq(Optional.empty()), any(ChatDto.Request.class)))
                .thenAnswer(invocation -> {
                    ChatDto.Request request = invocation.getArgument(1);
                    org.assertj.core.api.Assertions.assertThat(request.getQuotaSubject()).isEqualTo(quotaSubject);
                    return Mono.just(new ChatDto.Response("안녕하세요."));
                });

        MvcResult result = mockMvc.perform(post("/api/chat/message")
                        .header("X-Salus-Guest-Id", guestId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"아침 메뉴 추천해줘\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reply").value("안녕하세요."));
    }

    // 게스트 채팅도 진행 단계를 볼 수 있어야 합니다. 같은 요청 ID로 보낸 메시지의 단계와 경과 시간이 나옵니다.
    @Test
    void guestCanReadChatProgressForTheirRequestId() throws Exception {
        when(authenticatedUserProvider.getCurrentUserId()).thenReturn(Optional.empty());
        when(chatService.processChat(eq(Optional.empty()), any(ChatDto.Request.class)))
                .thenReturn(Mono.never());

        mockMvc.perform(post("/api/chat/message")
                        .header("X-Request-Id", "progress-test-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"두쫀쿠 레시피 알려줘\"}"))
                .andExpect(request().asyncStarted());

        mockMvc.perform(get("/api/chat/progress/progress-test-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stage").value("답변을 준비하고 있어요"))
                .andExpect(jsonPath("$.done").value(false));
        mockMvc.perform(get("/api/chat/progress/unknown-id"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.done").value(false))
                .andExpect(jsonPath("$.stage").doesNotExist());
    }

    // 게스트도 답을 기다리다 멈출 수 있어야 합니다. 멈추면 처리가 끊기고 "멈췄어요" 응답으로 끝납니다.
    @Test
    void guestCanCancelRunningChatRequest() throws Exception {
        when(authenticatedUserProvider.getCurrentUserId()).thenReturn(Optional.empty());
        when(chatService.processChat(eq(Optional.empty()), any(ChatDto.Request.class)))
                .thenReturn(Mono.never());

        MvcResult result = mockMvc.perform(post("/api/chat/message")
                        .header("X-Request-Id", "cancel-test-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"두쫀쿠 레시피 알려줘\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(post("/api/chat/cancel/cancel-test-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cancelled").value(true));
        mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reply").value("답변을 멈췄어요."));
        mockMvc.perform(post("/api/chat/cancel/cancel-test-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cancelled").value(false));
    }

    // 게스트는 채팅방 목록을 볼 수 없고 401 JSON 오류를 받아야 합니다.
    @Test
    void guestCannotReadChatSessions() throws Exception {
        mockMvc.perform(get("/api/chat/sessions"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").value("로그인이 필요합니다."))
                .andExpect(jsonPath("$.path").value("/api/chat/sessions"));

        verifyNoInteractions(chatSessionRepository);
    }

    // 게스트는 음성 파일 업로드(STT)를 할 수 없어야 합니다.
    @Test
    void guestCannotUploadSpeechAudio() throws Exception {
        MockMultipartFile audio = new MockMultipartFile(
                "audio",
                "voice.m4a",
                "audio/mp4",
                new byte[] {1, 2, 3});

        mockMvc.perform(multipart("/api/chat/stt").file(audio))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").value("로그인이 필요합니다."))
                .andExpect(jsonPath("$.path").value("/api/chat/stt"));

        verifyNoInteractions(authenticatedUserProvider);
    }
}
