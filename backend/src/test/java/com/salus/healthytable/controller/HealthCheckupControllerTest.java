package com.salus.healthytable.controller;

import com.salus.healthytable.domain.HealthCheckup;
import com.salus.healthytable.domain.User;
import com.salus.healthytable.repository.CheckupWeightGoalRepository;
import com.salus.healthytable.repository.RetiredCheckupRequestRepository;
import com.salus.healthytable.repository.UserRepository;
import com.salus.healthytable.service.CheckupHistoryService;
import com.salus.healthytable.dto.HealthCheckupAnalysisDTO;
import com.salus.healthytable.dto.HealthCheckupDTO;
import com.salus.healthytable.repository.HealthCheckupRepository;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.ConsentService;
import com.salus.healthytable.service.HealthCheckupAnalysisService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link HealthCheckupController} 테스트입니다.
 */
class HealthCheckupControllerTest {

    private static final String REQUEST_ID = "98f8fa04-46fb-433f-a01c-2fca11bb38d7";
    private final HealthCheckupRepository healthCheckupRepository = mock(HealthCheckupRepository.class);
    private final HealthCheckupAnalysisService analysisService = mock(HealthCheckupAnalysisService.class);
    private final AuthenticatedUserProvider authenticatedUserProvider = mock(AuthenticatedUserProvider.class);
    private final ConsentService consentService = mock(ConsentService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-07-05T15:30:00Z"), ZoneId.of("Asia/Seoul"));
    private final UserRepository users = mock(UserRepository.class);
    private final RetiredCheckupRequestRepository retired = mock(RetiredCheckupRequestRepository.class);
    private final CheckupWeightGoalRepository goals = mock(CheckupWeightGoalRepository.class);

    @org.junit.jupiter.api.BeforeEach
    void member() {
        when(users.findByIdForUpdate(7L)).thenReturn(Optional.of(new User()));
    }

    private final HealthCheckupController controller = new HealthCheckupController(
            healthCheckupRepository,
            analysisService,
            authenticatedUserProvider,
            consentService,
            clock, new CheckupHistoryService(healthCheckupRepository, users, retired, goals));

    @Test
    void submissionStatusIsUncachedAndUsesCurrentUserAndCanonicalRequestId() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(7L);
        when(healthCheckupRepository.existsByUserIdAndClientRequestId(7L, REQUEST_ID)).thenReturn(true);
        var response = controller.submissionStatus(REQUEST_ID.toUpperCase(Locale.ROOT));

        assertThat(response.getBody()).isEqualTo(new HealthCheckupController.SubmissionStatus(true));
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        when(authenticatedUserProvider.requireUserId()).thenReturn(8L);
        assertThat(controller.submissionStatus(REQUEST_ID).getBody())
                .isEqualTo(new HealthCheckupController.SubmissionStatus(false));
        assertThatThrownBy(() -> controller.submissionStatus("invalid")).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(analysisService);
    }

    // 검진 저장 시 현재 사용자로 저장하고, BMI가 없으면 키/몸무게로 계산해야 합니다.
    @Test
    void saveCheckupUsesCurrentUserAndCalculatesBmi() {
        HealthCheckupDTO dto = validDto();
        dto.setHeight(170.0);
        dto.setWeight(68.0);
        dto.setBmi(null);

        when(authenticatedUserProvider.requireUserId()).thenReturn(7L);
        when(healthCheckupRepository.save(any(HealthCheckup.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ResponseEntity<HealthCheckup> response = controller.saveCheckup(dto, null);

        ArgumentCaptor<HealthCheckup> captor = ArgumentCaptor.forClass(HealthCheckup.class);
        verify(healthCheckupRepository).save(captor.capture());
        HealthCheckup saved = captor.getValue();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isSameAs(saved);
        assertThat(saved.getUserId()).isEqualTo(7L);
        assertThat(saved.getCheckupDate()).isEqualTo(dto.getCheckupDate());
        assertThat(saved.getBmi()).isEqualTo(23.5);
    }

    @Test
    void duplicateInsertReturnsTheConcurrentWinnersRecord() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(7L);
        var stored = new HealthCheckup();
        stored.setId(12L);
        stored.setUserId(7L);
        stored.setCheckupDate(validDto().getCheckupDate());
        stored.setHeight(170.0);
        stored.setWeight(68.0);
        stored.setBmi(23.5);
        stored.setSystolicBp(120);
        stored.setDiastolicBp(80);
        stored.setFastingGlucose(90);
        when(healthCheckupRepository.findByUserIdAndClientRequestId(7L, REQUEST_ID))
                .thenReturn(Optional.empty(), Optional.of(stored));
        when(healthCheckupRepository.save(any(HealthCheckup.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));

        assertThat(controller.saveCheckup(validDto(), REQUEST_ID.toUpperCase(Locale.ROOT)).getBody())
                .isSameAs(stored);
        verify(consentService).requireConsent(7L);
    }

    @Test
    void sameRequestKeyWithDifferentMeasurementsIsRejected() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(7L);
        var stored = new HealthCheckup();
        stored.setCheckupDate(validDto().getCheckupDate());
        stored.setWeight(81.0);
        when(healthCheckupRepository.findByUserIdAndClientRequestId(7L, REQUEST_ID)).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> controller.saveCheckup(validDto(), REQUEST_ID))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        verify(healthCheckupRepository, never()).save(any(HealthCheckup.class));
    }

    @Test
    void invalidRequestKeyIsRejectedBeforeReadingOrSavingRecords() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(7L);

        assertThatThrownBy(() -> controller.saveCheckup(validDto(), "invalid"))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(healthCheckupRepository);
    }

