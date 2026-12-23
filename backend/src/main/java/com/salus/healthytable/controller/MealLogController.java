package com.salus.healthytable.controller;

import com.salus.healthytable.domain.MealLog;
import com.salus.healthytable.domain.User;
import com.salus.healthytable.dto.MealLogDTO;
import com.salus.healthytable.dto.MealEditRequest;
import com.salus.healthytable.dto.MealSnackDto;
import com.salus.healthytable.repository.UserRepository;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.ConsentService;
import com.salus.healthytable.service.MealLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;

/**
 * 식단 기록 API(/api/meallogs)입니다.
 */
@RestController
@RequestMapping("/api/meallogs")
@RequiredArgsConstructor
public class MealLogController {

    private final MealLogService mealLogService;
    private final UserRepository userRepository;
    private final AuthenticatedUserProvider authenticatedUserProvider;
    private final ConsentService consentService;

    // 로그인 사용자 ID로 User 엔티티를 조회합니다.
    private User getCurrentUser() {
        Long userId = authenticatedUserProvider.requireUserId();
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "사용자를 찾을 수 없습니다."));
    }

    /**
     * 내 식단 기록 전체를 조회합니다.
     */
    @GetMapping
    public ResponseEntity<List<MealLog>> getMyMealLogs() {
        User user = getCurrentUser();
        return ResponseEntity.ok(mealLogService.getMealLogs(user));
    }

    /**
     * 날짜별 식단을 저장합니다. 같은 날짜 기록이 이미 있으면 수정합니다.
     */
    @PostMapping
    public ResponseEntity<MealLog> saveMealLog(@RequestBody MealLogDTO dto) {
        // 식단 저장·분석은 건강정보를 쓰는 기능이라 필수 동의가 있어야 합니다(조회는 본인 열람이라 막지 않음, 2026-11-06 보안 점검).
        consentService.requireConsent(authenticatedUserProvider.requireUserId());
        User user = getCurrentUser();
        // @RequestBody가 프론트엔드에서 보낸 JSON을 MealLogDTO로 변환해 줍니다.
        return ResponseEntity.ok(mealLogService.saveOrUpdateMealLog(user, dto));
    }

    @PatchMapping("/meal")
    public ResponseEntity<MealLogService.EditResult> editMeal(@RequestBody MealEditRequest request) {
        consentService.requireConsent(authenticatedUserProvider.requireUserId());
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(mealLogService.editMeal(getCurrentUser(), request));
    }

    @DeleteMapping("/{date}/{slot}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMeal(@PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                           @PathVariable String slot, @RequestParam(required = false) Long dayId,
                           @RequestParam(required = false) Long version) {
        if (dayId == null && version == null) mealLogService.deleteMeal(getCurrentUser(), date, slot);
        else mealLogService.deleteMeal(getCurrentUser(), date, slot, new MealEditRequest.Day(dayId, version));
    }

    /**
     * 간식 하나를 추가합니다. 같은 requestId로 다시 보내면 한 번만 추가됩니다.
     */
    @PostMapping("/{date}/snacks")
    public ResponseEntity<MealLog> addSnack(@PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                            @RequestBody MealSnackDto.AddRequest request) {
        consentService.requireConsent(authenticatedUserProvider.requireUserId());
        return ResponseEntity.ok(mealLogService.addSnack(getCurrentUser(), date, request));
    }

    /**
     * 간식 하나의 이름을 바꿉니다. 그사이 목록이 바뀌었으면 409입니다.
     */
    @PatchMapping("/{date}/snacks/{index}")
    public ResponseEntity<MealLog> updateSnack(@PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                               @PathVariable int index,
                                               @RequestBody MealSnackDto.ChangeRequest request) {
        consentService.requireConsent(authenticatedUserProvider.requireUserId());
        return ResponseEntity.ok(mealLogService.updateSnack(getCurrentUser(), date, index, request));
    }

    /**
     * 간식 하나를 지웁니다. 확인 정보는 본문으로 받아 간식 이름이 주소에 남지 않게 합니다.
     */
    @DeleteMapping("/{date}/snacks/{index}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSnack(@PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                            @PathVariable int index,
                            @RequestBody(required = false) MealSnackDto.ChangeRequest request) {
        mealLogService.deleteSnack(getCurrentUser(), date, index, request);
    }

    /**
     * 지정한 연/월의 식단 분석 결과를 문자열로 반환합니다.
     */
    @GetMapping("/analysis/monthly")
    public ResponseEntity<String> getMonthlyAnalysis(@RequestParam int year, @RequestParam int month) {
        consentService.requireConsent(authenticatedUserProvider.requireUserId());
        User user = getCurrentUser();
        return ResponseEntity.ok(mealLogService.getMonthlyAnalysis(user, year, month));
    }
}
