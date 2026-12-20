package com.salus.healthytable.repository;

import com.salus.healthytable.domain.RetiredSnackRequest;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RetiredSnackRequestRepository extends JpaRepository<RetiredSnackRequest, Long> {
    boolean existsByUserIdAndRequestDigest(Long userId, String requestDigest);
}
