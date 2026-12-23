package com.salus.healthytable.controller;

import com.salus.healthytable.domain.MealLog;
import com.salus.healthytable.domain.User;
import com.salus.healthytable.dto.MealLogDTO;
import com.salus.healthytable.dto.MealSnackDto;
import com.salus.healthytable.repository.UserRepository;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.ConsentService;
import com.salus.healthytable.service.MealLogService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@link MealLogController} 테스트입니다.
 */
class MealLogControllerTest {

    private final MealLogService mealLogService = mock(MealLogService.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final AuthenticatedUserProvider authenticatedUserProvider = mock(AuthenticatedUserProvider.class);
    private final ConsentService consentService = mock(ConsentService.class);
    private final MealLogController controller = new MealLogController(
            mealLogService,
            userRepository,
            authenticatedUserProvider,
            consentService);

    @Test
    void editingChecksConsentAndUsesTheSignedInMember() throws Exception {
        User current = user(1L);
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        when(userRepository.findById(1L)).thenReturn(Optional.of(current));
        MockMvcBuilders.standaloneSetup(controller).build()
                .perform(patch("/api/meallogs/meal").contentType("application/json").content("""
                        {"fromDate":"2026-07-03","fromSlot":"lunch","source":{"id":7,"version":4},
                         "toDate":"2026-07-04","toSlot":"dinner","name":"밥","servings":0.5}
                        """))
                .andExpect(status().isOk());
        verify(consentService).requireConsent(1L);
        verify(mealLogService).editMeal(eq(current), org.mockito.ArgumentMatchers.argThat(request ->
                request.source().version() == 4L && "dinner".equals(request.toSlot())));
    }

    @Test
    void deletingASlotUsesTheAuthenticatedMemberAndDoesNotRequireNewConsent() throws Exception {
        User user = user(1L);
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        when(userRepository.findById(1L)).thenReturn(Optional.of(user));

        MockMvcBuilders.standaloneSetup(controller).build()
                .perform(delete("/api/meallogs/2026-07-03/lunch"))
                .andExpect(status().isNoContent());

        verify(mealLogService).deleteMeal(user, LocalDate.of(2026, 7, 3), "lunch");
        verifyNoInteractions(consentService);
    }

    // 식단 조회는 현재 로그인 사용자의 기록을 반환해야 합니다.
    @Test
    void getMyMealLogsUsesCurrentUser() {
        User user = user(1L);
        MealLog mealLog = new MealLog();

        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        when(userRepository.findById(1L)).thenReturn(Optional.of(user));
        when(mealLogService.getMealLogs(user)).thenReturn(List.of(mealLog));

        ResponseEntity<List<MealLog>> response = controller.getMyMealLogs();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).containsExactly(mealLog);
        verify(mealLogService).getMealLogs(user);
    }

    // 식단 저장은 현재 사용자와 요청 DTO를 서비스에 넘겨야 합니다.
    @Test
    void saveMealLogUsesCurrentUserAndRequestDto() {
        User user = user(1L);
        MealLogDTO dto = new MealLogDTO();
        dto.setRecordDate(LocalDate.of(2026, 7, 3));
        dto.setBreakfast("오트밀");
        MealLog saved = new MealLog();

        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        when(userRepository.findById(1L)).thenReturn(Optional.of(user));
        when(mealLogService.saveOrUpdateMealLog(user, dto)).thenReturn(saved);

        ResponseEntity<MealLog> response = controller.saveMealLog(dto);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isSameAs(saved);
        verify(mealLogService).saveOrUpdateMealLog(user, dto);
    }

    // 월간 분석은 현재 사용자 기준으로 요청해야 합니다.
    @Test
    void getMonthlyAnalysisUsesCurrentUser() {
        User user = user(1L);

        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        when(userRepository.findById(1L)).thenReturn(Optional.of(user));
        when(mealLogService.getMonthlyAnalysis(user, 2026, 7)).thenReturn("분석 결과");

        ResponseEntity<String> response = controller.getMonthlyAnalysis(2026, 7);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isEqualTo("분석 결과");
        verify(mealLogService).getMonthlyAnalysis(user, 2026, 7);
    }

    // 토큰의 사용자가 DB에 없으면 404를 반환해야 합니다.
    @Test
    void currentUserMissingFromDatabaseReturnsNotFound() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(404L);
        when(userRepository.findById(404L)).thenReturn(Optional.empty());

        assertThatThrownBy(controller::getMyMealLogs)
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
                    assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(ex.getReason()).isEqualTo("사용자를 찾을 수 없습니다.");
                });

        verifyNoInteractions(mealLogService);
    }

    // 필수 동의(건강정보 포함)가 없으면 식단 저장과 월간 분석을 막습니다. 조회는 본인 열람이라 막지 않습니다.
    @Test
    void saveAndMonthlyAnalysisRequireConsent() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "동의 필요"))
                .when(consentService).requireConsent(1L);

        assertThatThrownBy(() -> controller.saveMealLog(new MealLogDTO()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> controller.getMonthlyAnalysis(2026, 11))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verifyNoInteractions(mealLogService);
    }

    @Test
    void snackItemRoutesUseTheAuthenticatedMemberAndBodies() throws Exception {
        User user = user(1L);
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        when(userRepository.findById(1L)).thenReturn(Optional.of(user));
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        LocalDate day = LocalDate.of(2026, 12, 19);

        mvc.perform(post("/api/meallogs/2026-12-19/snacks").contentType("application/json")
                        .content("{\"name\":\"귤\",\"requestId\":\"req-00000001\"}"))
                .andExpect(status().isOk());
        verify(mealLogService).addSnack(user, day, new MealSnackDto.AddRequest("귤", "req-00000001"));

        mvc.perform(patch("/api/meallogs/2026-12-19/snacks/2").contentType("application/json")
                        .content("{\"name\":\"한라봉\",\"expectedId\":\"a\",\"expectedName\":\"귤\"}"))
                .andExpect(status().isOk());
        verify(mealLogService).updateSnack(user, day, 2, new MealSnackDto.ChangeRequest("한라봉", "a", "귤", null));
        verify(consentService, org.mockito.Mockito.times(2)).requireConsent(1L);

        mvc.perform(delete("/api/meallogs/2026-12-19/snacks/0").contentType("application/json")
                        .content("{\"expectedName\":\"귤\",\"expectedSnacks\":\"[\\\"귤\\\"]\"}"))
                .andExpect(status().isNoContent());
        verify(mealLogService).deleteSnack(user, day, 0, new MealSnackDto.ChangeRequest(null, null, "귤", "[\"귤\"]"));
        // 삭제는 기존 끼니 삭제처럼 새 동의를 요구하지 않습니다.
        verify(consentService, org.mockito.Mockito.times(2)).requireConsent(1L);
    }

    @Test
    void addingOrRenamingASnackRequiresConsent() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(consentService).requireConsent(1L);

        assertThatThrownBy(() -> controller.addSnack(LocalDate.of(2026, 12, 19), new MealSnackDto.AddRequest("귤", "req-00000001")))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> controller.updateSnack(LocalDate.of(2026, 12, 19), 0, new MealSnackDto.ChangeRequest("떡", "a", "귤", null)))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(mealLogService);
    }

    private User user(Long id) {
        User user = new User();
        user.setId(id);
        return user;
    }
}
