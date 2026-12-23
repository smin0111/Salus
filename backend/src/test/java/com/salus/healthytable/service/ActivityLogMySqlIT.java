package com.salus.healthytable.service;

import com.salus.healthytable.config.TimeConfig;
import com.salus.healthytable.domain.ActivityLog;
import com.salus.healthytable.domain.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({ActivityLogService.class, TimeConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@EnabledIfEnvironmentVariable(named = "SALUS_IT_MYSQL_URL", matches = "jdbc:mysql:.+")
class ActivityLogMySqlIT {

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
    @Autowired private ActivityLogService service;

    private final String name = "activity-it-" + UUID.randomUUID().toString().substring(0, 12);
    private final User user = new User();

    @BeforeEach
    void createUser() {
        jdbc.update("INSERT INTO users (name, grade, role) VALUES (?, 'BASIC', 'USER')", name);
        user.setId(jdbc.queryForObject("SELECT id FROM users WHERE name = ?", Long.class, name));
    }

    @AfterEach
    void removeUser() {
        jdbc.update("DELETE FROM users WHERE name = ?", name);
    }

    @Test
    void countsConcurrentRequestsSeparatelyFromActivityAndRetainsIncompleteHistory() throws Exception {
        var pool = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        var writes = new ArrayList<Future<?>>();
        try {
            for (int i = 0; i < 8; i++) {
                writes.add(pool.submit(() -> {
                    start.await();
                    service.recordChatRequest(user.getId());
                    return null;
                }));
            }
            start.countDown();
            for (var write : writes) write.get(10, TimeUnit.SECONDS);
            service.logActivity(user, true);
            var day = service.logActivity(user, false);
            assertThat(day.getChatRequests()).isEqualTo(8);
            assertThat(day.isChatRequestsPartial()).isFalse();
            assertThat(day.getHasAiInteraction()).isTrue();
            jdbc.update("UPDATE activity_logs SET chat_requests=0, chat_requests_partial=1 WHERE user_id=?", user.getId());
            service.recordChatRequest(user.getId());
            var partial = service.getActivityLogs(user).get(0);
            assertThat(partial.isChatRequestsPartial()).isTrue();
            assertThat(partial.getChatRequests()).isOne();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void simultaneousFirstRequestsKeepOneDayAndPreserveAiActivity() throws Exception {
        var pool = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        var results = new ArrayList<Future<ActivityLog>>();
        try {
            for (int i = 0; i < 8; i++) {
                boolean ai = i % 2 == 0;
                results.add(pool.submit(() -> {
                    start.await();
                    return service.logActivity(user, ai);
                }));
            }
            start.countDown();
            ActivityLog finalDay = results.get(0).get(10, TimeUnit.SECONDS);
            assertThat(finalDay.getHasAiInteraction()).isTrue();
            for (Future<ActivityLog> result : results) {
                assertThat(result.get(10, TimeUnit.SECONDS).getId()).isEqualTo(finalDay.getId());
            }
            assertThat(service.logActivity(user, false).getHasAiInteraction()).isTrue();
            assertThat(service.getActivityLogs(user)).singleElement()
                    .satisfies(log -> assertThat(log.getHasAiInteraction()).isTrue());
        } finally {
            pool.shutdownNow();
        }
    }
}
