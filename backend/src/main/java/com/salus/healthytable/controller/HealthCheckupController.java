package com.salus.healthytable.controller;

import com.salus.healthytable.domain.HealthCheckup;
import com.salus.healthytable.dto.HealthCheckupAnalysisDTO;
import com.salus.healthytable.dto.HealthCheckupDTO;
import com.salus.healthytable.repository.HealthCheckupRepository;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.ConsentService;
import com.salus.healthytable.service.CheckupHistoryService;
import com.salus.healthytable.service.HealthCheckupAnalysisService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;

/**
 * 건강검진 결과 API(/api/health-checkups)입니다.
 * 검진 결과 저장, 최신 결과 조회, 최신 결과 기반 분석을 제공합니다.
 */
@RestController
@RequestMapping("/api/health-checkups")
@RequiredArgsConstructor
public class HealthCheckupController {

    // 명백히 잘못된 입력(오타 등)을 막기 위한 허용 범위입니다. 의학적 정상 범위가 아닙니다.
    private static final double MIN_HEIGHT_CM = 50.0;
    private static final double MAX_HEIGHT_CM = 250.0;
    private static final double MIN_WEIGHT_KG = 10.0;
    private static final double MAX_WEIGHT_KG = 500.0;
    private static final double MIN_BMI = 5.0;
    private static final double MAX_BMI = 100.0;

    private final HealthCheckupRepository healthCheckupRepository;
    private final HealthCheckupAnalysisService analysisService;
    private final AuthenticatedUserProvider authenticatedUserProvider;
    private final ConsentService consentService;
    private final Clock clock;
    private final CheckupHistoryService history;

