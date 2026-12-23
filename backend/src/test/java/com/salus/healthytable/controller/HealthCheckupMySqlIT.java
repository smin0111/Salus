package com.salus.healthytable.controller;

import com.salus.healthytable.config.TimeConfig;
import com.salus.healthytable.dto.HealthCheckupDTO;
import com.salus.healthytable.repository.HealthCheckupRepository;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.ConsentService;
import com.salus.healthytable.service.HealthCheckupAnalysisService;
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
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import org.springframework.web.server.ResponseStatusException;
import com.salus.healthytable.service.ChatSafetyContextService;
import com.salus.healthytable.service.allergen.AllergenMatcher;
import com.salus.healthytable.repository.HealthProfileRepository;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({HealthCheckupController.class, com.salus.healthytable.service.CheckupHistoryService.class,
        HealthCheckupAnalysisService.class, TimeConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@EnabledIfEnvironmentVariable(named = "SALUS_IT_MYSQL_URL", matches = "jdbc:mysql:.+")
class HealthCheckupMySqlIT {

    @DynamicPropertySource
    static void mysql(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("SALUS_IT_MYSQL_URL")
                + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Seoul&characterEncoding=UTF-8");
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("SALUS_IT_MYSQL_USER", "root"));
        registry.add("spring.datasource.password", () -> System.getenv("SALUS_IT_MYSQL_PASSWORD"));
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
    }

    @Autowired
    private HealthCheckupController controller;
    @Autowired
    private HealthCheckupRepository checkups;
    @Autowired
    private JdbcTemplate jdbc;
    @MockBean
    private AuthenticatedUserProvider authenticatedUserProvider;
    @MockBean
    private ConsentService consentService;
    @MockBean
    private AllergenMatcher allergenMatcher;
    @Autowired
    private HealthProfileRepository profiles;
    @Autowired
    private HealthCheckupAnalysisService analysisService;

    @Test
    void concurrentRetriesKeepOneRecordPerMemberAndLegacySavesStillWork() throws Exception {
        String first = "HIT-" + UUID.randomUUID();
        String second = "HIT-" + UUID.randomUUID();
        String key = UUID.randomUUID().toString();
        var pool = Executors.newFixedThreadPool(4);
        try {
            Long firstUser = newMember(first);
            Long secondUser = newMember(second);
            when(authenticatedUserProvider.requireUserId()).thenReturn(firstUser);
            var start = new CountDownLatch(1);
            var requests = new ArrayList<Future<Long>>();
            for (int i = 0; i < 4; i++) {
                requests.add(pool.submit(() -> {
                    start.await();
                    return controller.saveCheckup(checkup(), key).getBody().getId();
                }));
            }
            start.countDown();
            Long savedId = requests.get(0).get(10, TimeUnit.SECONDS);
            for (var request : requests) {
                assertThat(request.get(10, TimeUnit.SECONDS)).isEqualTo(savedId);
            }
            assertThat(checkups.countByUserId(firstUser)).isEqualTo(1);
            assertThat(controller.submissionStatus(key).getBody().saved()).isTrue();

            when(authenticatedUserProvider.requireUserId()).thenReturn(secondUser);
            assertThat(controller.submissionStatus(key).getBody().saved()).isFalse();
            assertThat(controller.saveCheckup(checkup(), key).getBody().getId()).isNotEqualTo(savedId);
            controller.saveCheckup(checkup(), null);
            controller.saveCheckup(checkup(), null);
            assertThat(checkups.countByUserId(secondUser)).isEqualTo(3);
            assertThat(checkups.countByUserId(firstUser)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
            jdbc.update("DELETE FROM users WHERE name IN (?, ?)", first, second);
        }
    }

    @Test
    void correctionsRespectOwnershipVersionsDatesAndRemovalIncludingLateRetries() {
        String name = "history-" + UUID.randomUUID();
        String key = UUID.randomUUID().toString();
        var chat = new ChatSafetyContextService(profiles, checkups, analysisService, null, null, null, null);
        try {
            Long owner = newMember(name);
            Long stranger = newMember(name + "s");
            when(authenticatedUserProvider.requireUserId()).thenReturn(owner);
            var values = checkup();
            values.setPreventDuplicateDate(true);
            values.setFastingGlucose(93);
            var recent = controller.saveCheckup(values, key).getBody();
            var old = checkup();
            old.setCheckupDate(values.getCheckupDate().minusYears(1));
            old.setFastingGlucose(87);
            var previous = controller.saveCheckup(old, null).getBody();
            assertThat(controller.getHistory().getBody().records()).extracting("id")
                    .containsExactly(recent.getId(), previous.getId());
            rejects(409, () -> controller.saveCheckup(values, UUID.randomUUID().toString()));
            rejects(409, () -> controller.correct(recent.getId(), 0, old));
            controller.changeGoal(new HealthCheckupController.GoalChange(null, 65.0, false));
            assertThat(controller.getHistory().getBody().weightGoal()).isEqualTo(65.0);
            rejects(409, () -> controller.changeGoal(new HealthCheckupController.GoalChange(null, 62.0, false)));

            when(authenticatedUserProvider.requireUserId()).thenReturn(stranger);
            assertThat(controller.getHistory().getBody().records()).isEmpty();
            assertThat(controller.getHistory().getBody().weightGoal()).isNull();
            rejects(404, () -> controller.correct(recent.getId(), 0, values));
            rejects(404, () -> controller.delete(recent.getId(), 0));
            when(authenticatedUserProvider.requireUserId()).thenReturn(owner);
            values.setFastingGlucose(118);
            var corrected = controller.correct(recent.getId(), 0, values).getBody();
            assertThat(corrected.getVersion()).isEqualTo(1);
            var report = controller.getLatestAnalysis().getBody();
            assertThat(report.getCheckupId()).isEqualTo(corrected.getId());
            assertThat(report.getCheckupVersion()).isEqualTo(corrected.getVersion());
            assertThat(controller.getLatestCheckup().getBody().getWeight()).isEqualTo(68.0);
            rejects(409, () -> controller.delete(recent.getId(), 0));
            rejects(409, () -> controller.correct(recent.getId(), 0, values));
            var afterEdit = new StringBuilder();
            assertThat(chat.appendLatestCheckupContext(afterEdit, owner)).isTrue();
            assertThat(afterEdit.toString()).contains("118");
            controller.delete(recent.getId(), 1);
            rejects(410, () -> controller.saveCheckup(values, key));
            rejects(410, () -> controller.submissionStatus(key));
            assertThat(controller.getLatestCheckup().getBody().getId()).isEqualTo(previous.getId());
            assertThat(controller.getLatestAnalysis().getBody().getCheckupId()).isEqualTo(previous.getId());
            var afterDelete = new StringBuilder();
            assertThat(chat.appendLatestCheckupContext(afterDelete, owner)).isTrue();
            assertThat(afterDelete.toString()).contains("87").doesNotContain("118");
            controller.delete(previous.getId(), 0);
            assertThat(controller.getLatestCheckup().getStatusCode().value()).isEqualTo(204);
            assertThat(controller.getLatestAnalysis().getBody().getCheckupId()).isNull();
            var empty = new StringBuilder();
            assertThat(chat.appendLatestCheckupContext(empty, owner)).isTrue();
            assertThat(empty.toString()).isEmpty();
            controller.changeGoal(new HealthCheckupController.GoalChange(65.0, null, true));
            assertThat(controller.getHistory().getBody().weightGoal()).isNull();
        } finally {
            jdbc.update("DELETE FROM users WHERE name IN (?, ?)", name, name + "s");
        }
    }

    @Test
    void damagedProfileCannotBeReadAsNoAllergiesAndRetryReadsCorrectedData() {
        Long owner = newMember("profile-" + UUID.randomUUID());
        try {
            jdbc.update("INSERT INTO health_profiles(user_id, allergies) VALUES (?, JSON_ARRAY('우유', 42))", owner);
            assertThatThrownBy(() -> profiles.findByUserId(owner)).isInstanceOf(RuntimeException.class);
            jdbc.update("UPDATE health_profiles SET allergies=JSON_ARRAY('우유') WHERE user_id=?", owner);
            assertThat(profiles.findByUserId(owner).orElseThrow().getAllergies()).containsExactly("우유");
        } finally {
            jdbc.update("DELETE FROM users WHERE id = ?", owner);
        }
    }

    private void rejects(int status, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ResponseStatusException.class,
                error -> assertThat(error.getStatusCode().value()).isEqualTo(status));
    }

    private Long newMember(String name) {
        jdbc.update("INSERT INTO users (name, grade, role) VALUES (?, 'BASIC', 'USER')", name);
        return jdbc.queryForObject("SELECT id FROM users WHERE name = ?", Long.class, name);
    }

    private static HealthCheckupDTO checkup() {
        var checkup = new HealthCheckupDTO();
        checkup.setCheckupDate(LocalDate.of(2026, 7, 5));
        checkup.setHeight(170.0);
        checkup.setWeight(68.0);
        return checkup;
    }
}
