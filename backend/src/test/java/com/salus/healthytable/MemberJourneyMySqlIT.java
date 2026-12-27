package com.salus.healthytable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * 회원 한 명의 이용 흐름을 실제 보안 설정·API·MySQL로 처음부터 끝까지 이어서 확인합니다(점검표 U12의 서버 쪽).
 * 가입 → 동의 → 건강 정보 → 레시피 저장·수정 → 식사 기록 → 공유 → 다른 회원의 신고 → 끊긴 결제 복구 → 탈퇴.
 *
 * <p>기능별 시험이 다루지 않는 것: 앞 단계의 결과(토큰·ID)를 다음 단계가 그대로 쓸 수 있는지, 탈퇴가 그동안 쌓인 모든 기록과
 * 함께 되는지. 메일은 시험용 우편함으로, 결제사 조회는 모의 응답으로 받고 Redis·AI에는 연결하지 않습니다.
 */
@SpringBootTest(properties = {
        "jwt.secret=member-journey-integration-test-only-0123456789abcdef",
        "spring.mail.host=mail.example.test",
        "app.mail.from=test@example.test",
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=1",
        "feed.enabled=true",
        "payment.enabled=true",
        "payment.portone.store-id=store-test",
        "payment.portone.channel-key=test-channel",
        "payment.portone.channel-type=TEST",
        "payment.monthly.enabled=false",
        "portone.api.secret=test-api-only",
        "portone.webhook.secret=whsec_c2FsdXMtaW50ZWdyYXRpb24tdGVzdA=="
})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "SALUS_IT_MYSQL_URL", matches = "jdbc:mysql:.+")
class MemberJourneyMySqlIT {

    // 실행마다 다른 이메일·닉네임·요리 이름을 써서 DB에 남아 있던 자료와 섞이지 않게 합니다.
    private static final String RUN = UUID.randomUUID().toString().replace("-", "");
    private static final String TAG = RUN.substring(0, 6);
    private static final String DISH = "김치볶음밥 " + RUN.substring(0, 12);
    private static final String AUTHOR = "journey-author-" + RUN + "@example.test";
    private static final String READER = "journey-reader-" + RUN + "@example.test";
    private static final String PASSWORD = "journey-pass-123";
    private static final LinkedBlockingQueue<MimeMessage> INBOX = new LinkedBlockingQueue<>();

    @TestConfiguration(proxyBeanMethods = false)
    static class TestMail {
        @Bean
        JavaMailSender testMailSender() {
            return new JavaMailSenderImpl() {
                @Override
                public void send(MimeMessage message) {
                    INBOX.add(message);
                }
            };
        }
    }

