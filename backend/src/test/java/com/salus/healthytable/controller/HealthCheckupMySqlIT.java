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
import static org.mockito.Mockito.when;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({HealthCheckupController.class, TimeConfig.class})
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
