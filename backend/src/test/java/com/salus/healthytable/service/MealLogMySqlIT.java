package com.salus.healthytable.service;

import com.salus.healthytable.config.TimeConfig;
import com.salus.healthytable.domain.ChatSession;
import com.salus.healthytable.domain.User;
import com.salus.healthytable.dto.ChatDto;
import com.salus.healthytable.dto.MealLogDTO;
import com.salus.healthytable.dto.MealEditRequest;
import java.math.BigDecimal;
import com.salus.healthytable.dto.MealSnackDto;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.salus.healthytable.repository.MealLogRepository;
import com.salus.healthytable.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({MealLogService.class, MonthlyAnalysisGuard.class, TimeConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@EnabledIfEnvironmentVariable(named = "SALUS_IT_MYSQL_URL", matches = "jdbc:mysql:.+")
class MealLogMySqlIT {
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
    @Autowired private MealLogService service;
    @Autowired private MealLogRepository mealLogs;
    @Autowired private UserRepository users;
    @Autowired private PlatformTransactionManager transactions;
    @MockBean private GeminiService geminiService;

    @Test
    void savingARecoveredRecipeMergesIntoTheRequestedDateAndMeal() {
        User member = insertMember();
        LocalDate date = LocalDate.of(2026, 12, 1);
        try {
            var breakfast = new MealLogDTO();
            breakfast.setRecordDate(date);
            breakfast.setBreakfast("오트밀");
            service.saveOrUpdateMealLog(member, breakfast);

            var session = new ChatSession();
            session.setId(42L);
            session.setUserId(member.getId());
            var cards = mock(ChatRecipeCardService.class);
            var card = new ChatDto.RecipeCard();
            card.setTitle("두부조림");
            card.setIngredients(List.of("두부 한 모"));
            card.setSteps(List.of("아침에 준비한 양념을 넣고 끓여요."));
            card.setCaloriesPerServing(240);
            when(cards.recentFollowUpCard(member.getId(), session.getId())).thenReturn(Optional.of(card));
            var sanitizer = new RecipeResponseSanitizer();
            var followUp = new ChatFollowUpService(mock(LlmService.class), mock(RecipeWorkSessionService.class),
                    service, users, mock(ChatSessionService.class), mock(RecipeGenerationCoordinator.class),
                    sanitizer, new ChatRequestParser(), new RecipeReplyParser(sanitizer),
                    mock(ChatSafetyContextService.class), mock(ApprovedRecipeService.class), cards,
                    Clock.fixed(Instant.parse("2026-11-30T08:00:00Z"), ZoneId.of("Asia/Seoul")));

            var transaction = new TransactionTemplate(transactions);
            transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            var result = transaction.execute(status ->
                    followUp.saveCurrentRecommendation(member.getId(), session, "내일 점심으로 저장해줘").orElseThrow());

            assertThat(result).isNotNull();
            assertThat(result.isMealSaved()).isTrue();
            assertThat(service.getMealLogs(member)).singleElement().satisfies(log -> {
                assertThat(log.getRecordDate()).isEqualTo(date);
                assertThat(log.getBreakfast()).isEqualTo("오트밀");
                assertThat(log.getLunch()).isEqualTo("두부조림");
                assertThat(log.getLunchCalories()).isEqualTo(240);
                assertThat(log.getMealDetails()).contains("\"lunch\"", "두부 한 모");
            });
        } finally {
            jdbc.update("DELETE FROM users WHERE id = ?", member.getId());
        }
    }

    @Test
    void deletesOnlyTheSelectedSlotUntilTheOwnersLastSlotIsGone() {
        User owner = insertMember();
        User second = insertMember();
        LocalDate date = LocalDate.of(2026, 11, 30);
        try {
            var meals = new MealLogDTO();
            meals.setRecordDate(date);
            meals.setLunch("비빔밥");
            meals.setLunchCalories(360);
            meals.setIsAiLunch(true);
            meals.setDinner("된장찌개");
            meals.setSnacks("[\"사과\", {\"name\":\"배\"}]");
            meals.setMealDetails("{\"lunch\":{\"fullText\":\"점심 레시피\"},\"dinner\":{\"fullText\":\"저녁 레시피\"}}");
            meals.setDailyStats("{\"totalCalories\":700}");
            service.saveOrUpdateMealLog(owner, meals);
            service.saveOrUpdateMealLog(second, meals);

            service.deleteMeal(owner, date, "lunch");
            service.deleteMeal(owner, date, "lunch");

            assertThat(service.getMealLogs(owner)).singleElement().satisfies(log -> {
                assertThat(log.getLunch()).isNull();
                assertThat(log.getLunchCalories()).isNull();
                assertThat(log.getIsAiLunch()).isFalse();
                assertThat(log.getDailyStats()).isNull();
                assertThat(log.getDinner()).isEqualTo("된장찌개");
                assertThat(log.getSnacks()).contains("사과", "배");
                assertThat(log.getMealDetails()).contains("저녁 레시피").doesNotContain("점심 레시피");
            });

            service.deleteMeal(owner, date, "dinner");
            assertThat(service.getMealLogs(owner)).singleElement().satisfies(log -> {
                assertThat(log.getDinner()).isNull();
                assertThat(log.getMealDetails()).isNull();
                assertThat(log.getSnacks()).contains("사과", "배");
            });
            service.deleteMeal(owner, date, "snacks");
            service.deleteMeal(owner, date, "snacks");

            assertThat(service.getMealLogs(owner)).isEmpty();
            assertThat(service.getMealLogs(second)).singleElement().satisfies(log -> {
                assertThat(log.getLunch()).isEqualTo("비빔밥");
                assertThat(log.getDailyStats()).contains("700");
                assertThat(log.getMealDetails()).contains("점심 레시피", "저녁 레시피");
            });
        } finally {
            jdbc.update("DELETE FROM users WHERE id IN (?, ?)", owner.getId(), second.getId());
        }
    }

    @Test
    void deletedSnacksCannotReturnOnRetryEvenAfterDeletingTheDay() throws Exception {
        User owner = insertMember();
        User other = insertMember();
        LocalDate day = LocalDate.of(2026, 12, 1);
        var first = new MealSnackDto.AddRequest("귤", "req-000001");
        var second = new MealSnackDto.AddRequest("배", "req-000002");
        var third = new MealSnackDto.AddRequest("귤", "req-000003");
        try {
            var saved = service.addSnack(owner, day, first);
            String id = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(saved.getSnacks()).get(0).get("id").asText();
            service.addSnack(owner, day, second);
            service.deleteSnack(owner, day, 0, new MealSnackDto.ChangeRequest(null, id, "귤", null));
            assertRetired(owner, day, first);
            assertThat(service.getMealLogs(owner)).singleElement().satisfies(log ->
                    assertThat(log.getSnacks()).contains("배").doesNotContain("귤"));
            service.deleteMeal(owner, day, "snacks");
            assertRetired(owner, day, first);
            assertRetired(owner, day, second);
            assertThat(service.getMealLogs(owner)).isEmpty();
            var fresh = service.addSnack(owner, day, third);
            String freshId = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(fresh.getSnacks()).get(0).get("id").asText();
            service.deleteSnack(owner, day, 0, new MealSnackDto.ChangeRequest(null, freshId, "귤", null));
            assertRetired(owner, day, third);
            assertThat(service.addSnack(owner, day.plusDays(1), first).getSnacks()).contains("귤");
            assertThat(service.addSnack(other, day, first).getSnacks()).contains("귤");
        } finally {
            jdbc.update("DELETE FROM users WHERE id IN (?, ?)", owner.getId(), other.getId());
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM retired_snack_requests WHERE user_id = ?",
                Integer.class, owner.getId())).isZero();
    }

    private void assertRetired(User member, LocalDate day, MealSnackDto.AddRequest request) {
        assertThatThrownBy(() -> service.addSnack(member, day, request))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode().value()).isEqualTo(409));
    }

    @Test
    void movingMealsRequiresBothCurrentDaysAndExplicitReplacement() {
        User owner = insertMember();
        User other = insertMember();
        LocalDate day = LocalDate.of(2026, 12, 5), next = day.plusDays(1);
        try {
            var dto = new MealLogDTO();
            dto.setRecordDate(day);
            dto.setBreakfast("죽");
            dto.setIsAiBreakfast(true);
            dto.setBreakfastCalories(300);
            dto.setMealDetails("{\"breakfast\":{\"fullText\":\"죽 레시피\"}}");
            dto.setDailyStats("{}");
            var original = service.saveOrUpdateMealLog(owner, dto);
            var source = new MealEditRequest.Day(original.getId(), original.getVersion());
            var target = new MealLogDTO();
            target.setRecordDate(next);
            target.setLunch("샐러드");
            target.setDinner("국");
            target.setSnacks("[\"배\"]");
            var to = service.saveOrUpdateMealLog(owner, target);
            var destination = new MealEditRequest.Day(to.getId(), to.getVersion());
            var move = new MealEditRequest(day, "breakfast", source, next, "lunch", destination,
                    "죽", BigDecimal.ZERO, new BigDecimal("0.75"), true, false);
            assertThatThrownBy(() -> service.editMeal(other, move)).isInstanceOf(ResponseStatusException.class);
            assertThatThrownBy(() -> service.editMeal(owner, new MealEditRequest(day, "breakfast", source,
                    next, "lunch", destination, "죽", null, null, false, false)))
                    .isInstanceOf(ResponseStatusException.class);
            target.setLunch("새 메뉴");
            target.setSnacks(null);
            var changed = service.saveOrUpdateMealLog(owner, target);
            assertThatThrownBy(() -> service.editMeal(owner, move)).isInstanceOf(ResponseStatusException.class);
            assertThat(service.getMealLogs(owner)).hasSize(2);
            target.setCheckDay(true);
            target.setExpectedDay(destination);
            assertThatThrownBy(() -> service.saveOrUpdateMealLog(owner, target)).isInstanceOf(ResponseStatusException.class);
            assertThatThrownBy(() -> service.deleteMeal(owner, next, "lunch", destination)).isInstanceOf(ResponseStatusException.class);
            var confirmed = new MealEditRequest(day, "breakfast", source, next, "lunch",
                    new MealEditRequest.Day(changed.getId(), changed.getVersion()), "죽",
                    BigDecimal.ZERO, new BigDecimal("0.75"), true, false);
            var result = service.editMeal(owner, confirmed);
            assertThat(result.source()).isNull();
            assertThatThrownBy(() -> service.editMeal(owner, confirmed)).isInstanceOf(ResponseStatusException.class);
            assertThat(service.getMealLogs(owner)).singleElement().satisfies(saved -> {
                assertThat(saved.getIsAiLunch()).isTrue();
                assertThat(saved.getMealDetails()).contains("lunch", "죽 레시피").doesNotContain("breakfast");
                assertThat(saved.getLunchServings()).isEqualByComparingTo("0.75");
                assertThat(saved.getLunchCalories()).isZero();
                assertThat(saved.getDinner()).isEqualTo("국");
                assertThat(saved.getSnacks()).contains("배");
            });
            var current = new MealEditRequest.Day(result.destination().getId(), result.destination().getVersion());
            var same = new MealEditRequest(next, "lunch", current, next, "breakfast", current,
                    "오트밀", null, null, false, true);
            var edited = service.editMeal(owner, same).destination();
            assertThat(edited.getBreakfast()).isEqualTo("오트밀");
            assertThat(edited.getBreakfastCalories()).isNull();
            assertThat(edited.getIsAiBreakfast()).isFalse();
            assertThat(edited.getLunch()).isNull();
            assertThat(edited.getMealDetails()).isNull();
            assertThatThrownBy(() -> service.editMeal(owner, same)).isInstanceOf(ResponseStatusException.class);
        } finally {
            jdbc.update("DELETE FROM users WHERE id IN (?, ?)", owner.getId(), other.getId());
        }
    }

    @Test
    void mealEditRejectsInvalidNumbersAndPreservesTheRemainingDay() {
        User member = insertMember();
        LocalDate day = LocalDate.of(2026, 12, 10);
        try {
            var dto = new MealLogDTO();
            dto.setRecordDate(day);
            dto.setDinner("국수");
            dto.setBreakfast("빵");
            dto.setDailyStats("{}");
            var log = service.saveOrUpdateMealLog(member, dto);
            var stamp = new MealEditRequest.Day(log.getId(), log.getVersion());
            for (String n : List.of("0", "-1", "1.123", "1000")) {
                assertThatThrownBy(() -> service.editMeal(member, new MealEditRequest(day, "dinner", stamp,
                        day, "dinner", stamp, "국수", null, new BigDecimal(n), false, false)))
                        .isInstanceOf(IllegalArgumentException.class);
            }
            var edit = service.editMeal(member, new MealEditRequest(day, "dinner", stamp,
                    day, "dinner", stamp, "잔치국수", null, BigDecimal.ONE, false, false));
            assertThat(edit.destination().getDailyStats()).isNull();
            assertThat(edit.destination().getDinner()).isEqualTo("잔치국수");
            var current = new MealEditRequest.Day(log.getId(), edit.destination().getVersion());
            var move = service.editMeal(member, new MealEditRequest(day, "dinner", current,
                    day.plusDays(1), "dinner", null, "잔치국수", null, BigDecimal.ONE, false, false));
            assertThat(move.source().getBreakfast()).isEqualTo("빵");
            assertThat(move.source().getDinner()).isNull();
            assertThat(move.destination().getDinner()).isEqualTo("잔치국수");
            assertThat(move.destination().getVersion()).isZero();
            assertThat(service.getMealLogs(member)).hasSize(2);
        } finally {
            jdbc.update("DELETE FROM users WHERE id = ?", member.getId());
        }
    }

    private User insertMember() {
        String name = "meals-it-" + UUID.randomUUID();
        jdbc.update("INSERT INTO users (name, grade, role) VALUES (?, 'BASIC', 'USER')", name);
        User user = new User();
        user.setId(jdbc.queryForObject("SELECT id FROM users WHERE name = ?", Long.class, name));
        return user;
    }

    @Test
    void aSaveFromAnEarlierReadSnapshotMergesDifferentMealsIntoTheSameDay() throws Exception {
        User user = insertMember();
        LocalDate date = LocalDate.of(2026, 11, 30);
        var lunch = new MealLogDTO();
        lunch.setRecordDate(date);
        lunch.setLunch("비빔밥");
        lunch.setMealDetails("{\"lunch\":{\"fullText\":\"점심 기록\"}}");
        var dinner = new MealLogDTO();
        dinner.setRecordDate(date);
        dinner.setDinner("된장찌개");
        dinner.setMealDetails("{\"dinner\":{\"fullText\":\"저녁 기록\"}}");

        var snapshotRead = new CountDownLatch(1);
        var lunchSaved = new CountDownLatch(1);
        var previousSnapshot = new TransactionTemplate(transactions);
        previousSnapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var delayed = executor.submit(() -> previousSnapshot.execute(status -> {
                assertThat(mealLogs.findByUser(user)).isEmpty();
                snapshotRead.countDown();
                try {
                    assertThat(lunchSaved.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
                return service.saveOrUpdateMealLog(user, dinner).getId();
            }));
            assertThat(snapshotRead.await(10, TimeUnit.SECONDS)).isTrue();
            Long lunchId = service.saveOrUpdateMealLog(user, lunch).getId();
            lunchSaved.countDown();
            assertThat(delayed.get(10, TimeUnit.SECONDS)).isEqualTo(lunchId);
            assertThat(service.getMealLogs(user)).singleElement().satisfies(log -> {
                assertThat(log.getLunch()).isEqualTo("비빔밥");
                assertThat(log.getDinner()).isEqualTo("된장찌개");
                assertThat(log.getMealDetails()).contains("점심 기록", "저녁 기록");
            });
        } finally {
            lunchSaved.countDown();
            executor.shutdownNow();
            executor.awaitTermination(15, TimeUnit.SECONDS);
            jdbc.update("DELETE FROM users WHERE id = ?", user.getId());
        }
    }
}
