package com.salus.healthytable.service.recipeagent;

import com.salus.healthytable.domain.User;
import com.salus.healthytable.domain.UserGrade;
import com.salus.healthytable.dto.SearchUsageDto;
import com.salus.healthytable.repository.UserRepository;
import com.salus.healthytable.service.SearchEngine;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NewDishSearchQuotaTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final UserRepository users = mock(UserRepository.class);
    private final NewDishSearchQuota quota = new NewDishSearchQuota(redis, users, null, 5, 3);

    NewDishSearchQuotaTest() {
        when(users.findById(any())).thenReturn(Optional.empty());
    }

    // 무료 회원은 하루 5회, 게스트는 하루 3회까지 허용합니다.
    @Test
    void freeMembersAndGuestsHaveDailyLimits() throws Exception {
        when(redis.execute(any(), anyList(), eq("5"), eq("172800"))).thenReturn(1L, 0L);
        NewDishSearchQuota.bind("user:1", () -> { quota.consumeForCurrentRequest(); return null; });
        assertThatThrownBy(() -> NewDishSearchQuota.bind("user:1", () -> { quota.consumeForCurrentRequest(); return null; }))
                .isInstanceOf(NewDishSearchQuota.LimitExceededException.class)
                .satisfies(e -> assertThat(((NewDishSearchQuota.LimitExceededException) e).limit()).isEqualTo(5));
        when(redis.execute(any(), anyList(), eq("3"), eq("172800"))).thenReturn(0L);
        assertThatThrownBy(() -> NewDishSearchQuota.bind("guest:1.2.3.4", () -> { quota.consumeForCurrentRequest(); return null; }))
                .satisfies(e -> assertThat(((NewDishSearchQuota.LimitExceededException) e).limit()).isEqualTo(3));
    }

    @Test
    void differentGuestClientsCanEachUseTheirThreeSearches() throws Exception {
        Map<String, Long> usage = new HashMap<>();
        when(redis.execute(any(), anyList(), eq("3"), eq("172800"))).thenAnswer(call -> {
            String key = call.<List<String>>getArgument(1).get(0);
            long used = usage.getOrDefault(key, 0L);
            if (used == 3) {
                return 0L;
            }
            usage.put(key, used + 1);
            return 1L;
        });
        String first = "guest-client:0123456789abcdef0123456789abcdef";
        String second = "guest-client:fedcba9876543210fedcba9876543210";

        for (String guest : List.of(first, second)) {
            for (int count = 0; count < 3; count++) {
                NewDishSearchQuota.bind(guest, () -> {
                    quota.consumeForCurrentRequest();
                    return null;
                });
            }
            assertThatThrownBy(() -> NewDishSearchQuota.bind(guest, () -> {
                quota.consumeForCurrentRequest();
                return null;
            })).isInstanceOf(NewDishSearchQuota.LimitExceededException.class);
        }
        assertThat(usage.values()).containsExactlyInAnyOrder(3L, 3L);
    }

    @Test
    void resetsTheDateKeyAtKoreanMidnight() throws Exception {
        String guest = "guest-client:0123456789abcdef0123456789abcdef";
        for (String time : List.of("2026-12-01T14:59:59Z", "2026-12-01T15:00:00Z")) {
            var timedQuota = new NewDishSearchQuota(redis, users, Clock.fixed(Instant.parse(time), ZoneOffset.UTC), 5, 3);
            NewDishSearchQuota.bind(guest, () -> { timedQuota.consumeForCurrentRequest(); return null; });
        }
        verify(redis).execute(any(),
                eq(List.of("salus:new-dish-search:2026-12-01:" + guest)), eq("3"), eq("172800"));
        verify(redis).execute(any(),
                eq(List.of("salus:new-dish-search:2026-12-02:" + guest)), eq("3"), eq("172800"));
    }

    // PLUS 회원과 요청자 키가 없는 호출(평가·내부)은 세지 않습니다.
    @Test
    void plusMembersAndUnboundCallsAreNotCounted() throws Exception {
        User plus = new User();
        plus.setGrade(UserGrade.PLUS);
        plus.setPlusExpiresAt(java.time.LocalDateTime.now().plusDays(10));
        when(users.findById(7L)).thenReturn(Optional.of(plus));

        NewDishSearchQuota.bind("user:7", () -> { quota.consumeForCurrentRequest(); return null; });
        quota.consumeForCurrentRequest();
        NewDishSearchQuota.bind(null, () -> { quota.consumeForCurrentRequest(); return null; });

        verify(redis, never()).execute(any(), anyList(), anyString(), anyString());
    }

    // 한 질문에서 대안 레시피를 다시 찾아도 한 번만 셉니다.
    @Test
    void countsOncePerQuestion() throws Exception {
        when(redis.execute(any(), anyList(), anyString(), anyString())).thenReturn(1L);
        NewDishSearchQuota.bind("user:1", () -> {
            quota.consumeForCurrentRequest();
            quota.consumeForCurrentRequest();
            return null;
        });
        NewDishSearchQuota.bind("user:1", () -> { quota.consumeForCurrentRequest(); return null; });
        verify(redis, times(2)).execute(any(), anyList(), anyString(), anyString());
    }

    // 비용 제한이므로 Redis를 읽지 못하면 막지 않습니다.
    @Test
    void redisFailureAllowsSearch() throws Exception {
        when(redis.execute(any(), anyList(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("redis down"));
        NewDishSearchQuota.bind("user:1", () -> { quota.consumeForCurrentRequest(); return null; });
        NewDishSearchQuota.bind("user:1", () -> {
            new NewDishSearchQuota((StringRedisTemplate) null, users, null, 5, 3).consumeForCurrentRequest();
            return null;
        });
    }

    // 찾아 둔 요리(저장 근거)는 세지 않고, 새로 찾을 때 횟수를 다 썼으면 웹 검색을 하지 않습니다.
    @Test
    void compositeCountsOnlyNewWebSearches() throws Exception {
        InternalRecipeSourceDiscoveryAdapter internal = mock(InternalRecipeSourceDiscoveryAdapter.class);
        YouTubeRecipeSourceDiscoveryAdapter youtube = mock(YouTubeRecipeSourceDiscoveryAdapter.class);
        WebRecipeSearchPort search = mock(WebRecipeSearchPort.class);
        WebRecipeSourceStore store = mock(WebRecipeSourceStore.class);
        when(internal.search(any(), any())).thenReturn(List.of());
        CompositeRecipeSourceDiscoveryAdapter composite = new CompositeRecipeSourceDiscoveryAdapter(
                internal, search, mock(StructuredRecipePageAdapter.class), new InMemoryRecipeSourceCache(), youtube,
                store, mock(RecipeStepSummarizer.class));
        ReflectionTestUtils.setField(composite, "webSourceEnabled", true);
        composite.setNewDishSearchQuota(quota);
        RecipeResearchPlan plan = new RecipeResearchPlan(
                "두쫀쿠", "", RecipeRequestMode.CREATE, false, true, List.of("두쫀쿠 레시피"), 3, 5);

        when(store.findFreshWithSupporting(anyString())).thenReturn(List.of(new RecipeSourceDocument(
                "web-store:1", RecipeSourceType.GENERAL_WEB, "두쫀쿠", "", "https://cookpick.kr/a", "title: 두쫀쿠",
                null, 0.8)));
        NewDishSearchQuota.bind("user:1", () -> composite.search(plan, UserRecipeContext.empty(1L)));
        verify(redis, never()).execute(any(), anyList(), anyString(), anyString());

        when(store.findFreshWithSupporting(anyString())).thenReturn(List.of());
        when(redis.execute(any(), anyList(), anyString(), anyString())).thenReturn(0L);
        assertThatThrownBy(() -> NewDishSearchQuota.bind("user:1", () -> composite.search(plan, UserRecipeContext.empty(1L))))
                .isInstanceOf(NewDishSearchQuota.LimitExceededException.class);
        verify(search, never()).search(anyList(), anyInt());
        verify(youtube, never()).search(any(), any());
    }

    // 검색 엔진이 모두 실패하면 차감한 횟수를 돌려주고, 결과가 0건인 정상 검색은 돌려주지 않습니다.
    @Test
    void failedSearchReturnsTheCountButAnEmptyResultDoesNot() throws Exception {
        InternalRecipeSourceDiscoveryAdapter internal = mock(InternalRecipeSourceDiscoveryAdapter.class);
        WebRecipeSearchPort search = mock(WebRecipeSearchPort.class);
        WebRecipeSourceStore store = mock(WebRecipeSourceStore.class);
        when(internal.search(any(), any())).thenReturn(List.of());
        when(store.findFreshWithSupporting(anyString())).thenReturn(List.of());
        CompositeRecipeSourceDiscoveryAdapter composite = new CompositeRecipeSourceDiscoveryAdapter(
                internal, search, mock(StructuredRecipePageAdapter.class), new InMemoryRecipeSourceCache(),
                mock(YouTubeRecipeSourceDiscoveryAdapter.class), store, mock(RecipeStepSummarizer.class));
        ReflectionTestUtils.setField(composite, "webSourceEnabled", true);
        composite.setNewDishSearchQuota(new NewDishSearchQuota(redis, users,
                Clock.fixed(Instant.parse("2026-12-27T03:00:00Z"), ZoneOffset.UTC), 5, 3));
        RecipeResearchPlan plan = new RecipeResearchPlan(
                "두쫀쿠", "", RecipeRequestMode.CREATE, false, true, List.of("두쫀쿠 레시피"), 3, 5);
        List<String> key = List.of("salus:new-dish-search:2026-12-27:user:1");
        when(redis.execute(any(), eq(key), eq("5"), eq("172800"))).thenReturn(1L);

        when(search.search(anyList(), anyInt())).thenReturn(List.of());
        NewDishSearchQuota.bind("user:1", () -> composite.search(plan, UserRecipeContext.empty(1L)));
        verify(redis, never()).execute(any(), eq(key));

        when(search.search(anyList(), anyInt())).thenThrow(new WebSearchUnavailableException());
        assertThat(NewDishSearchQuota.bind("user:1", () -> composite.search(plan, UserRecipeContext.empty(1L)))).isEmpty();
        verify(redis).execute(any(), eq(key));

        // 같은 질문에서 앞선 검색이 성공했으면 뒤이은 검색이 실패해도 돌려주지 않습니다.
        org.mockito.Mockito.doReturn(List.of()).doThrow(new WebSearchUnavailableException())
                .when(search).search(anyList(), anyInt());
        NewDishSearchQuota.bind("user:1", () -> {
            composite.search(plan, UserRecipeContext.empty(1L));
            return composite.search(plan, UserRecipeContext.empty(1L));
        });
        verify(redis, times(1)).execute(any(), eq(key));
    }

    // 앞선 검색에서 유튜브로 찾았으면, 웹 엔진과 뒤이은 검색이 모두 실패해도 횟수를 돌려주지 않습니다.
    @Test
    void youtubeResultKeepsTheCountWhenLaterSearchFails() throws Exception {
        InternalRecipeSourceDiscoveryAdapter internal = mock(InternalRecipeSourceDiscoveryAdapter.class);
        YouTubeRecipeSourceDiscoveryAdapter youtube = mock(YouTubeRecipeSourceDiscoveryAdapter.class);
        WebRecipeSearchPort search = mock(WebRecipeSearchPort.class);
        WebRecipeSourceStore store = mock(WebRecipeSourceStore.class);
        when(internal.search(any(), any())).thenReturn(List.of());
        when(store.findFreshWithSupporting(anyString())).thenReturn(List.of());
        CompositeRecipeSourceDiscoveryAdapter composite = new CompositeRecipeSourceDiscoveryAdapter(
                internal, search, mock(StructuredRecipePageAdapter.class), new InMemoryRecipeSourceCache(),
                youtube, store, mock(RecipeStepSummarizer.class));
        ReflectionTestUtils.setField(composite, "webSourceEnabled", true);
        composite.setNewDishSearchQuota(new NewDishSearchQuota(redis, users,
                Clock.fixed(Instant.parse("2026-12-27T03:00:00Z"), ZoneOffset.UTC), 5, 3));
        RecipeResearchPlan plan = new RecipeResearchPlan(
                "두쫀쿠", "", RecipeRequestMode.CREATE, false, true, List.of("두쫀쿠 레시피"), 3, 5);
        List<String> key = List.of("salus:new-dish-search:2026-12-27:user:1");
        when(redis.execute(any(), eq(key), eq("5"), eq("172800"))).thenReturn(1L);
        when(search.search(anyList(), anyInt())).thenThrow(new WebSearchUnavailableException());
        when(youtube.search(any(), any())).thenReturn(List.of(new RecipeSourceDocument(
                "youtube:1", RecipeSourceType.YOUTUBE_DESCRIPTION, "두쫀쿠 만들기", "", "https://www.youtube.com/watch?v=a", "title: 두쫀쿠",
                null, 0.8))).thenReturn(List.of());

        NewDishSearchQuota.bind("user:1", () -> {
            assertThat(composite.search(plan, UserRecipeContext.empty(1L))).hasSize(1);
            return composite.search(plan, UserRecipeContext.empty(1L));
        });

        verify(youtube, times(2)).search(any(), any());
        verify(redis, never()).execute(any(), eq(key));
    }

    @Test
    @SuppressWarnings("unchecked")
    void usageShowsRemainingSearchesWithoutGuessing() {
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        var timed = new NewDishSearchQuota(redis, users,
                Clock.fixed(Instant.parse("2026-12-27T15:30:00Z"), ZoneOffset.UTC), 5, 3);
        var midnight = java.time.LocalDateTime.of(2026, 12, 29, 0, 0);

        assertThat(timed.usage("user:1")).isEqualTo(SearchUsageDto.counted(5, 0, midnight));
        when(values.get("salus:new-dish-search:2026-12-28:guest:1.2.3.4")).thenReturn("3");
        assertThat(timed.usage("guest:1.2.3.4").remaining()).isZero();

        // 한도를 낮춘 날에는 쓴 횟수가 한도보다 클 수 있고, 음수처럼 있을 수 없는 값은 확인 안 됨입니다.
        when(values.get("salus:new-dish-search:2026-12-28:user:2")).thenReturn("9");
        assertThat(timed.usage("user:2")).isEqualTo(SearchUsageDto.counted(5, 9, midnight));
        assertThat(timed.usage("user:2").remaining()).isZero();
        for (String broken : List.of("-1", "x")) {
            when(values.get("salus:new-dish-search:2026-12-28:user:3")).thenReturn(broken);
            assertThat(timed.usage("user:3")).isEqualTo(SearchUsageDto.unknown(5, midnight));
        }

        when(values.get(anyString())).thenThrow(new IllegalStateException("redis down"));
        assertThat(timed.usage("user:1")).isEqualTo(SearchUsageDto.unknown(5, midnight));

        User plus = new User();
        plus.setGrade(UserGrade.PLUS);
        plus.setPlusExpiresAt(java.time.LocalDateTime.of(2027, 1, 5, 0, 0));
        when(users.findById(7L)).thenReturn(Optional.of(plus));
        assertThat(timed.usage("user:7").unlimited()).isTrue();

        // 이용권이 끝난 순간이나 환불로 등급이 돌아간 직후에는 바로 무료 한도로 셉니다(등급·만료 시각을 요청마다 다시 읽음).
        doReturn("2").when(values).get("salus:new-dish-search:2026-12-28:user:7");
        plus.setPlusExpiresAt(java.time.LocalDateTime.of(2026, 12, 27, 15, 30));
        assertThat(timed.usage("user:7")).isEqualTo(SearchUsageDto.counted(5, 2, midnight));
        plus.setPlusExpiresAt(java.time.LocalDateTime.of(2027, 1, 5, 0, 0));
        plus.setGrade(UserGrade.BASIC);
        assertThat(timed.usage("user:7")).isEqualTo(SearchUsageDto.counted(5, 2, midnight));
    }

    // 엔진 오류만 있으면 "검색 못 함"이고, 하나라도 답했으면 결과 0건도 정상 검색입니다.
    @Test
    void searchAdapterSeparatesEngineFailureFromNoResults() {
        SearchEngine engine = mock(SearchEngine.class);
        var adapter = new SearchEngineWebRecipeSearchAdapter(engine);
        var failed = new SearchEngine.SearchResponse(SearchEngine.SearchStatus.FAILED, List.of(), "test");
        var empty = new SearchEngine.SearchResponse(SearchEngine.SearchStatus.EMPTY, List.of(), "test");
        when(engine.search(anyString())).thenReturn(Mono.just(failed), Mono.error(new IllegalStateException("down")));
        assertThatThrownBy(() -> adapter.search(List.of("김치찌개 레시피", "김치찌개 만드는 법"), 6))
                .isInstanceOf(WebSearchUnavailableException.class);

        when(engine.search(anyString())).thenReturn(Mono.just(failed), Mono.just(empty));
        assertThat(adapter.search(List.of("김치찌개 레시피", "김치찌개 만드는 법"), 6)).isEmpty();
    }
}
