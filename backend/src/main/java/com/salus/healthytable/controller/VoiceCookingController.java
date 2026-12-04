package com.salus.healthytable.controller;

import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.ChatRateLimitService;
import com.salus.healthytable.service.VoiceCookingService;
import com.salus.healthytable.service.VoiceService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/voice-cooking")
@RequiredArgsConstructor
public class VoiceCookingController {
    private final AuthenticatedUserProvider auth;
    private final VoiceCookingService cooking;
    private final ChatRateLimitService rateLimit;

    @GetMapping("/status")
    public Map<String, Boolean> status() {
        return Map.of("available", cooking.available(auth.requireUserId()));
    }

    @GetMapping("/recipes/{cardId}")
    public VoiceCookingService.CookingRecipe open(@PathVariable String cardId) {
        return cooking.open(auth.requireUserId(), cardId);
    }

    @PostMapping(value = "/recipes/{cardId}/turn", consumes = "audio/wav")
    public VoiceCookingService.Turn turn(@PathVariable String cardId, @RequestParam int step,
            @RequestParam UUID requestId, HttpServletRequest request) throws IOException {
        Long userId = auth.requireUserId();
        var recipe = cooking.open(userId, cardId);
        // Keep this authenticated MVC response on its request dispatch. Inference is bounded and cancelable.
        return cooking.respond(userId, requestId, recipe, step, readAudio(userId, request)).block();
    }

    @PostMapping(value = "/transcriptions", consumes = "audio/wav")
    public Map<String, String> transcribe(@RequestParam UUID requestId, HttpServletRequest request) throws IOException {
        Long userId = auth.requireUserId();
        cooking.requireVoiceAccess(userId);
        String text = cooking.transcribe(userId, requestId, readAudio(userId, request)).blockOptional().orElse("");
        return Map.of("text", text);
    }

    private byte[] readAudio(Long userId, HttpServletRequest request) throws IOException {
        rateLimit.checkAllowed(Optional.of(userId), request);
        byte[] audio = request.getInputStream().readNBytes(VoiceService.MAX_WAV_BYTES + 1);
        if (audio.length > VoiceService.MAX_WAV_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "짧게 나누어 말씀해 주세요.");
        }
        return audio;
    }

    @DeleteMapping("/turns/{requestId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@PathVariable UUID requestId) {
        cooking.cancel(auth.requireUserId(), requestId);
    }
}
