package com.salus.healthytable.controller;

import com.salus.healthytable.domain.HealthProfile;
import com.salus.healthytable.dto.HealthProfileDto;
import com.salus.healthytable.repository.HealthProfileRepository;
import com.salus.healthytable.repository.UserRepository;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.ConsentService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashSet;
import java.util.List;

/**
 * 내 건강 프로필 API(/api/users/me/health-profile)입니다.
 * 알레르기, 기저질환, 식단 제한, 복용 약, 건강 목표를 조회하고 저장합니다.
 */
@RestController
@RequestMapping("/api/users/me/health-profile")
@RequiredArgsConstructor
public class HealthProfileController {

    private static final int MAX_PROFILE_ITEMS = 30;
    private static final int MAX_PROFILE_ITEM_LENGTH = 80;

    private final AuthenticatedUserProvider authenticatedUserProvider;
    private final ConsentService consentService;
    private final HealthProfileRepository healthProfileRepository;
    private final UserRepository userRepository;

    /**
     * 내 건강 프로필을 조회합니다. 아직 저장한 적이 없으면 모든 항목이 빈 목록인 응답을 반환합니다.
     */
    @GetMapping
    public HealthProfileDto getMyHealthProfile() {
        Long userId = authenticatedUserProvider.requireUserId();
        return healthProfileRepository.findByUserId(userId)
                .map(this::toDto)
                .orElseGet(this::emptyDto);
    }

    /**
     * 내 건강 프로필을 저장합니다. 기존 프로필이 있으면 덮어쓰고, 없으면 새로 만듭니다(upsert).
     */
    @PutMapping
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public HealthProfileDto saveMyHealthProfile(@RequestBody HealthProfileDto request) {
        HealthProfile profile = loadForWrite();

        profile.setAllergies(cleanList(request != null ? request.getAllergies() : null, "알레르기"));
        profile.setChronicConditions(cleanList(request != null ? request.getChronicConditions() : null, "기저질환"));
        profile.setDietaryRestrictions(cleanList(request != null ? request.getDietaryRestrictions() : null, "식단 제한"));
        profile.setMedications(cleanList(request != null ? request.getMedications() : null, "복용 약"));
        profile.setGoals(cleanList(request != null ? request.getGoals() : null, "건강 목표"));

        return toDto(healthProfileRepository.save(profile));
    }

    public record SectionUpdate(String section, List<String> previousItems, List<String> items) {}

    /** 저장 당시 수정한 항목의 값이 달라졌으면 초안을 덮어쓰지 않습니다. */
    @PatchMapping
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public HealthProfileDto updateMyHealthProfileSection(@RequestBody SectionUpdate request) {
        if (request == null || request.section() == null || request.previousItems() == null || request.items() == null) {
            throw new IllegalArgumentException("수정할 건강 정보 항목과 목록을 확인해 주세요.");
        }
        HealthProfile profile = loadForWrite();
        switch (request.section()) {
            case "allergies" -> profile.setAllergies(updatedItems(profile.getAllergies(), request, "알레르기"));
            case "chronicConditions" -> profile.setChronicConditions(updatedItems(profile.getChronicConditions(), request, "기저질환"));
            case "dietaryRestrictions" -> profile.setDietaryRestrictions(updatedItems(profile.getDietaryRestrictions(), request, "식단 제한"));
            case "medications" -> profile.setMedications(updatedItems(profile.getMedications(), request, "복용 약"));
            case "goals" -> profile.setGoals(updatedItems(profile.getGoals(), request, "건강 목표"));
            default -> throw new IllegalArgumentException("수정할 건강 정보 항목을 확인해 주세요.");
        }
        return toDto(healthProfileRepository.save(profile));
    }

    private HealthProfile loadForWrite() {
        Long userId = authenticatedUserProvider.requireUserId();
        userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "사용자를 찾을 수 없습니다."));
        consentService.requireConsent(userId);
        return healthProfileRepository.findByUserId(userId).orElseGet(() -> {
            HealthProfile created = new HealthProfile();
            created.setUserId(userId);
            return created;
        });
    }

    private List<String> updatedItems(List<String> current, SectionUpdate request, String label) {
        List<String> desired = cleanList(request.items(), label);
        List<String> stored = safeList(current);
        if (!stored.equals(desired) && !stored.equals(request.previousItems())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "다른 화면에서 " + label
                    + " 정보를 먼저 바꿨어요. 최신 정보를 확인한 뒤 다시 수정해 주세요.");
        }
        return desired;
    }

    private HealthProfileDto toDto(HealthProfile profile) {
        return new HealthProfileDto(
                safeList(profile.getAllergies()),
                safeList(profile.getChronicConditions()),
                safeList(profile.getDietaryRestrictions()),
                safeList(profile.getMedications()),
                safeList(profile.getGoals()));
    }

    private HealthProfileDto emptyDto() {
        return new HealthProfileDto(List.of(), List.of(), List.of(), List.of(), List.of());
    }

    // 빈 값 제거, 공백 정리, 중복 제거 후 항목당 80자 / 최대 30개 제한을 확인합니다.
    private List<String> cleanList(List<String> values, String label) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> cleaned = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            String normalized = value.replaceAll("\\s+", " ").trim();
            if (normalized.length() > MAX_PROFILE_ITEM_LENGTH) {
                throw new IllegalArgumentException(label + " 항목은 80자 이하로 입력해 주세요.");
            }
            cleaned.add(normalized);
            if (cleaned.size() > MAX_PROFILE_ITEMS) {
                throw new IllegalArgumentException(label + "는 30개 이하로 입력해 주세요.");
            }
        }
        return List.copyOf(cleaned);
    }

    // DB 값이 null이어도 클라이언트에는 항상 빈 배열([])을 내려 줍니다.
    private List<String> safeList(List<String> values) {
        return values == null ? List.of() : values;
    }
}
