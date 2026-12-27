package com.salus.healthytable.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.time.LocalDateTime;

@Entity
@Table(name = "plus_subscriptions")
@Getter @Setter
public class PlusSubscription {
    public enum State { SETUP, PROCESSING, ACTIVE, CANCELLED, FAILED }

    @Id private Long userId;
    private String issueId;
    @Enumerated(EnumType.STRING)
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.VARCHAR)
    private State state;
    @Column(columnDefinition = "TEXT") private String encryptedKey;
    private LocalDateTime joinedAt;
    private LocalDateTime nextChargeAt;
    private LocalDateTime retryAt;
    private String currentOrder;
    private boolean stopRequested;
}
