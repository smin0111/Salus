package com.salus.healthytable.service;

import com.salus.healthytable.domain.PaymentOrder;
import com.salus.healthytable.domain.PaymentOrderStatus;
import com.salus.healthytable.dto.CookingMemoryDto;
import com.salus.healthytable.repository.PaymentOrderRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 실제 MySQL에서 조리 기억 조회·삭제와 결제 내역 조회를 확인합니다.
 * 실행 방법은 {@link UserRecipeMySqlIT}와 같습니다.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({CookingMemoryService.class, JacksonAutoConfiguration.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@EnabledIfEnvironmentVariable(named = "SALUS_IT_MYSQL_URL", matches = "jdbc:mysql:.+")
class MemberSelfServiceMySqlIT {

    @DynamicPropertySource
    static void mysql(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("SALUS_IT_MYSQL_URL")
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul&characterEncoding=UTF-8");
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("SALUS_IT_MYSQL_USER", "root"));
        registry.add("spring.datasource.password", () -> System.getenv("SALUS_IT_MYSQL_PASSWORD"));
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private CookingMemoryService memories;
    @Autowired private PaymentOrderRepository orders;
    @Autowired private com.salus.healthytable.repository.UserRepository users;

    private final String prefix = "self-it-" + UUID.randomUUID().toString().substring(0, 8);
    private Long owner;
    private Long other;

    @BeforeEach
    void createUsers() {
        owner = insertUser(prefix + "-a");
        other = insertUser(prefix + "-b");
    }

    @AfterEach
    void removeUsers() {
        jdbc.update("DELETE FROM payment_orders WHERE merchant_uid LIKE ?", prefix + "%");
        jdbc.update("DELETE FROM users WHERE name LIKE ?", prefix + "%");
    }

    @Test
    void ownerSeesAndDeletesOnlyConfirmedMemories() {
        Long card = insertCard(owner, "{\"title\":\"김치찌개\"}");
        Long untitled = insertCard(owner, "{}");
        Long othersCard = insertCard(other, "{\"title\":\"된장찌개\"}");
        Long cooked = insertMemory(card, LocalDate.of(2026, 12, 20), false, true);
        Long preferred = insertMemory(untitled, null, true, true);
        Long proposal = insertMemory(card, null, true, false);
        Long others = insertMemory(othersCard, null, true, true);

        CookingMemoryDto.Page page = memories.list(owner, null);
        assertThat(page.nextBefore()).isNull();
        assertThat(page.items()).extracting(CookingMemoryDto.Item::id).containsExactly(preferred, cooked);
        assertThat(page.items().get(0).dish()).isNull();
        assertThat(page.items().get(1)).isEqualTo(new CookingMemoryDto.Item(
                cooked, "김치찌개", "고추장 1.5큰술 추가", LocalDate.of(2026, 12, 20), null, false));

        // 남의 기록과 아직 저장을 확인하지 않은 제안은 지울 수 없습니다.
        for (Long id : new Long[]{others, proposal}) {
            assertThatThrownBy(() -> memories.delete(owner, id)).isInstanceOf(ResponseStatusException.class);
        }
        memories.delete(owner, cooked);
        assertThat(memories.list(owner, null).items()).extracting(CookingMemoryDto.Item::id).containsExactly(preferred);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM chat_messages WHERE id = ?", Integer.class, cooked)).isOne();
        assertThat(memories.list(other, null).items()).hasSize(1);
        assertThatThrownBy(() -> memories.delete(owner, cooked)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void longListContinuesWithoutGapOrRepeat() {
        Long card = insertCard(owner, "{\"title\":\"김치찌개\"}");
        for (int i = 0; i < CookingMemoryService.PAGE_SIZE + 3; i++) {
            insertMemory(card, null, true, true);
        }
        CookingMemoryDto.Page first = memories.list(owner, null);
        CookingMemoryDto.Page second = memories.list(owner, first.nextBefore());
        assertThat(first.items()).hasSize(CookingMemoryService.PAGE_SIZE);
        assertThat(second.items()).hasSize(3);
        assertThat(second.nextBefore()).isNull();
        assertThat(second.items()).extracting(CookingMemoryDto.Item::id)
                .doesNotContainAnyElementsOf(first.items().stream().map(CookingMemoryDto.Item::id).toList());
    }

    @Test
    void paymentHistoryLeavesOutOldUnfinishedOrdersAndOtherMembers() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 27, 12, 0);
        insertOrder("paid", owner, "PAID", now.minusDays(40));
        insertOrder("cancelled", owner, "CANCELLED", now.minusDays(20));
        insertOrder("abandoned", owner, "PENDING", now.minusDays(5));
        insertOrder("checking", owner, "PENDING", now.minusHours(1));
        insertOrder("others", other, "PAID", now);

        assertThat(orders.findHistory(owner, PaymentOrderStatus.PENDING, now.minusDays(2), PageRequest.of(0, 51)))
                .extracting(PaymentOrder::getMerchantUid)
                .containsExactly(prefix + "checking", prefix + "cancelled", prefix + "paid");
    }

    // 관리자 확인 목록: 처리 중에 멈춘 월 결제는 오래돼도 먼저, 1회 결제는 최근 것만, 확정된 주문과 방금 연 결제창은 뺍니다.
    @Test
    void unconfirmedOrdersKeepStuckMonthlyChargesFirst() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 27, 12, 0);
        insertOrder("monthly", owner, "PENDING", now.minusDays(30));
        jdbc.update("INSERT INTO plus_subscriptions (user_id, issue_id, state, current_order) VALUES (?, 'issue', 'PROCESSING', ?)",
                owner, prefix + "monthly");
        insertOrder("recent", other, "PENDING", now.minusHours(2));
        insertOrder("old", other, "PENDING", now.minusDays(8));
        insertOrder("opening", other, "PENDING", now.minusMinutes(5));
        insertOrder("done", other, "PAID", now.minusHours(3));

        var rows = orders.findUnconfirmed(now.minusMinutes(30), now.minusDays(7), 10).stream()
                .filter(row -> row.getPaymentId().startsWith(prefix)).toList();
        assertThat(rows).extracting(PaymentOrderRepository.UnconfirmedRow::getPaymentId)
                .containsExactly(prefix + "monthly", prefix + "recent");
        assertThat(rows).extracting(PaymentOrderRepository.UnconfirmedRow::getMonthly).containsExactly(1, 0);
        assertThat(orders.findUnconfirmed(now.minusMinutes(30), now.minusDays(7), 1)).hasSize(1);
    }

    // 이용 흐름 집계: 앞 단계를 거친 회원만 다음 단계로 세고, 가입 당일과 7일 뒤의 이용은 재이용으로 세지 않습니다.
    @Test
    void usageFunnelCountsOnlyMembersWhoPassedEachStep() {
        LocalDateTime from = LocalDateTime.of(2001, 1, 1, 0, 0);
        Long full = insertUser(prefix + "full");
        Long mealOnly = insertUser(prefix + "meal");
        Long late = insertUser(prefix + "late");
        Long outside = insertUser(prefix + "outside");
        jdbc.update("UPDATE users SET created_at = '2001-01-05 23:00:00' WHERE id IN (?, ?, ?)", full, mealOnly, late);
        jdbc.update("UPDATE users SET created_at = '2001-02-01 00:00:00' WHERE id = ?", outside);
        insertCard(full, "{}");
        jdbc.update("INSERT INTO user_recipes (user_id, origin_type, original_snapshot, sources_json, title, current_recipe, version, created_at, updated_at, favorite)"
                + " VALUES (?, 'MANUAL', '{}', '[]', 't', '{}', 1, NOW(), NOW(), 0)", full);
        for (Long user : java.util.List.of(full, mealOnly)) {
            jdbc.update("INSERT INTO meal_logs (user_id, record_date) VALUES (?, '2001-01-06')", user);
        }
        jdbc.update("INSERT INTO activity_logs (user_id, activity_date) VALUES (?, '2001-01-05'), (?, '2001-01-12'), (?, '2001-01-05'), (?, '2001-01-13')",
                full, full, mealOnly, late);

        var row = users.countUsageFunnel(from, LocalDateTime.of(2001, 2, 1, 0, 0));
        assertThat(java.util.List.of(row.getMembers(), row.getViewed(), row.getSaved(), row.getLogged(), row.getReturned()))
                .containsExactly(3L, 1L, 1L, 1L, 1L);
        var empty = users.countUsageFunnel(from.minusYears(1), from);
        assertThat(empty.getMembers() + empty.getViewed() + empty.getReturned()).isZero();
    }

    private Long insertUser(String name) {
        jdbc.update("INSERT INTO users (name, grade, role) VALUES (?, 'BASIC', 'USER')", name);
        return jdbc.queryForObject("SELECT id FROM users WHERE name = ?", Long.class, name);
    }

    private Long insertMessage(Long userId, String role) {
        Long session = jdbc.query("SELECT id FROM chat_sessions WHERE user_id = ?", (row, n) -> row.getLong(1), userId)
                .stream().findFirst().orElse(null);
        if (session == null) {
            jdbc.update("INSERT INTO chat_sessions (user_id, title, created_at, updated_at) VALUES (?, 't', NOW(), NOW())", userId);
            session = jdbc.queryForObject("SELECT id FROM chat_sessions WHERE user_id = ?", Long.class, userId);
        }
        jdbc.update("INSERT INTO chat_messages (session_id, role, content, created_at) VALUES (?, ?, 'm', NOW())", session, role);
        return jdbc.queryForObject("SELECT MAX(id) FROM chat_messages WHERE session_id = ?", Long.class, session);
    }

    private Long insertCard(Long userId, String json) {
        Long message = insertMessage(userId, "model");
        jdbc.update("""
                INSERT INTO chat_recipe_cards (public_id, user_id, chat_session_id, chat_message_id, provenance,
                    card_json, sources_json, created_at)
                SELECT ?, ?, session_id, id, 'APPROVED_CATALOG', ?, '[]', NOW() FROM chat_messages WHERE id = ?
                """, UUID.randomUUID().toString(), userId, json, message);
        return jdbc.queryForObject("SELECT id FROM chat_recipe_cards WHERE chat_message_id = ?", Long.class, message);
    }

    private Long insertMemory(Long card, LocalDate cookedOn, boolean preferred, boolean confirmed) {
        Long userId = jdbc.queryForObject("SELECT user_id FROM chat_recipe_cards WHERE id = ?", Long.class, card);
        Long message = insertMessage(userId, "user");
        jdbc.update("""
                INSERT INTO recipe_cooking_feedback (message_id, card_id, cooked_on, preferred, confirmed, ingredient, amount, unit)
                VALUES (?, ?, ?, ?, ?, '고추장', 1.50, '큰술')
                """, message, card, cookedOn, preferred, confirmed);
        return message;
    }

    private void insertOrder(String id, Long userId, String status, LocalDateTime createdAt) {
        jdbc.update("INSERT INTO payment_orders (merchant_uid, user_id, product_code, amount, plus_days, status, created_at) "
                + "VALUES (?, ?, 'PLUS_30D', 9900, 30, ?, ?)", prefix + id, userId, status, createdAt);
    }
}
