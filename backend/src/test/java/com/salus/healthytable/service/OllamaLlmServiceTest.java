package com.salus.healthytable.service;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.reactive.MockClientHttpRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link OllamaLlmService} 테스트입니다. 가짜 ExchangeFunction으로 HTTP 호출 주소와 대체 경로를 확인합니다.
 */
class OllamaLlmServiceTest {

    @Test
    void readsNdjsonContentBeforeCompletionWithoutExposingThinking() {
        Sinks.Many<DataBuffer> body = Sinks.many().unicast().onBackpressureBuffer();
        var service = serviceWithExchange(request -> {
            assertThat(request.headers().getAccept()).contains(MediaType.APPLICATION_NDJSON);
            var outbound = new MockClientHttpRequest(request.method(), request.url());
            return request.writeTo(outbound, ExchangeStrategies.withDefaults())
                    .then(Mono.defer(outbound::getBodyAsString))
                    .map(json -> {
                        assertThat(json).contains("\"stream\":true");
                        return ClientResponse.create(HttpStatus.OK)
                                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_NDJSON_VALUE)
                                .body(body.asFlux())
                                .build();
                    });
        });
        List<String> previews = new ArrayList<>();
        var reply = service.streamConversation("안녕", List.of(), previews::add).toFuture();

        assertThat(body.tryEmitNext(DefaultDataBufferFactory.sharedInstance.wrap(
                "{\"message\":{\"thinking\":\"private\",\"content\":\"안녕하세요.\"},\"done\":false}\n"
                        .getBytes(StandardCharsets.UTF_8)))).isEqualTo(Sinks.EmitResult.OK);
        assertThat(previews).containsExactly("안녕하세요.");
        assertThat(reply).isNotDone();

