package com.salus.healthytable.controller;

import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.ChatRateLimitService;
import com.salus.healthytable.service.VoiceCookingService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class VoiceCookingControllerTest {
    private final AuthenticatedUserProvider auth = mock(AuthenticatedUserProvider.class);
    private final VoiceCookingService cooking = mock(VoiceCookingService.class);
    private final ChatRateLimitService rateLimit = mock(ChatRateLimitService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new VoiceCookingController(auth, cooking, rateLimit)).build();
    private final UUID requestId = UUID.randomUUID();

    @Test
    void usesAuthenticatedMembersRecipeAndTranscriptForJsonTurn() throws Exception {
        String text = "양파는 얼마나 넣어요?";
        var recipe = new VoiceCookingService.CookingRecipe("채소 볶음", List.of("양파를 볶아요."), List.of("양파 반 개"), List.of());
        when(auth.requireUserId()).thenReturn(41L);
        when(cooking.open(41L, "card")).thenReturn(recipe);
        when(cooking.respondToTranscript(41L, requestId, recipe, 0, text))
                .thenReturn(Mono.just(new VoiceCookingService.Turn("양파 반 개", 0, null, false, text)));

        mvc.perform(post("/api/voice-cooking/recipes/card/turn").param("step", "0").param("requestId", requestId.toString())
                .contentType(MediaType.APPLICATION_JSON).content("{\"transcript\":\"" + text + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.speech").value("양파 반 개"));

        verify(rateLimit).checkAllowed(eq(Optional.of(41L)), any());
    }

    @Test
    void rejectsMissingEntitlementBeforeReplyInference() throws Exception {
        when(auth.requireUserId()).thenReturn(41L);
        when(cooking.open(41L, "card")).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));

        mvc.perform(post("/api/voice-cooking/recipes/card/turn").param("step", "0").param("requestId", requestId.toString())
                .contentType(MediaType.APPLICATION_JSON).content("{\"transcript\":\"다음 단계\"}"))
                .andExpect(status().isForbidden());

        verify(cooking).open(41L, "card");
        verifyNoMoreInteractions(cooking);
    }

    @Test
    void rejectsOversizedTranscriptBeforeCooking() throws Exception {
        String oversized = "가".repeat(VoiceCookingService.MAX_TRANSCRIPT_LENGTH + 1);

        mvc.perform(post("/api/voice-cooking/recipes/card/turn").param("step", "0").param("requestId", requestId.toString())
                .contentType(MediaType.APPLICATION_JSON).content("{\"transcript\":\"" + oversized + "\"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(cooking);
    }
}
