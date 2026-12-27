package com.salus.healthytable.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;

@Service
@RequiredArgsConstructor
public class VoiceService {
    public static final int MAX_WAV_BYTES = 44 + 16000 * 2 * 10;
    private static final String KOREAN_COOKING_PROMPT =
            "한국어로 식사와 요리에 대해 자연스럽게 이야기합니다. 재료와 양, 조리 방법, 온도, 시간에 대해 질문합니다. "
                    + "두부, 양파, 대파, 고춧가루, 간장, 육수, 밀리리터, 인분, 큰술, 작은술.";

    private final WebClient webClient;

    @Value("${salus.voice-cooking.whisper-url:http://127.0.0.1:8178/inference}")
    private String whisperUrl;

    public Mono<String> transcribe(byte[] audio) {
        validateWave(audio);
        var form = new MultipartBodyBuilder();
        form.part("file", new ByteArrayResource(audio)).filename("utterance.wav")
                .contentType(MediaType.parseMediaType("audio/wav"));
        form.part("language", "ko");
        form.part("prompt", KOREAN_COOKING_PROMPT);
        form.part("response_format", "json");
        return webClient.post().uri(whisperUrl)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .bodyValue(form.build())
                .retrieve().bodyToMono(Transcription.class)
                .timeout(Duration.ofSeconds(12))
                .map(result -> result.text() == null ? "" : result.text().strip())
                .onErrorMap(error -> new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE, "음성 인식에 연결하지 못했어요. 잠시 후 다시 말씀해 주세요."));
    }

    // Accept the fixed mono PCM format produced by the Salus recorder, without external format conversion.
    static void validateWave(byte[] audio) {
        if (audio.length <= 44 || audio.length > MAX_WAV_BYTES || (audio.length & 1) != 0) {
            throw invalidAudio();
        }
        var header = ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN);
        if (header.getInt(0) != 0x46464952 || header.getInt(4) != audio.length - 8
                || header.getInt(8) != 0x45564157 || header.getInt(12) != 0x20746d66
                || header.getInt(16) != 16 || header.getShort(20) != 1 || header.getShort(22) != 1
                || header.getInt(24) != 16000 || header.getInt(28) != 32000
                || header.getShort(32) != 2 || header.getShort(34) != 16
                || header.getInt(36) != 0x61746164 || header.getInt(40) != audio.length - 44) {
            throw invalidAudio();
        }
    }

    private static ResponseStatusException invalidAudio() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "음성 형식을 확인하지 못했어요.");
    }

    private record Transcription(String text) {}
}