        assertThat(body.tryEmitNext(DefaultDataBufferFactory.sharedInstance.wrap(
                "{\"message\":{\"content\":\" 반가워요.\"},\"done\":true}\n".getBytes(StandardCharsets.UTF_8))))
                .isEqualTo(Sinks.EmitResult.OK);
        assertThat(reply.join()).isEqualTo("안녕하세요. 반가워요.");
        assertThat(previews).containsExactly("안녕하세요.", "안녕하세요. 반가워요.");
    }

    @Test
    void concurrentVoicePreparationSharesARequestWithNoConversationData() {
        List<MockClientHttpRequest> requests = new ArrayList<>();
        Sinks.One<ClientResponse> pending = Sinks.one();
        var service = serviceWithExchange(request -> {
            var outbound = new MockClientHttpRequest(request.method(), request.url());
            requests.add(outbound);
            return request.writeTo(outbound, ExchangeStrategies.withDefaults()).then(pending.asMono());
        });

        service.prepareVoiceModel().subscribe();
        service.prepareVoiceModel().subscribe();
        assertThat(requests).hasSize(1);
        assertThat(requests.get(0).getBodyAsString().block()).contains("\"model\":\"test-model\"")
                .doesNotContain("messages", "prompt");
        pending.tryEmitValue(ClientResponse.create(HttpStatus.OK).build());
        service.prepareVoiceModel().block();
        assertThat(requests).hasSize(1);
    }

    @Test
    void aFailedVoicePreparationDoesNotPreventTheNextChatRequest() {
        AtomicInteger calls = new AtomicInteger();
        var service = serviceWithExchange(request -> calls.incrementAndGet() == 1
                ? Mono.error(new IllegalStateException("preparation unavailable"))
                : Mono.just(okResponse("대화 응답")));

        assertThatCode(() -> service.prepareVoiceModel().block()).doesNotThrowAnyException();
        assertThat(service.getChatResponse("안녕", null).block()).isEqualTo("대화 응답");
    }

    // 설정된 1차 Ollama 주소로 요청해야 합니다.
    @Test
    void getChatResponseUsesConfiguredPrimaryUrl() {
        List<URI> requestedUrls = new ArrayList<>();
        OllamaLlmService service = serviceWithExchange(request -> {
            requestedUrls.add(request.url());
            return Mono.just(okResponse("정상 응답"));
        });

        String response = service.getChatResponse("아침 추천", null).block();

        assertThat(response).isEqualTo("정상 응답");
        assertThat(requestedUrls).containsExactly(URI.create("http://primary.example/api/chat"));
    }

    // 일반 대화 지시문에는 상세 레시피 형식이 없어야 합니다. 일반 대화에서 나온 레시피는 안내 문구로 바뀌어
    // 사용자가 답 대신 안내만 받기 때문입니다. 레시피 형식은 레시피 추천 지시문에만 둡니다.
    @Test
    void conversationInstructionHasNoRecipeFormatButAsksToAdmitUncertainty() {
        String conversation = OllamaLlmService.systemInstructionFor(LlmService.Task.CONVERSATION);

        assertThat(conversation).doesNotContain("[재료]").doesNotContain("[조리 순서]").contains("확실하지 않아요");
        assertThat(OllamaLlmService.systemInstructionFor(LlmService.Task.RECIPE_SUGGESTION))
                .contains("[재료]").contains("[조리 순서]");
        assertThat(OllamaLlmService.systemInstructionFor(LlmService.Task.MEAL_LOG_SUMMARY))
                .doesNotContain("[재료]");
        for (LlmService.Task task : LlmService.Task.values()) {
            assertThat(OllamaLlmService.systemInstructionFor(task)).as(task.name()).isNotBlank();
        }
    }

    // 1차 주소가 실패하면 설정된 2차 주소로 다시 요청해야 합니다.
    @Test
    void getChatResponseFallsBackToConfiguredSecondaryUrl() {
        AtomicInteger calls = new AtomicInteger();
        List<URI> requestedUrls = new ArrayList<>();
        OllamaLlmService service = serviceWithExchange(request -> {
            requestedUrls.add(request.url());
            if (calls.incrementAndGet() == 1) {
                return Mono.error(new RuntimeException("primary down"));
            }
            return Mono.just(okResponse("대체 응답"));
        });

        String response = service.getChatResponse("아침 추천", null).block();

        assertThat(response).isEqualTo("대체 응답");
        assertThat(requestedUrls).containsExactly(
                URI.create("http://primary.example/api/chat"),
                URI.create("http://secondary.example/api/chat"));
    }

    @Test
    void continuityPreservesVerbatimEvidence() {
        String evidence = "깻잎  2장 🍲";
        var service = serviceWithExchange(request -> Mono.just(okResponse(evidence)));

        assertThat(service.getChatResponse(LlmService.Task.RECIPE_CONTINUITY, "조리 기록", null).block())
                .isEqualTo(evidence);
    }

    // 실제 네트워크 대신 주어진 가짜 응답 함수를 쓰는 WebClient로 서비스를 만듭니다.
    private OllamaLlmService serviceWithExchange(ExchangeFunction exchangeFunction) {
        WebClient webClient = WebClient.builder()
                .exchangeFunction(exchangeFunction)
                .build();
        OllamaLlmService service = new OllamaLlmService(webClient);
        ReflectionTestUtils.setField(service, "ollamaModel", "test-model");
        ReflectionTestUtils.setField(service, "ollamaTimeoutSeconds", 5L);
        ReflectionTestUtils.setField(service, "primaryUrl", "http://primary.example/api/chat");
        ReflectionTestUtils.setField(service, "secondaryUrl", "http://secondary.example/api/chat");
        return service;
    }

    // Ollama 형식의 정상 JSON 응답을 만듭니다.
    private ClientResponse okResponse(String content) {
        return ClientResponse.create(HttpStatus.OK)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .body("""
                        {
                          "message": {
                            "role": "assistant",
                            "content": "%s"
                          },
                          "done": true
                        }
                        """.formatted(content))
                .build();
    }
}
