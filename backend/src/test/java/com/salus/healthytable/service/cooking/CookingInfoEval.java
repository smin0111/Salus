package com.salus.healthytable.service.cooking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.salus.healthytable.service.ingredient.OllamaEmbeddingClient;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 요리 상식 답변 평가(실제 서비스 경로, 실제 bge-m3·qwen3:8b). 클래스 이름에 Test가 없어 일반 mvn test에서는 돌지 않습니다.
 *
 * 실행: cd backend && mvn -Dtest=CookingInfoEval -Dsurefire.failIfNoSpecifiedTests=false test
 * 세트: -Deval.set=evalset(기본, 93문항) 또는 routing_set(40문항, 기대 동작 answer/hold/chat)
 * 이 도구는 이 기능만 잽니다. 다른 채팅 경로가 먼저 답하는 것까지 보려면 CookingChatEval을 씁니다.
 * 결과: target/cooking-<세트>.json. 문항마다 outcome(answer/hold/unavailable/chat)과 답을 적고, 맞는지는 사람이 읽고 판정합니다.
 */
class CookingInfoEval {

    @Test
    void run() throws Exception {
        String set = System.getProperty("eval.set", "evalset");
        ObjectMapper mapper = new ObjectMapper();
        CookingFactCorpus corpus;
        try (InputStream in = new ClassPathResource(CookingInfoService.CORPUS_RESOURCE).getInputStream()) {
            corpus = CookingFactCorpus.load(in, mapper);
        }
        String url = System.getProperty("ollama.url", "http://localhost:11434/api/chat");
        WebClient client = WebClient.builder()
                .codecs(config -> config.defaultCodecs().maxInMemorySize(10 * 1024 * 1024)).build();
        OllamaCookingFactSelector model = new OllamaCookingFactSelector(client, mapper, url, "qwen3:8b", 4096, 60);
        CookingInfoService service = new CookingInfoService(true, corpus,
                new OllamaEmbeddingClient(client, url, "", "bge-m3"), model, model, model);
        if (!Boolean.getBoolean("eval.noEmbedding")) {
            service.warmUp();
        }
        ArrayNode rows = mapper.createArrayNode();
        for (JsonNode item : mapper.readTree(Path.of("tools/cooking/" + set + ".json").toFile())) {
            String question = item.path("question").asText();
            long started = System.currentTimeMillis();
            Optional<CookingInfoService.Answer> answer = service.illnessHelp(question)
                    .or(() -> service.answer(question));
            String reply = answer.map(CookingInfoService.Answer::reply).orElse(null);
            String outcome = reply == null ? "chat" : reply.equals(CookingInfoService.NO_EVIDENCE_REPLY) ? "hold"
                    : reply.equals(CookingInfoService.UNAVAILABLE_REPLY) ? "unavailable" : "answer";
            ObjectNode row = rows.addObject();
            row.set("item", item);
            row.put("outcome", outcome);
            row.put("millis", System.currentTimeMillis() - started);
            row.put("reply", reply);
        }
        Files.createDirectories(Path.of("target"));
        mapper.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/cooking-" + set + ".json").toFile(), rows);
    }
}
