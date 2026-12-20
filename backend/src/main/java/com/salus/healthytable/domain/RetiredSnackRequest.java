package com.salus.healthytable.domain;

import jakarta.persistence.*;
import lombok.NoArgsConstructor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;

@Entity
@Table(name = "retired_snack_requests")
@NoArgsConstructor
public class RetiredSnackRequest {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "user_id", nullable = false)
    private Long userId;
    @Column(name = "request_digest", nullable = false, length = 64)
    private String requestDigest;

    public RetiredSnackRequest(Long userId, String requestDigest) {
        this.userId = userId;
        this.requestDigest = requestDigest;
    }

    public static String digest(LocalDate date, String requestId) {
        try {
            byte[] key = (date + "|" + requestId).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
