package com.salus.healthytable.service;

import com.salus.healthytable.domain.CheckupWeightGoal;
import com.salus.healthytable.domain.HealthCheckup;
import com.salus.healthytable.domain.RetiredCheckupRequest;
import com.salus.healthytable.repository.CheckupWeightGoalRepository;
import com.salus.healthytable.repository.HealthCheckupRepository;
import com.salus.healthytable.repository.RetiredCheckupRequestRepository;
import com.salus.healthytable.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class CheckupHistoryService {
    private final HealthCheckupRepository records;
    private final UserRepository users;
    private final RetiredCheckupRequestRepository retired;
    private final CheckupWeightGoalRepository goals;

    public record History(List<HealthCheckup> records, Double weightGoal) {}

    @Transactional(readOnly = true)
    public History history(Long owner) {
        return new History(records.findByUserIdOrderByCheckupDateDescIdDesc(owner), goal(owner));
    }

    // 탈퇴와 같은 순서로 회원을 먼저 잠근다. 날짜 검사와 요청 번호 확인도 잠금 이후에 한다.
    private void lock(Long owner) {
        users.findByIdForUpdate(owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional
    public HealthCheckup create(HealthCheckup item, boolean preventDuplicateDate) {
        Long owner = item.getUserId();
        lock(owner);
        String key = item.getClientRequestId();
        if (key != null) {
            if (retired.existsByUserIdAndRequestId(owner, key)) {
                throw new ResponseStatusException(HttpStatus.GONE, "이미 삭제한 검진 기록이에요.");
            }
            var existing = records.findByUserIdAndClientRequestId(owner, key);
            if (existing.isPresent()) return replay(existing.get(), item);
        }
        if (preventDuplicateDate) checkDate(item);
        return records.save(item);
    }

    public static HealthCheckup replay(HealthCheckup existing, HealthCheckup requested) {
        if (!existing.hasSameMeasurements(requested)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이 저장 요청은 이미 다른 검진 값으로 처리됐어요.");
        }
        return existing;
    }

    private void checkDate(HealthCheckup item) {
        if (records.existsByUserIdAndCheckupDate(item.getUserId(), item.getCheckupDate())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "같은 검진일이 있어요. 이력에서 기존 기록을 확인해 주세요.");
        }
    }

    private HealthCheckup current(Long owner, Long id, long expected) {
        lock(owner);
        HealthCheckup item = records.findByIdAndUserId(id, owner)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "검진 기록을 찾을 수 없어요."));
        if (item.getVersion() != expected) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "다른 곳에서 변경한 기록이에요. 최신 기록을 확인해 주세요.");
        }
        return item;
    }

    @Transactional
    public HealthCheckup correct(Long id, long expected, HealthCheckup replacement) {
        HealthCheckup item = current(replacement.getUserId(), id, expected);
        if (!item.getCheckupDate().equals(replacement.getCheckupDate())) checkDate(replacement);
        item.copyMeasurements(replacement);
        records.flush();
        return item;
    }

    @Transactional
    public void delete(Long owner, Long id, long expected) {
        HealthCheckup item = current(owner, id, expected);
        if (item.getClientRequestId() != null) {
            retired.save(new RetiredCheckupRequest(owner, item.getClientRequestId()));
        }
        records.delete(item);
    }

    public boolean wasDeleted(Long owner, String key) {
        return retired.existsByUserIdAndRequestId(owner, key);
    }

    private Double goal(Long owner) {
        return goals.findById(owner).map(CheckupWeightGoal::getWeight).orElse(null);
    }

    @Transactional
    public void changeGoal(Long owner, Double expected, Double weight) {
        lock(owner);
        if (!Objects.equals(goal(owner), expected)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "다른 곳에서 목표를 변경했어요. 다시 불러와 주세요.");
        }
        if (weight == null) goals.deleteById(owner);
        else goals.save(new CheckupWeightGoal(owner, weight));
    }
}
