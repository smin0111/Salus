package com.salus.healthytable.domain;

import jakarta.persistence.*;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "retired_checkup_requests")
@NoArgsConstructor
public class RetiredCheckupRequest {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "user_id", nullable = false)
    private Long userId;
    @Column(name = "request_id", nullable = false, length = 36)
    private String requestId;

    public RetiredCheckupRequest(Long userId, String requestId) {
        this.userId = userId;
        this.requestId = requestId;
    }
}
