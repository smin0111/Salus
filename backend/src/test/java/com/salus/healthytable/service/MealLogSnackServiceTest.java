package com.salus.healthytable.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.salus.healthytable.domain.MealLog;
import com.salus.healthytable.domain.User;
import com.salus.healthytable.dto.MealLogDTO;
import com.salus.healthytable.dto.MealSnackDto;
import com.salus.healthytable.repository.MealLogRepository;
import com.salus.healthytable.repository.RetiredSnackRequestRepository;
import com.salus.healthytable.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 간식 항목 단위 추가·수정·삭제({@link MealLogService#addSnack}, updateSnack, deleteSnack) 테스트입니다.
 */
class MealLogSnackServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final LocalDate DAY = LocalDate.of(2026, 12, 19);

    private final MealLogRepository mealLogRepository = mock(MealLogRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final MealLogService service = new MealLogService(mealLogRepository, userRepository,
            mock(RetiredSnackRequestRepository.class), mock(GeminiService.class),
            new MonthlyAnalysisGuard(java.time.Clock.fixed(java.time.Instant.parse("2026-12-19T00:00:00Z"), java.time.ZoneOffset.UTC)));
    private final User user = user();

    @BeforeEach
    void setUp() {
        when(userRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(user));
        when(mealLogRepository.save(any(MealLog.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void addSnackAppendsItemWithIdAndKeepsLegacyItemsAndOtherMeals() throws Exception {
        MealLog log = existing("[\"사과\",{\"name\":\"배\",\"kcal\":50}]");
        log.setBreakfast("토스트");
        log.setMealDetails("{\"breakfast\":{\"fullText\":\"상세\"}}");

        MealLog saved = service.addSnack(user, DAY, new MealSnackDto.AddRequest("  요거트  ", "req-00000001"));

        JsonNode items = JSON.readTree(saved.getSnacks());
        assertThat(items).hasSize(3);
        assertThat(items.get(0).asText()).isEqualTo("사과");
        assertThat(items.get(1).get("kcal").asInt()).isEqualTo(50);
        assertThat(items.get(2).get("name").asText()).isEqualTo("요거트");
        assertThat(items.get(2).get("id").asText()).isNotBlank();
        assertThat(items.get(2).get("requestId").asText()).isEqualTo("req-00000001");
        assertThat(saved.getBreakfast()).isEqualTo("토스트");
        assertThat(saved.getMealDetails()).contains("상세");
    }

    @Test
    void addSnackCreatesTheDayWhenThereIsNoRecord() throws Exception {
        when(mealLogRepository.findByUserAndRecordDate(user, DAY)).thenReturn(Optional.empty());

        MealLog saved = service.addSnack(user, DAY, new MealSnackDto.AddRequest("귤", "req-00000001"));

        assertThat(saved.getUser()).isSameAs(user);
        assertThat(saved.getRecordDate()).isEqualTo(DAY);
        assertThat(JSON.readTree(saved.getSnacks()).get(0).get("name").asText()).isEqualTo("귤");
    }

    // 응답이 끊겨 같은 요청을 다시 보내도 한 번만 추가됩니다.
    @Test
    void addSnackWithTheSameRequestIdIsIdempotent() throws Exception {
        MealLog log = existing(null);
        service.addSnack(user, DAY, new MealSnackDto.AddRequest("귤", "req-00000001"));
        service.addSnack(user, DAY, new MealSnackDto.AddRequest("귤", "req-00000001"));

        assertThat(JSON.readTree(log.getSnacks())).hasSize(1);
        verify(mealLogRepository, times(1)).save(log);
    }

    @Test
    void addSnackWithTheSameRequestIdButAnotherNameConflicts() {
        existing("[{\"id\":\"a\",\"requestId\":\"req-00000001\",\"name\":\"귤\"}]");

        assertConflict(() -> service.addSnack(user, DAY, new MealSnackDto.AddRequest("떡", "req-00000001")));
    }

    // 하루 최대 개수를 넘기면 막되, 이미 반영된 요청의 재전송은 성공으로 봅니다.
    @Test
    void addSnackLimitIsCheckedAfterTheIdempotentRetry() {
        StringBuilder items = new StringBuilder("[");
        for (int i = 0; i < 50; i++) {
            if (i > 0) items.append(',');
            items.append("{\"id\":\"id").append(i).append("\",\"requestId\":\"req-0000000").append(i).append("\",\"name\":\"간식\"}");
        }
        MealLog log = existing(items.append(']').toString());

        assertThat(service.addSnack(user, DAY, new MealSnackDto.AddRequest("간식", "req-00000003"))).isSameAs(log);
        assertThatThrownBy(() -> service.addSnack(user, DAY, new MealSnackDto.AddRequest("간식", "req-99999999")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("50개");
    }

    @Test
    void addSnackRejectsBlankNameAndMalformedRequestId() {
        assertThatThrownBy(() -> service.addSnack(user, DAY, new MealSnackDto.AddRequest("  ", "req-00000001")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.addSnack(user, DAY, new MealSnackDto.AddRequest("귤", "짧음")))
                .isInstanceOf(IllegalArgumentException.class);
        verify(userRepository, never()).findByIdForUpdate(1L);
    }

    // 저장된 간식을 배열로 읽을 수 없으면 덮어쓰지 않습니다.
    @Test
    void unreadableStoredSnacksAreNotOverwritten() {
        MealLog log = existing("{\"name\":\"귤\"}");

        assertConflict(() -> service.addSnack(user, DAY, new MealSnackDto.AddRequest("떡", "req-00000001")));
        assertThat(log.getSnacks()).isEqualTo("{\"name\":\"귤\"}");
        verify(mealLogRepository, never()).save(any());
    }

    @Test
    void updateSnackByIdRenamesOnlyThatItemAndKeepsItsOtherFields() throws Exception {
        existing("[\"사과\",{\"id\":\"a\",\"name\":\"귤\",\"kcal\":40},{\"id\":\"b\",\"name\":\"귤\"}]");

        MealLog saved = service.updateSnack(user, DAY, 1, change("한라봉", "a", "귤", null));

        JsonNode items = JSON.readTree(saved.getSnacks());
        assertThat(items.get(0).asText()).isEqualTo("사과");
        assertThat(items.get(1).get("name").asText()).isEqualTo("한라봉");
        assertThat(items.get(1).get("kcal").asInt()).isEqualTo(40);
        assertThat(items.get(2).get("name").asText()).isEqualTo("귤");
    }

    // 다른 창에서 이름을 바꿨거나 위치가 밀렸으면 409입니다.
    @Test
    void updateSnackByIdConflictsWhenNameOrPositionChanged() {
        existing("[{\"id\":\"a\",\"name\":\"한라봉\"},{\"id\":\"b\",\"name\":\"떡\"}]");

        assertConflict(() -> service.updateSnack(user, DAY, 0, change("귤", "a", "귤", null)));
        assertConflict(() -> service.updateSnack(user, DAY, 0, change("떡볶이", "b", "떡", null)));
        assertConflict(() -> service.updateSnack(user, DAY, 0, change("귤", "missing", "귤", null)));
    }

    @Test
    void updateLegacySnackNeedsTheWholeListAndGetsAnId() throws Exception {
        existing("[\"사과\",\"귤\"]");

        assertConflict(() -> service.updateSnack(user, DAY, 1, change("한라봉", null, "귤", "[\"귤\"]")));
        MealLog saved = service.updateSnack(user, DAY, 1, change("한라봉", null, "귤", "[\"사과\",\"귤\"]"));

        JsonNode items = JSON.readTree(saved.getSnacks());
        assertThat(items.get(0).asText()).isEqualTo("사과");
        assertThat(items.get(1).get("name").asText()).isEqualTo("한라봉");
        assertThat(items.get(1).get("id").asText()).isNotBlank();
    }

    @Test
    void deleteSnackByIdRemovesExactlyThatItemAmongSameNames() throws Exception {
        MealLog log = existing("[{\"id\":\"a\",\"name\":\"귤\"},{\"id\":\"b\",\"name\":\"귤\"},\"떡\"]");

        service.deleteSnack(user, DAY, 1, change(null, "b", "귤", null));

        JsonNode items = JSON.readTree(log.getSnacks());
        assertThat(items).hasSize(2);
        assertThat(items.get(0).get("id").asText()).isEqualTo("a");
        assertThat(items.get(1).asText()).isEqualTo("떡");
    }

    // 이미 지운 항목을 다시 지우는 요청(재시도)은 다른 항목을 건드리지 않고 성공합니다.
    @Test
    void deletingAnAlreadyRemovedIdIsANoOp() {
        MealLog log = existing("[{\"id\":\"a\",\"name\":\"귤\"}]");

        service.deleteSnack(user, DAY, 3, change(null, "gone", "떡", null));

        assertThat(log.getSnacks()).isEqualTo("[{\"id\":\"a\",\"name\":\"귤\"}]");
        when(mealLogRepository.findByUserAndRecordDate(user, DAY)).thenReturn(Optional.empty());
        service.deleteSnack(user, DAY, 0, change(null, "a", "귤", null));
    }

    // 같은 이름의 예전 항목 두 개 중 하나를 다른 창에서 먼저 지웠다면, 위치만 보고 다른 항목을 지우지 않습니다.
    @Test
    void legacyDuplicateDeletedInAnotherWindowConflicts() {
        MealLog log = existing("[\"귤\",\"떡\"]"); // 원래 ["귤","귤","떡"]에서 다른 창이 첫 번째 귤을 지움

        assertConflict(() -> service.deleteSnack(user, DAY, 1, change(null, null, "귤", "[\"귤\",\"귤\",\"떡\"]")));
        assertThat(log.getSnacks()).isEqualTo("[\"귤\",\"떡\"]");
    }

    @Test
    void deletingTheLastSnackClearsSnacksAndKeepsOtherMeals() {
        MealLog log = existing("[{\"id\":\"a\",\"name\":\"귤\"}]");
        log.setLunch("김밥");
        log.setMealDetails("{\"snacks\":{\"note\":\"x\"},\"lunch\":{\"fullText\":\"김밥\"}}");

        service.deleteSnack(user, DAY, 0, change(null, "a", "귤", null));

        assertThat(log.getSnacks()).isNull();
        assertThat(log.getLunch()).isEqualTo("김밥");
        assertThat(log.getMealDetails()).contains("lunch").doesNotContain("snacks");
        verify(mealLogRepository, never()).delete(any());
    }

    @Test
    void deletingTheOnlyRemainingRecordRemovesTheDay() {
        MealLog log = existing("[\"귤\"]");

        service.deleteSnack(user, DAY, 0, change(null, null, "귤", "[\"귤\"]"));

        verify(mealLogRepository).delete(log);
    }

    // 간식이 있는 날을 전체 저장 API로 통째로 덮어쓰지 않습니다. 비어 있는 날은 그대로 허용합니다.
    @Test
    void wholeDaySaveDoesNotOverwriteExistingSnacks() {
        MealLog log = existing("[{\"id\":\"a\",\"name\":\"귤\"}]");
        MealLogDTO dto = new MealLogDTO();
        dto.setRecordDate(DAY);
        dto.setSnacks("[\"떡\"]");

        assertConflict(() -> service.saveOrUpdateMealLog(user, dto));
        assertThat(log.getSnacks()).isEqualTo("[{\"id\":\"a\",\"name\":\"귤\"}]");

        log.setSnacks(null);
        assertThat(service.saveOrUpdateMealLog(user, dto).getSnacks()).isEqualTo("[\"떡\"]");
    }

    // 전체 저장으로 처음 받는 간식도 배열·최대 50개만 허용합니다(객체를 저장하면 이후 항목 변경이 모두 막힘).
    @Test
    void wholeDaySaveRejectsNonArrayOrTooManyInitialSnacks() {
        MealLog log = existing(null);
        MealLogDTO object = new MealLogDTO();
        object.setRecordDate(DAY);
        object.setSnacks("{\"name\":\"귤\"}");
        assertThatThrownBy(() -> service.saveOrUpdateMealLog(user, object)).isInstanceOf(IllegalArgumentException.class);

        MealLogDTO tooMany = new MealLogDTO();
        tooMany.setRecordDate(DAY);
        tooMany.setSnacks("[" + String.join(",", java.util.Collections.nCopies(51, "\"귤\"")) + "]");
        assertThatThrownBy(() -> service.saveOrUpdateMealLog(user, tooMany)).isInstanceOf(IllegalArgumentException.class);

        assertThat(log.getSnacks()).isNull();
        verify(mealLogRepository, never()).save(any());
    }

    // 전체 저장으로 서버 전용 id를 넣을 수 없고, 이미 id가 중복된 데이터는 항목 변경을 거부합니다.
    // (같은 id 두 개에서 첫 항목 삭제 후 같은 삭제를 재전송하면 두 번째 항목이 지워지는 문제 방지)
    @Test
    void duplicateIdsCannotBeSavedAndBlockItemChanges() {
        MealLog log = existing(null);
        MealLogDTO withIds = new MealLogDTO();
        withIds.setRecordDate(DAY);
        withIds.setSnacks("[{\"id\":\"a\",\"name\":\"귤\"},{\"id\":\"a\",\"name\":\"귤\"}]");
        assertThatThrownBy(() -> service.saveOrUpdateMealLog(user, withIds)).isInstanceOf(IllegalArgumentException.class);

        log.setSnacks("[{\"id\":\"a\",\"name\":\"귤\"},{\"id\":\"a\",\"name\":\"귤\"}]");
        assertConflict(() -> service.deleteSnack(user, DAY, 0, change(null, "a", "귤", null)));
        assertConflict(() -> service.addSnack(user, DAY, new MealSnackDto.AddRequest("떡", "req-00000001")));
        assertThat(log.getSnacks()).isEqualTo("[{\"id\":\"a\",\"name\":\"귤\"},{\"id\":\"a\",\"name\":\"귤\"}]");
    }

    // 이름 없는 간식(null, 빈 이름, name 없는 객체, 너무 긴 이름)은 화면에서 관리할 수 없으므로 전체 저장에서도 받지 않습니다.
    @Test
    void wholeDaySaveRejectsUnnamedOrTooLongSnackItems() {
        MealLog log = existing(null);
        for (String snacks : List.of("[null]", "[\"  \"]", "[{\"kcal\":10}]", "[{\"name\":3}]", "[1]",
                "[\"" + "가".repeat(256) + "\"]")) {
            MealLogDTO dto = new MealLogDTO();
            dto.setRecordDate(DAY);
            dto.setSnacks(snacks);
            assertThatThrownBy(() -> service.saveOrUpdateMealLog(user, dto)).as(snacks).isInstanceOf(IllegalArgumentException.class);
        }
        MealLogDTO ok = new MealLogDTO();
        ok.setRecordDate(DAY);
        ok.setSnacks("[\"사과\",{\"name\":\"배\",\"kcal\":50}]");
        assertThat(service.saveOrUpdateMealLog(user, ok).getSnacks()).contains("사과");
        assertThat(log.getSnacks()).contains("배");
    }

    // GPT 지적 P1: 예전 형식 같은 이름 두 개 중 하나를 다른 창이 지우고 같은 이름을 새로 넣으면 이름 목록은 같아도
    // 남은 항목이 다릅니다. 목록 전체를 비교하므로 수정·삭제 모두 409이고 원본은 그대로입니다.
    @Test
    void legacySameNameDeletedAndReAddedInAnotherWindowConflicts() {
        String seen = "[{\"name\":\"귤\",\"kcal\":30},{\"name\":\"귤\",\"kcal\":50}]";
        String now = "[{\"name\":\"귤\",\"kcal\":50},{\"id\":\"new\",\"requestId\":\"req-00000009\",\"name\":\"귤\"}]";
        MealLog log = existing(now);

        assertConflict(() -> service.deleteSnack(user, DAY, 0, change(null, null, "귤", seen)));
        assertConflict(() -> service.updateSnack(user, DAY, 0, change("한라봉", null, "귤", seen)));
        assertThat(log.getSnacks()).isEqualTo(now);

        // 최신 목록을 보고 다시 고르면 정상 처리됩니다(공백·순서 없는 JSON 표기 차이는 같은 목록으로 봅니다).
        service.deleteSnack(user, DAY, 0, change(null, null, "귤",
                "[ {\"kcal\":50, \"name\":\"귤\"}, {\"id\":\"new\",\"requestId\":\"req-00000009\",\"name\":\"귤\"} ]"));
        assertThat(log.getSnacks()).doesNotContain("50").contains("new");
    }

    // 받은 원본 문자열을 그대로 보내면 50.0 같은 숫자 표기도 같은 목록으로 봅니다(재직렬화한 50은 다른 값으로 보고 409).
    @Test
    void legacyChangeUsesTheOriginalJsonText() {
        String stored = "[{\"name\":\"귤\",\"kcal\":50.0},\"떡\"]";
        MealLog log = existing(stored);

        assertConflict(() -> service.updateSnack(user, DAY, 1, change("인절미", null, "떡", "[{\"name\":\"귤\",\"kcal\":50},\"떡\"]")));
        MealLog saved = service.updateSnack(user, DAY, 1, change("인절미", null, "떡", stored));

        assertThat(saved.getSnacks()).contains("인절미").contains("50.0");
        assertThat(log).isSameAs(saved);
    }

    private MealLog existing(String snacks) {
        MealLog log = new MealLog();
        log.setUser(user);
        log.setRecordDate(DAY);
        log.setSnacks(snacks);
        when(mealLogRepository.findByUserAndRecordDate(user, DAY)).thenReturn(Optional.of(log));
        return log;
    }

    private static MealSnackDto.ChangeRequest change(String name, String expectedId, String expectedName, String expectedSnacks) {
        return new MealSnackDto.ChangeRequest(name, expectedId, expectedName, expectedSnacks);
    }

    private static void assertConflict(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    }

    private static User user() {
        User user = new User();
        user.setId(1L);
        return user;
    }
}
