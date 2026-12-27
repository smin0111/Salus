package com.salus.healthytable.repository;

import com.salus.healthytable.domain.PlusSubscription;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PlusSubscriptionRepository extends JpaRepository<PlusSubscription, Long> {
    List<PlusSubscription> findTop50ByRetryAtLessThanEqualOrderByRetryAt(LocalDateTime now);
}