    /**
     * 건강검진 결과를 저장합니다. BMI를 보내지 않으면 키와 몸무게로 계산합니다.
     */
    @PostMapping
    public ResponseEntity<HealthCheckup> saveCheckup(@RequestBody HealthCheckupDTO dto,
            @RequestHeader(value = "Idempotency-Key", required = false) String requestKey) {
        Long userId = authenticatedUserProvider.requireUserId();
        // 건강정보(민감정보) 수집 동의 없이는 저장하지 않습니다.
        consentService.requireConsent(userId);
        HealthCheckup checkup = measurements(dto, userId);
        checkup.setClientRequestId(normalizeRequestKey(requestKey));
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(history.create(checkup, dto.isPreventDuplicateDate()));
        } catch (DataIntegrityViolationException failure) {
            if (checkup.getClientRequestId() == null) throw failure;
            var winner = healthCheckupRepository.findByUserIdAndClientRequestId(userId, checkup.getClientRequestId())
                    .orElseThrow(() -> failure);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(CheckupHistoryService.replay(winner, checkup));
        }
    }

    private HealthCheckup measurements(HealthCheckupDTO dto, Long userId) {
        validateCheckup(dto);

        HealthCheckup checkup = new HealthCheckup();
        checkup.setUserId(userId);
        checkup.setCheckupDate(dto.getCheckupDate());
        checkup.setHeight(dto.getHeight());
        checkup.setWeight(dto.getWeight());
        checkup.setBmi(resolveBmi(dto));
        checkup.setSystolicBp(dto.getSystolicBp());
        checkup.setDiastolicBp(dto.getDiastolicBp());
        checkup.setFastingGlucose(dto.getFastingGlucose());
        checkup.setTotalCholesterol(dto.getTotalCholesterol());
        checkup.setHdl(dto.getHdl());
        checkup.setLdl(dto.getLdl());
        checkup.setTriglyceride(dto.getTriglyceride());
        checkup.setAst(dto.getAst());
        checkup.setAlt(dto.getAlt());

        validateDoubleRange(checkup.getBmi(), MIN_BMI, MAX_BMI, "BMI");
        if (checkup.hasSameMeasurements(emptyOn(dto.getCheckupDate()))) {
            throw new IllegalArgumentException("검진 수치를 한 개 이상 입력해 주세요.");
        }
        return checkup;
    }

    private static HealthCheckup emptyOn(LocalDate date) {
        HealthCheckup empty = new HealthCheckup();
        empty.setCheckupDate(date);
        return empty;
    }

    @GetMapping
    public ResponseEntity<CheckupHistoryService.History> getHistory() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(history.history(authenticatedUserProvider.requireUserId()));
    }

    @PutMapping("/{id}")
    public ResponseEntity<HealthCheckup> correct(@PathVariable Long id, @RequestParam long version,
                                                @RequestBody HealthCheckupDTO dto) {
        Long owner = authenticatedUserProvider.requireUserId();
        consentService.requireConsent(owner);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(history.correct(id, version, measurements(dto, owner)));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id, @RequestParam long version) {
        history.delete(authenticatedUserProvider.requireUserId(), id, version);
        return ResponseEntity.noContent().build();
    }

    public record GoalChange(Double expected, Double weight, boolean clear) {}

    @PutMapping("/weight-goal")
    public ResponseEntity<Void> changeGoal(@RequestBody GoalChange change) {
        Long owner = authenticatedUserProvider.requireUserId();
        if (change.clear() != (change.weight() == null)) {
            throw new IllegalArgumentException("목표 체중을 확인해 주세요.");
        }
        if (!change.clear()) consentService.requireConsent(owner);
        validateDoubleRange(change.weight(), MIN_WEIGHT_KG, MAX_WEIGHT_KG, "목표 체중");
        history.changeGoal(owner, change.expected(), change.weight());
        return ResponseEntity.noContent().build();
    }

    private static String normalizeRequestKey(String requestKey) {
        if (requestKey == null) {
            return null;
        }
        if (requestKey.length() == 36) {
            try {
                String canonical = UUID.fromString(requestKey).toString();
                if (canonical.equalsIgnoreCase(requestKey)) {
                    return canonical;
                }
            } catch (IllegalArgumentException ignored) {
                // 아래의 안내된 검증 오류를 반환합니다.
            }
        }
        throw new IllegalArgumentException("검진 저장 요청 번호가 올바르지 않아요.");
    }

    /**
     * 가장 최근 검진 결과를 조회합니다. 기록이 없으면 204 No Content로 응답합니다.
     */
    @GetMapping("/latest")
    public ResponseEntity<HealthCheckup> getLatestCheckup() {
        Long userId = authenticatedUserProvider.requireUserId();
        return healthCheckupRepository.findTopByUserIdOrderByCheckupDateDescIdDesc(userId)
                .map(item -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(item))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    /** 앱이 응답을 받지 못한 저장 요청을 조회합니다. 본인 요청의 저장 여부만 반환합니다. */
    @GetMapping("/submission")
    public ResponseEntity<SubmissionStatus> submissionStatus(@RequestHeader("Idempotency-Key") String requestKey) {
        Long userId = authenticatedUserProvider.requireUserId();
        String key = normalizeRequestKey(requestKey);
        boolean saved = healthCheckupRepository.existsByUserIdAndClientRequestId(userId, key);
        if (!saved && history.wasDeleted(userId, key)) {
            throw new ResponseStatusException(HttpStatus.GONE, "이미 삭제한 검진 기록이에요.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new SubmissionStatus(saved));
    }

    public record SubmissionStatus(boolean saved) {}

    /**
     * 가장 최근 검진 결과를 분석합니다. 기록이 없으면 빈 분석 결과를 반환합니다.
     */
    @GetMapping("/analysis")
    public ResponseEntity<HealthCheckupAnalysisDTO> getLatestAnalysis() {
        Long userId = authenticatedUserProvider.requireUserId();
        // 분석은 건강정보를 이용하는 기능이라 동의가 있어야 합니다(저장된 기록 조회 GET /latest는 본인 열람이라 막지 않음).
        consentService.requireConsent(userId);
        HealthCheckupAnalysisDTO analysis = healthCheckupRepository.findTopByUserIdOrderByCheckupDateDescIdDesc(userId)
                .map(checkup -> analysisService.analyzeForUser(userId, checkup))
                .orElseGet(analysisService::emptyAnalysis);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(analysis);
    }

    // BMI = 몸무게(kg) / 키(m)². 소수점 첫째 자리까지 반올림합니다.
    private Double resolveBmi(HealthCheckupDTO dto) {
        if (dto.getBmi() != null) {
            return dto.getBmi();
        }
        if (dto.getHeight() == null || dto.getWeight() == null || dto.getHeight() <= 0) {
            return null;
        }
        double heightM = dto.getHeight() / 100.0;
        return Math.round((dto.getWeight() / (heightM * heightM)) * 10.0) / 10.0;
    }

    // 검진일은 필수이며 미래 날짜일 수 없습니다. 각 수치는 입력된 경우에만 허용 범위를 확인합니다.
    private void validateCheckup(HealthCheckupDTO dto) {
        if (dto == null) {
            throw new IllegalArgumentException("건강검진 정보를 입력해 주세요.");
        }
        if (dto.getCheckupDate() == null) {
            throw new IllegalArgumentException("검진일을 입력해 주세요.");
        }
        if (dto.getCheckupDate().isAfter(LocalDate.now(clock))) {
            throw new IllegalArgumentException("검진일은 오늘 이후 날짜로 입력할 수 없습니다.");
        }

        validateDoubleRange(dto.getHeight(), MIN_HEIGHT_CM, MAX_HEIGHT_CM, "키");
        validateDoubleRange(dto.getWeight(), MIN_WEIGHT_KG, MAX_WEIGHT_KG, "몸무게");
        validateDoubleRange(dto.getBmi(), MIN_BMI, MAX_BMI, "BMI");
        validateIntegerRange(dto.getSystolicBp(), 50, 300, "수축기 혈압");
        validateIntegerRange(dto.getDiastolicBp(), 30, 200, "이완기 혈압");
        validateIntegerRange(dto.getFastingGlucose(), 20, 1000, "공복혈당");
        validateIntegerRange(dto.getTotalCholesterol(), 0, 2000, "총콜레스테롤");
        validateIntegerRange(dto.getHdl(), 0, 2000, "HDL");
        validateIntegerRange(dto.getLdl(), 0, 2000, "LDL");
        validateIntegerRange(dto.getTriglyceride(), 0, 5000, "중성지방");
        validateIntegerRange(dto.getAst(), 0, 5000, "AST");
        validateIntegerRange(dto.getAlt(), 0, 5000, "ALT");
    }

    private void validateDoubleRange(Double value, double min, double max, String fieldName) {
        if (value == null) {
            return;
        }
        if (!Double.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException(fieldName + " 값이 올바르지 않습니다.");
        }
    }

    private void validateIntegerRange(Integer value, int min, int max, String fieldName) {
        if (value == null) {
            return;
        }
        if (value < min || value > max) {
            throw new IllegalArgumentException(fieldName + " 값이 올바르지 않습니다.");
        }
    }
}