    @DynamicPropertySource
    static void mysql(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("SALUS_IT_MYSQL_URL")
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul&characterEncoding=UTF-8");
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("SALUS_IT_MYSQL_USER", "root"));
        registry.add("spring.datasource.password", () -> System.getenv("SALUS_IT_MYSQL_PASSWORD"));
    }

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private RestTemplate restTemplate;
    // 이번 시험에서 가입에 성공한 회원만 정리합니다.
    private final List<Long> joined = new java.util.ArrayList<>();

    @AfterEach
    void cleanUp() {
        INBOX.clear();
        for (Long id : joined) {
            jdbc.update("DELETE FROM feed_reports WHERE reporter_id = ? OR target_id IN (SELECT id FROM feed_posts WHERE user_id = ?)", id, id);
            jdbc.update("DELETE FROM payments WHERE merchant_uid IN (SELECT merchant_uid FROM payment_orders WHERE user_id = ?)", id);
            jdbc.update("DELETE FROM payment_orders WHERE user_id = ?", id);
            jdbc.update("DELETE FROM users WHERE id = ?", id);
        }
        jdbc.update("DELETE FROM email_verifications WHERE email IN (?, ?)", AUTHOR, READER);
    }

    @Test
    void memberCanGoFromSignupToWithdrawal() throws Exception {
        // 1) 가입. 받은 토큰으로 내 정보를 볼 수 있고, 토큰이 없으면 볼 수 없습니다.
        String author = signUp(AUTHOR);
        Long authorId = call(HttpMethod.GET, "/api/users/me", author, null, 200).path("id").asLong();
        assertThat(authorId).isPositive();
        assertThat(status(HttpMethod.GET, "/api/users/me", null, null)).isEqualTo(401);

        // 2) 필수 동의 전에는 건강 정보를 저장할 수 없고, 동의하면 저장됩니다.
        Map<String, Object> profile = Map.of("allergies", List.of("땅콩"), "chronicConditions", List.of(),
                "dietaryRestrictions", List.of(), "medications", List.of(), "goals", List.of());
        assertThat(status(HttpMethod.PUT, "/api/users/me/health-profile", author, profile)).isEqualTo(403);
        agree(author);
        call(HttpMethod.PUT, "/api/users/me/health-profile", author, profile, 200);
        assertThat(call(HttpMethod.GET, "/api/users/me/health-profile", author, null, 200).path("allergies").get(0).asText())
                .isEqualTo("땅콩");

        // 3) 레시피를 저장하고 고칩니다. 내 알레르기(땅콩)가 저장한 레시피 확인에 반영됩니다.
        JsonNode recipe = call(HttpMethod.POST, "/api/my-recipes", author, recipe("땅콩 볶음밥", null), 200, 201);
        long recipeId = recipe.path("id").asLong();
        JsonNode edited = call(HttpMethod.PATCH, "/api/my-recipes/" + recipeId, author,
                recipe("땅콩 " + DISH, recipe.path("version").asInt()), 200);
        assertThat(edited.path("current").path("title").asText()).isEqualTo("땅콩 " + DISH);
        assertThat(status(HttpMethod.PATCH, "/api/my-recipes/" + recipeId, author,
                recipe("늦은 수정", recipe.path("version").asInt()))).isEqualTo(409);

        // 4) 식사를 기록합니다.
        String today = LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).toString();
        call(HttpMethod.POST, "/api/meallogs", author,
                Map.of("recordDate", today, "lunch", "땅콩 " + DISH, "lunchCalories", 520), 200);
        assertThat(call(HttpMethod.GET, "/api/meallogs", author, null, 200).toString()).contains("땅콩 " + DISH);

        // 5) 닉네임을 정하고 공유하면 다른 회원이 검색해서 보고, 그 회원의 알레르기 기준으로 표시됩니다. 신고도 접수됩니다.
        call(HttpMethod.PUT, "/api/users/me/nickname", author, Map.of("nickname", "작성" + TAG), 200);
        long postId = call(HttpMethod.POST, "/api/feed/posts", author, Map.of("userRecipeId", recipeId,
                "clientRequestId", UUID.randomUUID().toString()), 200, 201).path("postId").asLong();
        String reader = signUp(READER);
        agree(reader);
        call(HttpMethod.PUT, "/api/users/me/health-profile", reader, profile, 200);
        call(HttpMethod.PUT, "/api/users/me/nickname", reader, Map.of("nickname", "독자" + TAG), 200);
        JsonNode found = call(HttpMethod.GET, "/api/feed/posts/search?q=" + DISH, reader, null, 200);
        assertThat(found.path("items")).hasSize(1);
        assertThat(found.path("items").get(0).path("id").asLong()).isEqualTo(postId);
        JsonNode seen = call(HttpMethod.GET, "/api/feed/posts/" + postId, reader, null, 200);
        assertThat(seen.path("allergen").path("state").asText()).isEqualTo("CONTAINS");
        assertThat(seen.toString()).doesNotContain(AUTHOR);
        call(HttpMethod.POST, "/api/feed/reports", reader,
                Map.of("targetType", "FEED_POST", "targetId", postId, "reason", "SPAM"), 200, 201);
        // 남의 레시피 원본과 공유본은 고치거나 지울 수 없습니다.
        assertThat(status(HttpMethod.GET, "/api/my-recipes/" + recipeId, reader, null)).isEqualTo(404);
        assertThat(status(HttpMethod.DELETE, "/api/feed/posts/" + postId, reader, null)).isIn(403, 404);

        // 6) 결제 도중 앱이 꺼져 확인 요청이 빠졌어도, 다시 들어와 확인하면 같은 주문이 한 번만 반영됩니다.
        JsonNode product = call(HttpMethod.GET, "/api/payments/product", null, null, 200);
        String paymentId = call(HttpMethod.POST, "/api/payments/orders", author, Map.of("confirmed", true,
                "amount", product.path("amount").asInt(), "plusDays", product.path("plusDays").asInt()), 200)
                .path("paymentId").asText();
        MockRestServiceServer portOne = MockRestServiceServer.bindTo(restTemplate).build();
        portOne.expect(org.springframework.test.web.client.ExpectedCount.manyTimes(),
                        requestTo("https://api.portone.io/payments/" + paymentId + "?storeId=store-test"))
                .andRespond(withSuccess(paid(paymentId, product.path("amount").asInt()), MediaType.APPLICATION_JSON));
        assertThat(call(HttpMethod.POST, "/api/payments/reconcile", author, null, 200).path("plusActive").asBoolean()).isTrue();
        call(HttpMethod.POST, "/api/payments/reconcile", author, null, 200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payments WHERE merchant_uid = ?", Integer.class, paymentId)).isOne();
        JsonNode orders = call(HttpMethod.GET, "/api/payments/orders", author, null, 200).path("orders");
        assertThat(orders).hasSize(1);
        assertThat(orders.get(0).path("status").asText()).isEqualTo("PAID");

        // 7) 탈퇴하면 개인 기록과 공유본이 사라지고, 쓰던 토큰은 더 통하지 않으며, 다른 회원은 그대로입니다.
        call(HttpMethod.DELETE, "/api/users/me", author, Map.of("password", PASSWORD), 200);
        assertThat(status(HttpMethod.GET, "/api/users/me", author, null)).isIn(401, 404);
        assertThat(status(HttpMethod.GET, "/api/my-recipes", author, null)).isEqualTo(401);
        for (String table : List.of("health_profiles", "user_recipes", "meal_logs", "feed_posts", "password_credentials",
                "refresh_tokens", "user_consents")) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE user_id = ?", Integer.class, authorId))
                    .as(table).isZero();
        }
        assertThat(status(HttpMethod.GET, "/api/feed/posts/" + postId, reader, null)).isEqualTo(404);
        call(HttpMethod.GET, "/api/users/me", reader, null, 200);
    }

    private String signUp(String email) throws Exception {
        call(HttpMethod.POST, "/api/auth/email/code", null, Map.of("email", email, "purpose", "SIGNUP"), 202);
        MimeMessage message = INBOX.poll(10, TimeUnit.SECONDS);
        assertThat(message).isNotNull();
        assertThat(message.getAllRecipients()[0]).hasToString(email);
        Matcher code = Pattern.compile("인증 코드: ([0-9]{6})")
                .matcher(((MimeMultipart) message.getContent()).getBodyPart(0).getContent().toString());
        assertThat(code.find()).isTrue();
        JsonNode body = call(HttpMethod.POST, "/api/auth/email/signup", null,
                Map.of("email", email, "code", code.group(1), "password", PASSWORD, "name", "여정 회원"), 200);
        String token = body.path("token").asText();
        joined.add(call(HttpMethod.GET, "/api/users/me", token, null, 200).path("id").asLong());
        return token;
    }

    private void agree(String token) throws Exception {
        JsonNode versions = call(HttpMethod.GET, "/api/users/me/consents", token, null, 200).path("versions");
        call(HttpMethod.POST, "/api/users/me/consents", token, Map.of("termsVersion", versions.path("TERMS").asText(),
                "privacyVersion", versions.path("PRIVACY").asText(), "healthInfoVersion", versions.path("HEALTH_INFO").asText(),
                "ageOver14", true), 200);
    }

    private static Map<String, Object> recipe(String title, Integer version) {
        Map<String, Object> body = new java.util.HashMap<>(Map.of("title", title, "description", "간단한 볶음밥",
                "ingredients", List.of("땅콩 20g", "김치 100g", "밥 1공기"), "steps", List.of("팬에 모두 넣고 볶습니다"),
                "servings", 1, "cookingTime", 10, "difficulty", 1));
        if (version != null) {
            body.put("version", version);
        }
        return body;
    }

    private static String paid(String paymentId, int amount) {
        return """
                {"status":"PAID","id":"%s","transactionId":"tx-%s","storeId":"store-test","currency":"KRW",
                 "channel":{"type":"TEST","key":"test-channel"},"amount":{"total":%d,"paid":%d,"cancelled":0}}
                """.formatted(paymentId, paymentId, amount, amount);
    }

    private JsonNode call(HttpMethod method, String path, String token, Object body, Integer... expected) throws Exception {
        var response = mvc.perform(build(method, path, token, body)).andReturn().getResponse();
        String text = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(response.getStatus()).as(method + " " + path + " → " + text).isIn((Object[]) expected);
        return text.isBlank() ? json.nullNode() : json.readTree(text);
    }

    private int status(HttpMethod method, String path, String token, Object body) throws Exception {
        return mvc.perform(build(method, path, token, body)).andReturn().getResponse().getStatus();
    }

    private MockHttpServletRequestBuilder build(HttpMethod method, String path, String token, Object body) throws Exception {
        MockHttpServletRequestBuilder builder = request(method, path);
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return body == null ? builder : builder.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
    }
}
