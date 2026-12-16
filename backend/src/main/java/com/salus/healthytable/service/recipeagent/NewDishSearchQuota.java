package com.salus.healthytable.service.recipeagent;

import com.salus.healthytable.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * 저장된 근거가 없는 "처음 보는 요리"를 웹에서 새로 찾는 횟수를 하루 단위로 제한합니다.
 *
 * <p>웹 검색·페이지 확인·조리 순서 요약에 30~60초씩 서버(LLM)를 쓰므로 무료 사용자는 하루 횟수를 정합니다.
 * 이미 찾아 둔 요리(메모리 캐시·DB 근거)를 다시 묻는 것은 세지 않습니다. PLUS 회원은 제한하지 않습니다.
 * 로그인 사용자는 사용자 ID, 게스트는 브라우저·앱 저장소 ID 기준으로 셉니다. ID가 없는 게스트는 접속 IP를 쓰며, 날짜는 한국 시간으로 바뀝니다.
 *
 * <p>안전 기능이 아니라 비용 제한이므로 Redis를 읽지 못하면 막지 않고 허용합니다(경고 로그만 남김).
 */
@Slf4j
@Component
class NewDishSearchQuota {

    private static final ZoneId QUOTA_ZONE = ZoneId.of("Asia/Seoul");
    private static final String KEY_PREFIX = "salus:new-dish-search:";
    private static final String COUNTER_TTL_SECONDS = Long.toString(Duration.ofDays(2).toSeconds());
    private static final RedisScript<Long> RESERVE_SEARCH = RedisScript.of("""
            local used = tonumber(redis.call('GET', KEYS[1]) or '0')
            if used >= tonumber(ARGV[1]) then
                return 0
            end
            redis.call('SET', KEYS[1], used + 1, 'EX', ARGV[2])
            return 1
            """, Long.class);
    // 채팅 요청을 처리하는 작업 스레드에 묶어 두는 "누가 물었는지" 키입니다("user:1", "guest-client:…", "guest:1.2.3.4").
    private static final ThreadLocal<String> CURRENT_SUBJECT = new ThreadLocal<>();
    // 한 질문에서 대안 레시피를 다시 찾는 등 검색을 여러 번 해도 한 번만 셉니다.
    private static final ThreadLocal<Boolean> CONSUMED = new ThreadLocal<>();

    private final StringRedisTemplate redis;
    private final UserRepository userRepository;
    private final Clock clock;
    private final int memberDailyLimit;
    private final int guestDailyLimit;

    @Autowired
    NewDishSearchQuota(ObjectProvider<StringRedisTemplate> redis,
                       UserRepository userRepository,
                       Clock clock,
                       @Value("${recipe.agent.new-dish-search.member-daily-limit:5}") int memberDailyLimit,
                       @Value("${recipe.agent.new-dish-search.guest-daily-limit:3}") int guestDailyLimit) {
        this(redis.getIfAvailable(), userRepository, clock, memberDailyLimit, guestDailyLimit);
    }

    NewDishSearchQuota(StringRedisTemplate redis, UserRepository userRepository, Clock clock,
                       int memberDailyLimit, int guestDailyLimit) {
        this.redis = redis;
        this.userRepository = userRepository;
        this.clock = clock == null ? Clock.system(QUOTA_ZONE) : clock;
        this.memberDailyLimit = Math.max(0, memberDailyLimit);
        this.guestDailyLimit = Math.max(0, guestDailyLimit);
    }

    /** 작업 스레드에 요청자 키를 묶은 채로 실행합니다. 키가 없으면(평가·내부 호출) 제한하지 않습니다. */
    static <T> T bind(String subject, Callable<T> work) throws Exception {
        String previous = CURRENT_SUBJECT.get();
        Boolean previousConsumed = CONSUMED.get();
        CURRENT_SUBJECT.set(subject);
        CONSUMED.remove();
        try {
            return work.call();
        } finally {
            if (previous == null) {
                CURRENT_SUBJECT.remove();
            } else {
                CURRENT_SUBJECT.set(previous);
            }
            if (previousConsumed == null) {
                CONSUMED.remove();
            } else {
                CONSUMED.set(previousConsumed);
            }
        }
    }

    /**
     * 현재 요청자의 오늘 횟수를 하나 씁니다. 다 썼으면 {@link LimitExceededException}을 던지고 웹 검색을 하지 않습니다.
     */
    void consumeForCurrentRequest() {
        String subject = CURRENT_SUBJECT.get();
        if (subject == null || subject.isBlank() || Boolean.TRUE.equals(CONSUMED.get()) || isPlusMember(subject)) {
            return;
        }
        int limit = subject.startsWith("user:") ? memberDailyLimit : guestDailyLimit;
        if (redis == null) {
            log.warn("[NewDishSearchQuota] Redis unavailable; allowing search.");
            return;
        }
        String key = KEY_PREFIX + LocalDate.now(clock.withZone(QUOTA_ZONE)) + ":" + subject;
        Long reserved;
        try {
            reserved = redis.execute(RESERVE_SEARCH, List.of(key), Integer.toString(limit), COUNTER_TTL_SECONDS);
        } catch (RuntimeException e) {
            log.warn("[NewDishSearchQuota] Redis unavailable; allowing search. category={}", e.getClass().getSimpleName());
            return;
        }
        if (Long.valueOf(0).equals(reserved)) {
            log.info("[NewDishSearchQuota] Daily limit reached. subjectType={}, limit={}",
                    subject.startsWith("user:") ? "member" : "guest", limit);
            throw new LimitExceededException(limit);
        }
        CONSUMED.set(Boolean.TRUE);
    }

    // PLUS 이용권 기간이 남은 회원은 세지 않습니다. 회원 정보를 읽지 못하면 무료 회원처럼 셉니다.
    private boolean isPlusMember(String subject) {
        if (!subject.startsWith("user:") || userRepository == null) {
            return false;
        }
        try {
            long userId = Long.parseLong(subject.substring("user:".length()));
            return userRepository.findById(userId).map(user -> user.hasActivePlus(LocalDateTime.now(clock))).orElse(false);
        } catch (RuntimeException e) {
            return false;
        }
    }

    static String limitReachedReply(int limit) {
        return "오늘 새 요리 찾기(하루 " + limit + "회)를 모두 사용했어요. 이미 찾아 둔 요리와 저장된 레시피는 계속 물어볼 수 있고, "
                + "새 요리 찾기는 내일 다시 할 수 있어요.";
    }

    /** 오늘 새 요리 찾기 횟수를 다 쓴 경우입니다. */
    static final class LimitExceededException extends RuntimeException {
        private final int limit;

        LimitExceededException(int limit) {
            super("new dish search daily limit reached");
            this.limit = limit;
        }

        int limit() {
            return limit;
        }
    }
}
