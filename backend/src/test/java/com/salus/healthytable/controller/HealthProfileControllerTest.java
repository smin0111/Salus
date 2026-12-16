package com.salus.healthytable.controller;

import com.salus.healthytable.domain.HealthProfile;
import com.salus.healthytable.domain.User;
import com.salus.healthytable.dto.HealthProfileDto;
import com.salus.healthytable.repository.HealthProfileRepository;
import com.salus.healthytable.repository.UserRepository;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.ConsentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link HealthProfileController} 테스트입니다.
 */
class HealthProfileControllerTest {

    private final AuthenticatedUserProvider authenticatedUserProvider = mock(AuthenticatedUserProvider.class);
    private final HealthProfileRepository healthProfileRepository = mock(HealthProfileRepository.class);
    private final ConsentService consentService = mock(ConsentService.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final HealthProfileController controller = new HealthProfileController(
            authenticatedUserProvider,
            consentService,
            healthProfileRepository,
            userRepository);

    @BeforeEach
    void allowUserLock() {
        when(userRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(new User()));
    }

    @Test
    void updatesOnlyEditedSectionAndKeepsCurrentAllergies() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        var profile = new HealthProfile();
        profile.setAllergies(List.of("우유", "땅콩"));
        profile.setMedications(List.of("등록한 약"));
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.of(profile));
        when(healthProfileRepository.save(profile)).thenReturn(profile);

        var updated = controller.updateMyHealthProfileSection(
                new HealthProfileController.SectionUpdate("medications", List.of("등록한 약"), List.of("수정한 약")));

        assertThat(updated.getAllergies()).containsExactly("우유", "땅콩");
        assertThat(updated.getMedications()).containsExactly("수정한 약");
        verify(consentService).requireConsent(1L);
    }

    @Test
    void rejectsStaleAllergyEditWithoutRevertingNewAllergy() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        var profile = new HealthProfile();
        profile.setAllergies(List.of("우유", "땅콩"));
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.of(profile));

        assertThatThrownBy(() -> controller.updateMyHealthProfileSection(
                new HealthProfileController.SectionUpdate("allergies", List.of("우유"), List.of("우유", "새우"))))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(profile.getAllergies()).containsExactly("우유", "땅콩");
        verify(healthProfileRepository, never()).save(any(HealthProfile.class));
    }

    // 저장된 프로필이 없으면 모든 항목이 빈 목록인 응답을 반환해야 합니다.
    @Test
    void returnsEmptyProfileWhenUserHasNoSavedProfile() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.empty());

        HealthProfileDto response = controller.getMyHealthProfile();

        assertThat(response.getAllergies()).isEmpty();
        assertThat(response.getChronicConditions()).isEmpty();
        assertThat(response.getDietaryRestrictions()).isEmpty();
        assertThat(response.getMedications()).isEmpty();
        assertThat(response.getGoals()).isEmpty();
    }

    // 새 프로필을 현재 사용자로 만들고, 공백/빈 값/중복을 정리해 저장해야 합니다.
    @Test
    void createsProfileForCurrentUserAndCleansValues() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.empty());
        when(healthProfileRepository.save(any(HealthProfile.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        HealthProfileDto request = new HealthProfileDto(
                List.of(" 수박 ", "", "수박", "복숭아"),
                List.of(" 고혈압  관리 "),
                List.of(""),
                List.of("  혈압약 "),
                List.of(" 체중   관리 "));

        HealthProfileDto response = controller.saveMyHealthProfile(request);

        ArgumentCaptor<HealthProfile> captor = ArgumentCaptor.forClass(HealthProfile.class);
        verify(healthProfileRepository).save(captor.capture());
        HealthProfile saved = captor.getValue();

        assertThat(saved.getUserId()).isEqualTo(1L);
        assertThat(saved.getAllergies()).containsExactly("수박", "복숭아");
        assertThat(saved.getChronicConditions()).containsExactly("고혈압 관리");
        assertThat(saved.getDietaryRestrictions()).isEmpty();
        assertThat(saved.getMedications()).containsExactly("혈압약");
        assertThat(saved.getGoals()).containsExactly("체중 관리");
        assertThat(response.getAllergies()).containsExactly("수박", "복숭아");
    }

    // 기존 프로필이 있으면 그 행을 수정해야 합니다.
    @Test
    void updatesExistingProfileForCurrentUser() {
        HealthProfile existing = new HealthProfile();
        existing.setId(7L);
        existing.setUserId(1L);
        existing.setAllergies(List.of("우유"));

        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.of(existing));
        when(healthProfileRepository.save(any(HealthProfile.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        HealthProfileDto response = controller.saveMyHealthProfile(
                new HealthProfileDto(List.of("수박"), List.of(), List.of(), List.of(), List.of()));

        assertThat(existing.getId()).isEqualTo(7L);
        assertThat(existing.getUserId()).isEqualTo(1L);
        assertThat(existing.getAllergies()).containsExactly("수박");
        assertThat(response.getAllergies()).containsExactly("수박");
    }

    // 너무 긴 항목은 저장 전에 거부해야 합니다.
    @Test
    void rejectsTooLongProfileItemBeforeSaving() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.empty());

        HealthProfileDto request = new HealthProfileDto(
                List.of("가".repeat(81)),
                List.of(),
                List.of(),
                List.of(),
                List.of());

        assertThatThrownBy(() -> controller.saveMyHealthProfile(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("알레르기 항목은 80자 이하로 입력해 주세요.");

        verify(healthProfileRepository, never()).save(any(HealthProfile.class));
    }

    // 항목 개수가 너무 많으면 저장 전에 거부해야 합니다.
    @Test
    void rejectsTooManyProfileItemsBeforeSaving() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        when(healthProfileRepository.findByUserId(1L)).thenReturn(Optional.empty());

        HealthProfileDto request = new HealthProfileDto(
                java.util.stream.IntStream.rangeClosed(1, 31)
                        .mapToObj(index -> "알레르기" + index)
                        .toList(),
                List.of(),
                List.of(),
                List.of(),
                List.of());

        assertThatThrownBy(() -> controller.saveMyHealthProfile(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("알레르기는 30개 이하로 입력해 주세요.");

        verify(healthProfileRepository, never()).save(any(HealthProfile.class));
    }

    // 건강정보 수집 동의가 없으면 저장하지 않습니다.
    @Test
    void rejectsSaveWithoutConsent() {
        when(authenticatedUserProvider.requireUserId()).thenReturn(1L);
        org.mockito.Mockito.doThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.FORBIDDEN, "동의 필요")).when(consentService).requireConsent(1L);

        assertThatThrownBy(() -> controller.saveMyHealthProfile(new HealthProfileDto()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        verify(healthProfileRepository, never()).save(any());
    }
}
