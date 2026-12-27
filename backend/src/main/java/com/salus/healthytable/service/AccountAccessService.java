package com.salus.healthytable.service;

import com.salus.healthytable.domain.SocialProvider;
import com.salus.healthytable.repository.LinkRequestRepository;
import com.salus.healthytable.repository.RefreshTokenRepository;
import com.salus.healthytable.repository.SocialAccountRepository;
import com.salus.healthytable.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class AccountAccessService {
    private final UserRepository users;
    private final RefreshTokenRepository tokens;
    private final SocialAccountRepository social;
    private final LinkRequestRepository links;
    private final EmailAuthTxHelper email;
    private final Clock clock;

    @Transactional
    public void logoutAll(Long id, long version) {
        lockCurrent(id, version);
        invalidate(id);
    }

    // 비밀번호 실패 횟수도 커밋해야 하므로 실패 응답은 트랜잭션 밖에서 만든다.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean changePassword(Long id, long version, String current, String replacement) {
        if (!email.changePassword(id, current, replacement)) return false;
        lockCurrent(id, version);
        invalidate(id);
        return true;
    }

    // 남겨 둘 수단을 실제로 확인한 뒤에만 해제한다. 소셜 인증값은 컨트롤러가 서버 검증한 결과다.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean disconnect(Long id, long version, SocialProvider target, String password,
                              VerifiedSocialIdentity proof) {
        if (proof == null && !email.verifyPasswordForUser(id, password)) return false;
        lockCurrent(id, version);
        var methods = social.findByUserId(id);
        var selected = methods.stream().filter(m -> m.getProvider() == target).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "연결된 수단을 찾지 못했어요."));
        if (proof != null && (proof.identityConfirmedAt() == null || proof.provider() == target
                || methods.stream().noneMatch(m -> m.getProvider() == proof.provider()
                && m.getProviderUserId().equals(proof.providerUserId())))) return false;
        links.deleteByTargetUserId(id);
        social.delete(selected);
        invalidate(id);
        return true;
    }

    private void lockCurrent(Long id, long version) {
        users.findByIdForUpdate(id).filter(user -> user.getSessionVersion() == version)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "다시 로그인해 주세요."));
    }

    private void invalidate(Long id) {
        tokens.revokeAllByUserId(id, LocalDateTime.now(clock));
        users.advanceSessionVersion(id);
    }
}
