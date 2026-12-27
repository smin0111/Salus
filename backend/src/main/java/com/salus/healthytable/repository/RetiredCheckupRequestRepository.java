package com.salus.healthytable.repository;

import com.salus.healthytable.domain.RetiredCheckupRequest;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RetiredCheckupRequestRepository extends JpaRepository<RetiredCheckupRequest, Long> {
    boolean existsByUserIdAndRequestId(Long userId, String requestId);
}