    // 검진일이 없으면 저장 전에 거부해야 합니다.
    @Test
    void saveCheckupRejectsMissingDateBeforeSaving() {
        HealthCheckupDTO dto = validDto();
        dto.setCheckupDate(null);
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);

        assertThatThrownBy(() -> controller.saveCheckup(dto, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("검진일을 입력해 주세요.");

        verifyNoInteractions(healthCheckupRepository, analysisService);
    }

    // 미래 검진일은 저장 전에 거부해야 합니다.
    @Test
    void saveCheckupRejectsFutureDateBeforeSaving() {
        HealthCheckupDTO dto = validDto();
        dto.setCheckupDate(LocalDate.of(2026, 7, 7));
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);

        assertThatThrownBy(() -> controller.saveCheckup(dto, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("검진일은 오늘 이후 날짜로 입력할 수 없습니다.");

        verifyNoInteractions(healthCheckupRepository, analysisService);
    }

    // 허용 범위를 벗어난 수치는 저장 전에 거부해야 합니다.
    @Test
    void saveCheckupRejectsOutOfRangeValueBeforeSaving() {
        HealthCheckupDTO dto = validDto();
        dto.setHeight(999.0);
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);

        assertThatThrownBy(() -> controller.saveCheckup(dto, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("키 값이 올바르지 않습니다.");

        verifyNoInteractions(healthCheckupRepository, analysisService);
    }

    // 최신 검진 조회는 현재 사용자의 기록만 읽어야 합니다.
    @Test
    void getLatestCheckupReadsOnlyCurrentUsersLatestCheckup() {
        HealthCheckup checkup = new HealthCheckup();
        checkup.setUserId(1L);

        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        when(healthCheckupRepository.findTopByUserIdOrderByCheckupDateDescIdDesc(1L))
                .thenReturn(Optional.of(checkup));

        ResponseEntity<HealthCheckup> response = controller.getLatestCheckup();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isSameAs(checkup);
        verify(healthCheckupRepository).findTopByUserIdOrderByCheckupDateDescIdDesc(1L);
    }

    // 최신 검진 분석은 현재 사용자의 최신 기록으로 수행해야 합니다.
    @Test
    void getLatestAnalysisAnalyzesCurrentUsersLatestCheckup() {
        HealthCheckup checkup = new HealthCheckup();
        HealthCheckupAnalysisDTO analysis = HealthCheckupAnalysisDTO.builder()
                .summary("분석 결과")
                .build();

        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        when(healthCheckupRepository.findTopByUserIdOrderByCheckupDateDescIdDesc(1L))
                .thenReturn(Optional.of(checkup));
        when(analysisService.analyzeForUser(1L, checkup)).thenReturn(analysis);

        ResponseEntity<HealthCheckupAnalysisDTO> response = controller.getLatestAnalysis();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isSameAs(analysis);
        verify(analysisService).analyzeForUser(1L, checkup);
    }

    // 검진 기록이 없으면 빈 분석 결과를 반환해야 합니다.
    @Test
    void getLatestAnalysisReturnsEmptyAnalysisWhenNoCheckupExists() {
        HealthCheckupAnalysisDTO empty = HealthCheckupAnalysisDTO.builder()
                .summary("등록된 건강검진 결과가 없습니다.")
                .build();

        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        when(healthCheckupRepository.findTopByUserIdOrderByCheckupDateDescIdDesc(1L))
                .thenReturn(Optional.empty());
        when(analysisService.emptyAnalysis()).thenReturn(empty);

        ResponseEntity<HealthCheckupAnalysisDTO> response = controller.getLatestAnalysis();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isSameAs(empty);
        verify(analysisService).emptyAnalysis();
    }

    @Test
    void correctionAndCreationRejectEmptyAndNonFiniteMeasurementsBeforeWriting() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(7L);
        var dto = new HealthCheckupDTO();
        dto.setCheckupDate(validDto().getCheckupDate());
        assertThatThrownBy(() -> controller.correct(3L, 0, dto)).isInstanceOf(IllegalArgumentException.class);
        dto.setHeight(Double.NaN);
        assertThatThrownBy(() -> controller.saveCheckup(dto, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.changeGoal(new HealthCheckupController.GoalChange(null, null, false)))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(healthCheckupRepository, goals);
    }

    @Test
    void requireConsentForCorrectionAndGoalBeforeWriting() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(7L);
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN))
                .when(consentService).requireConsent(7L);
        assertThatThrownBy(() -> controller.correct(3L, 0, validDto())).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> controller.changeGoal(new HealthCheckupController.GoalChange(null, 66.0, false)))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(healthCheckupRepository, goals);
    }

    // 정상 범위 값으로 채운 검진 요청 DTO를 만듭니다.
    private HealthCheckupDTO validDto() {
        HealthCheckupDTO dto = new HealthCheckupDTO();
        dto.setCheckupDate(LocalDate.of(2026, 7, 5));
        dto.setHeight(170.0);
        dto.setWeight(68.0);
        dto.setSystolicBp(120);
        dto.setDiastolicBp(80);
        dto.setFastingGlucose(90);
        return dto;
    }

    // 건강정보 동의가 없으면 검진 분석을 하지 않습니다.
    @Test
    void analysisRequiresConsent() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        org.mockito.Mockito.doThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.FORBIDDEN, "동의 필요")).when(consentService).requireConsent(1L);

        org.assertj.core.api.Assertions.assertThatThrownBy(controller::getLatestAnalysis)
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        org.mockito.Mockito.verifyNoInteractions(analysisService);
    }
}
