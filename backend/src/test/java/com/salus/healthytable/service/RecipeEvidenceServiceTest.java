package com.salus.healthytable.service;

import com.salus.healthytable.domain.SearchCache;
import com.salus.healthytable.repository.RecipeRepository;
import com.salus.healthytable.repository.SearchCacheRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link RecipeEvidenceService} 테스트입니다. negative cache(근거 없음 캐시) 저장 규칙을 확인합니다.
 */
class RecipeEvidenceServiceTest {

    private SearchCacheRepository searchCacheRepository;
    private SearchEngine searchEngine;
    private MfdsRecipeSearchClient mfdsRecipeSearchClient;
    private RecipeEvidenceService service;

    @BeforeEach
    void setUp() {
        searchCacheRepository = mock(SearchCacheRepository.class);
        searchEngine = mock(SearchEngine.class);
        mfdsRecipeSearchClient = mock(MfdsRecipeSearchClient.class);
        service = new RecipeEvidenceService(
                mock(RecipeRepository.class),
                searchCacheRepository,
                searchEngine,
                mfdsRecipeSearchClient,
                new ChatRequestParser(),
                new RecipeResponseSanitizer(),
                Clock.fixed(Instant.parse("2026-08-18T00:00:00Z"), ZoneOffset.UTC));
        ReflectionTestUtils.setField(service, "negativeCacheDays", 7);
        when(searchCacheRepository.findByQuery("미등록요리")).thenReturn(Optional.empty());
        when(mfdsRecipeSearchClient.search("미등록요리")).thenReturn(Mono.just(response(
                SearchEngine.SearchStatus.EMPTY,
                "official")));
    }

    // 검색 결과가 비어 있으면 "근거 없음" 캐시를 저장해야 합니다.
    @Test
    void emptySearchWritesNegativeCache() {
        when(searchEngine.search("미등록요리")).thenReturn(Mono.just(response(
                SearchEngine.SearchStatus.EMPTY,
                "web")));

        RecipeEvidenceService.RagData result = service.resolve(
                "미등록요리", List.of(), "RECIPE_REQUEST").block();

        assertThat(result).isNotNull();
        assertThat(result.status()).isEqualTo(SearchEngine.SearchStatus.EMPTY);
        verify(searchCacheRepository).deleteByQuery("미등록요리");
        verify(searchCacheRepository).save(any(SearchCache.class));
    }

    // 검색 호출이 실패한 경우는 일시 장애일 수 있으므로 FAILED로 유지하고 캐시를 남기지 않아야 합니다.
    @Test
    void failedSearchRemainsFailedAndDoesNotPoisonNegativeCache() {
        when(searchEngine.search("미등록요리")).thenReturn(Mono.just(response(
                SearchEngine.SearchStatus.FAILED,
                "web")));

        RecipeEvidenceService.RagData result = service.resolve(
                "미등록요리", List.of(), "RECIPE_REQUEST").block();

        assertThat(result).isNotNull();
        assertThat(result.status()).isEqualTo(SearchEngine.SearchStatus.FAILED);
        verify(searchCacheRepository, never()).deleteByQuery("미등록요리");
        verify(searchCacheRepository, never()).save(any(SearchCache.class));
    }

    // 건강 상태가 섞인 요청 제목은 식약처·웹 검색에 보내지 않고 근거 없음으로 처리하며, 근거 없음 캐시도 남기지 않습니다.
    @Test
    void sensitiveTitleIsNotSentToExternalSearch() {
        RecipeEvidenceService.RagData result = service.resolve(
                "당뇨 있는데 먹을 국", List.of(), "RECIPE_REQUEST").block();

        assertThat(result).isNotNull();
        assertThat(result.status()).isEqualTo(SearchEngine.SearchStatus.EMPTY);
        assertThat(result.source()).isEqualTo("query-blocked");
        org.mockito.Mockito.verifyNoInteractions(searchEngine, mfdsRecipeSearchClient);
        verify(searchCacheRepository, never()).save(any(SearchCache.class));
    }

    // 등록한 복용 약 이름이 섞인 제목도 레거시 경로에서 식약처·웹 검색으로 나가지 않습니다.
    @Test
    void registeredMedicationInTitleIsNotSentToExternalSearch() {
        RecipeEvidenceService.RagData result = service.resolve(
                "와 파린 나물무침", List.of(), "RECIPE_REQUEST", List.of("와파린")).block();

        assertThat(result).isNotNull();
        assertThat(result.source()).isEqualTo("query-blocked");
        org.mockito.Mockito.verifyNoInteractions(searchEngine, mfdsRecipeSearchClient);
    }

    private SearchEngine.SearchResponse response(SearchEngine.SearchStatus status, String source) {
        return new SearchEngine.SearchResponse(status, List.of(), source);
    }
}
