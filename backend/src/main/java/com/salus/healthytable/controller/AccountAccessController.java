package com.salus.healthytable.controller;

import com.salus.healthytable.domain.SocialProvider;
import com.salus.healthytable.dto.LoginRequestDTO;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.security.JwtAuthenticationFilter;
import com.salus.healthytable.service.AccountAccessService;
import com.salus.healthytable.service.SocialCredentialVerifier;
import com.salus.healthytable.service.VerifiedSocialIdentity;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

@RestController
@RequestMapping("/api/users/me")
@RequiredArgsConstructor
public class AccountAccessController {
    private final AuthenticatedUserProvider auth;
    private final AccountAccessService access;
    private final SocialCredentialVerifier verifier;

    @PostMapping("/logout-all")
    public ResponseEntity<Void> logoutAll(HttpServletRequest http) {
        access.logoutAll(auth.requireUserId(), JwtAuthenticationFilter.sessionVersion(http));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/password")
    public ResponseEntity<Void> password(@RequestBody Map<String, String> body, HttpServletRequest http) {
        return checked(access.changePassword(auth.requireUserId(), JwtAuthenticationFilter.sessionVersion(http),
                body.get("currentPassword"), body.get("newPassword")));
    }

    public static class Proof extends LoginRequestDTO {
        public String password;
    }

    @PostMapping("/login-methods/{target}/disconnect")
    public ResponseEntity<Void> disconnect(@PathVariable SocialProvider target, @RequestBody Proof body,
                                           HttpServletRequest http) {
        Long id = auth.requireUserId();
        VerifiedSocialIdentity proof = null;
        if (body.getProvider() != null) {
            try {
                SocialProvider provider = SocialProvider.valueOf(body.getProvider());
                if (provider == target) return checked(false);
                proof = verifier.verify(provider, body, id);
                if (proof == null || proof.provider() != provider) return checked(false);
            } catch (RuntimeException e) {
                return checked(false);
            }
        }
        return checked(access.disconnect(id, JwtAuthenticationFilter.sessionVersion(http), target, body.password, proof));
    }

    private ResponseEntity<Void> checked(boolean ok) {
        if (!ok) throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "본인 확인에 실패했어요. 현재 비밀번호나 연결된 다른 로그인 수단을 확인해 주세요.");
        return ResponseEntity.noContent().build();
    }
}
