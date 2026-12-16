package com.salus.healthytable.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.salus.healthytable.domain.ChatRecipeCard;
import com.salus.healthytable.domain.User;
import com.salus.healthytable.domain.UserGrade;
import com.salus.healthytable.repository.ChatRecipeCardRepository;
import com.salus.healthytable.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class VoiceCookingServiceTest {
    private final UserRepository users = mock(UserRepository.class);
    private final ChatRecipeCardRepository cards = mock(ChatRecipeCardRepository.class);
    private final ChatSafetyContextService safety = mock(ChatSafetyContextService.class);
    private final VoiceService voice = mock(VoiceService.class);
    private final LlmService llm = mock(LlmService.class);
    private final Clock clock = Clock.fixed(java.time.Instant.parse("2026-12-04T00:00:00Z"), ZoneOffset.UTC);
    private final VoiceCookingService service = new VoiceCookingService(users, mock(ConsentService.class),
            safety, cards, voice, llm, new ObjectMapper(), clock);

    @BeforeEach
    void enableForTest() {
        ReflectionTestUtils.setField(service, "enabled", true);
    }

    @Test
    void expiredPlusStopsBeforeLoadingCardOrAudio() {
        entitledUntil(LocalDateTime.now(clock));
        assertThat(service.available(41L)).isFalse();
        assertThatThrownBy(() -> service.open(41L, "card"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.prepare(41L))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verifyNoInteractions(cards, voice, llm);
    }

    @Test
    void ordinaryVoiceChatTranscribesWithoutReadingARecipeOrCallingTheCookingModel() {
        entitledUntil(LocalDateTime.now(clock).plusHours(1));
        byte[] audio = {7};
        when(voice.transcribe(audio)).thenReturn(Mono.just("안녕, 오늘은 어땠어?"));
        service.requireVoiceAccess(41L);
        assertThat(service.transcribe(41L, UUID.randomUUID(), audio).block()).isEqualTo("안녕, 오늘은 어땠어?");
        verifyNoInteractions(cards, llm);
    }

    @Test
    void anotherMembersCardDoesNotOpen() {
        entitledUntil(LocalDateTime.now(clock).plusHours(1));
        assertThatThrownBy(() -> service.open(41L, "another-card"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verifyNoInteractions(voice, llm);
    }

    @Test
    void reusesFollowUpAllergyGateAndBlocksUnknownHealthContext() {
        entitledUntil(LocalDateTime.now(clock).plusHours(1));
        var card = new ChatRecipeCard();
        card.setCardJson("""
                {"title":"채소 볶음","steps":["양파를 볶아요."],"ingredients":["양파 반 개"]}
                """);
        when(cards.findByPublicIdAndUserId("card", 41L)).thenReturn(Optional.of(card));
        var unavailable = new ChatSafetyContextService.SafetyContext(
                List.of(), List.of(), List.of(), List.of(), List.of(), false);
        when(safety.build(Optional.of(41L), null)).thenReturn(unavailable);
        when(safety.blockFollowUpIfAllergyConflict(unavailable, "채소 볶음",
                List.of("양파 반 개", "양파를 볶아요.", "채소 볶음"))).thenReturn(Optional.of("건강 정보를 확인하지 못했어요."));
        assertThatThrownBy(() -> service.open(41L, "card"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verifyNoInteractions(voice, llm);
    }

    @Test
    void audioUsesStructuredActionAndReplyStaysAtCurrentStep() {
        byte[] audio = {7};
        when(voice.transcribe(audio)).thenReturn(Mono.just("잠깐, 양파 양이 얼마야?"));
        when(llm.getChatResponse(eq(LlmService.Task.VOICE_COOKING), anyString(), eq(List.of())))
                .thenReturn(Mono.just("{\"action\":\"INGREDIENT\",\"value\":0}"));
        var recipe = new VoiceCookingService.CookingRecipe("채소 볶음", List.of("양파를 썰어요.", "양파를 볶아요."),
                List.of("양파 반 개"), List.of());
        assertThat(service.respond(41L, UUID.randomUUID(), recipe, 1, audio).block())
                .isEqualTo(new VoiceCookingService.Turn("양파 반 개", 1, null, false, "잠깐, 양파 양이 얼마야?"));
        assertThat(service.apply(recipe, 0, "다음으로", "{\"action\":\"NEXT\",\"value\":null}").step()).isEqualTo(1);
        assertThat(service.apply(recipe, 0, "다음으로", "{\"action\":0,\"value\":null}").step()).isZero();
    }

    @Test
    void timerUsesRecognizedTimeAndRejectsAmbiguousAmounts() {
        var recipe = new VoiceCookingService.CookingRecipe("채소 볶음", List.of("양파를 볶아요."), List.of(), List.of());
        String incorrectModelEstimate = "{\"action\":\"TIMER\",\"value\":120}";
        assertThat(service.apply(recipe, 0, "3분 타 이먹혀줘", incorrectModelEstimate).timerSeconds()).isEqualTo(180);
        assertThat(service.apply(recipe, 0, "두 분 30초 타이머", incorrectModelEstimate).timerSeconds()).isEqualTo(150);
        assertThat(service.apply(recipe, 0, "2분30초만 맞춰 줘", incorrectModelEstimate).timerSeconds()).isEqualTo(150);
        assertThat(service.apply(recipe, 0, "타이머 2분.", incorrectModelEstimate).timerSeconds()).isEqualTo(120);
        for (String ambiguous : List.of("타이머 켜 줘", "2~3분", "2분~3분", "2분 또는 3분", "1분 반", "1.5분", "3시간",
                "한 분 판 타이머 맞춰줘", "1분 뭔가 30초 타이머", "2분 타이머 아니 3분", "2분 뒤에 타이머 켜 줘")) {
            assertThat(service.apply(recipe, 0, ambiguous, incorrectModelEstimate).timerSeconds()).as(ambiguous).isNull();
        }
    }

    @Test
    void interruptCancelsOnlyTheOwnersVoiceRequest() {
        byte[] audio = {7};
        UUID id = UUID.randomUUID();
        var cancelled = new AtomicBoolean();
        when(voice.transcribe(audio)).thenReturn(Mono.<String>never().doOnCancel(() -> cancelled.set(true)));
        var recipe = new VoiceCookingService.CookingRecipe("채소 볶음", List.of("양파를 볶아요."), List.of(), List.of());
        var turn = service.respond(41L, id, recipe, 0, audio).subscribe();
        service.cancel(42L, id);
        assertThat(cancelled).isFalse();
        service.cancel(41L, id);
        assertThat(cancelled).isTrue();
        assertThat(turn.isDisposed()).isTrue();
    }

    @Test
    void interruptCancelsCookingModelAfterTranscriptionHasReturned() {
        UUID id = UUID.randomUUID();
        var cancelled = new AtomicBoolean();
        when(llm.getChatResponse(eq(LlmService.Task.VOICE_COOKING), anyString(), eq(List.of())))
                .thenReturn(Mono.<String>never().doOnCancel(() -> cancelled.set(true)));
        var recipe = new VoiceCookingService.CookingRecipe("채소 볶음", List.of("양파를 볶아요."), List.of(), List.of());
        var turn = service.respondToTranscript(41L, id, recipe, 0, "다음 단계로 가 줘").subscribe();

        service.cancel(42L, id);
        assertThat(cancelled).isFalse();
        service.cancel(41L, id);
        assertThat(cancelled).isTrue();
        assertThat(turn.isDisposed()).isTrue();
        verifyNoInteractions(voice);
    }

    @Test
    void busyCookingModelDoesNotBlockTranscriptionAndCancellationFreesItsSlot() {
        byte[] audio = {7};
        UUID firstId = UUID.randomUUID();
        when(voice.transcribe(audio)).thenReturn(Mono.just("양파는 얼마나 넣어요?"));
        when(llm.getChatResponse(eq(LlmService.Task.VOICE_COOKING), anyString(), eq(List.of())))
                .thenReturn(Mono.never());
        var recipe = new VoiceCookingService.CookingRecipe("채소 볶음", List.of("양파를 볶아요."), List.of(), List.of());
        var first = service.respondToTranscript(41L, firstId, recipe, 0, "다시 설명해 줘").subscribe();
        var second = service.respondToTranscript(42L, UUID.randomUUID(), recipe, 0, "다시 설명해 줘").subscribe();
        try {
            assertThat(service.transcribe(43L, UUID.randomUUID(), audio).block()).isEqualTo("양파는 얼마나 넣어요?");
            assertThatThrownBy(() -> service.respondToTranscript(43L, UUID.randomUUID(), recipe, 0, "다시 설명해 줘").block())
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));

            service.cancel(41L, firstId);
            var replacement = service.respondToTranscript(43L, UUID.randomUUID(), recipe, 0, "다시 설명해 줘").subscribe();
            try {
                assertThat(first.isDisposed()).isTrue();
                assertThat(replacement.isDisposed()).isFalse();
            } finally {
                replacement.dispose();
            }
        } finally {
            first.dispose();
            second.dispose();
        }
    }

    @Test
    void rejectsUnsupportedWaveFormat() {
        var wave = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN);
        wave.putInt(0x46464952).putInt(38).putInt(0x45564157).putInt(0x20746d66)
                .putInt(16).putShort((short) 1).putShort((short) 1).putInt(16000).putInt(32000)
                .putShort((short) 2).putShort((short) 16).putInt(0x61746164).putInt(2);
        VoiceService.validateWave(wave.array());
        wave.putInt(24, 8000);
        assertThatThrownBy(() -> VoiceService.validateWave(wave.array())).isInstanceOf(ResponseStatusException.class);
    }

    private void entitledUntil(LocalDateTime expiresAt) {
        var user = new User();
        user.setGrade(UserGrade.PLUS);
        user.setPlusExpiresAt(expiresAt);
        when(users.findById(41L)).thenReturn(Optional.of(user));
    }
}
