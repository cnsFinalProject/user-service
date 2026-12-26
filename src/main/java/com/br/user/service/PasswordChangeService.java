package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.ChangePasswordRequest;
import com.br.user.dto.PasswordVerificationPurpose;
import com.br.user.repository.LoginFailureRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.MemberSessionRepository.SessionSnapshot;
import com.br.user.repository.PasswordVerificationTokenRepository;
import com.br.user.service.AccountRecoveryPersistenceService.ActiveLocalAccount;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * API-USR-21 비밀번호 변경(PUT /api/v1/me/password) 서비스.
 *
 * <p>보안 및 동시성 원칙:
 * <ul>
 *   <li>단일 기기 세션 정책에 따라 요청 {@code X-Session-Id}가 Valkey 활성 세션 {@code sid}와 일치할 때만
 *       변경을 허용하고 현재 세션은 유지한다. 불일치·미존재 요청은 401로 거절하며 정상 세션을 삭제하지 않는다.</li>
 *   <li>입력 오류({@code PASSWORD_POLICY}, {@code PASSWORD_CONFIRM_MISMATCH}, {@code PASSWORD_SAME_AS_BEFORE}) 시
 *       확인 토큰이 소진되지 않도록 사전 확인({@code isValid}) 후 모든 검증이 통과한 시점에만 원자 소비한다.</li>
 *   <li>DB 비밀번호 변경 커밋 직후 해당 회원의 미사용 비밀번호 확인 토큰을 세대 증가로 일괄 무효화한다.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PasswordChangeService {

    private static final Duration MEMBER_LIFECYCLE_LOCK_TTL = Duration.ofSeconds(15);
    private static final int REVOKE_MAX_ATTEMPTS = 2;

    private final PasswordVerificationTokenRepository passwordVerificationTokenRepository;
    private final AccountRecoveryPersistenceService persistenceService;
    private final MemberSessionRepository memberSessionRepository;
    private final LoginFailureRepository loginFailureRepository;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public void changePassword(long memberSn, String rawSessionId, ChangePasswordRequest request) {
        if (memberSn <= 0 || rawSessionId == null || rawSessionId.isBlank()) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        String currentSid = rawSessionId.strip();

        // 1단계: 새 비밀번호 정책 및 확인값 일치 검증 (입력 오류 시 토큰 미소비)
        PasswordPolicyValidator.validate(request.newPassword(), request.newPasswordConfirm());

        // 2단계: 확인 토큰 유효성 사전 확인 및 현재 세션 일치 사전 확인
        Instant now = Instant.now(clock);
        validateTokenPreviewOrThrow(memberSn, request.verificationToken(), now);
        validateCurrentSessionOrThrow(memberSn, currentSid);

        // 3단계: 회원 생애주기 분산 락 획득
        String lockToken = UUID.randomUUID().toString();
        acquireLifecycleLockOrThrow(memberSn, lockToken);

        try {
            // 4단계: 락 내부에서 세션·ACTIVE LOCAL 계정 재검증
            validateCurrentSessionOrThrow(memberSn, currentSid);
            ActiveLocalAccount account = persistenceService.findActiveLocalAccountByMemberSn(memberSn)
                .orElseThrow(() -> new BusinessException(CommonErrorCode.UNAUTHENTICATED));

            // 5단계: 기존 비밀번호와 동일 여부 확인 (동일 시 토큰 유지)
            if (passwordEncoder.matches(request.newPassword(), account.passwordHash())) {
                throw new BusinessException(UserErrorCode.PASSWORD_SAME_AS_BEFORE);
            }

            // 6단계: 트랜잭션 밖에서 BCrypt 해시 생성
            String newPasswordHash = passwordEncoder.encode(request.newPassword());

            // 7단계: 락 소유권 잔존 확인 후 확인 토큰 1회 원자 소비
            ensureLifecycleLockHeldOrThrow(memberSn, lockToken);
            Instant commitNow = Instant.now(clock);
            consumeTokenOrThrow(memberSn, request.verificationToken(), commitNow);

            // 8단계: 조건부 DB 비밀번호 해시 업데이트
            boolean updated = persistenceService.updatePasswordHashIfMatches(
                account.credentialSn(),
                account.passwordHash(),
                newPasswordHash,
                commitNow
            );
            if (!updated) {
                throw new BusinessException(CommonErrorCode.INVALID_STATE);
            }

            // 9단계: 로그인·비밀번호 확인 실패 카운터 초기화 및 잔여 비밀번호 확인 토큰 일괄 무효화
            clearFailureCountersSafely(memberSn, account.credentialSn());
            revokePasswordTokensWithRetry(memberSn);

            log.info("비밀번호 변경이 완료되었습니다. memberSn={}", memberSn);
        } finally {
            releaseLifecycleLockSafely(memberSn, lockToken);
        }
    }

    private void validateTokenPreviewOrThrow(long memberSn, String rawToken, Instant now) {
        final boolean valid;
        try {
            valid = passwordVerificationTokenRepository.isValid(
                memberSn, rawToken, PasswordVerificationPurpose.CHANGE_PASSWORD, now
            );
        } catch (DataAccessException e) {
            log.error("비밀번호 확인 토큰 사전 조회 중 Valkey 오류: memberSn={}", memberSn, e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (!valid) {
            throw new BusinessException(UserErrorCode.VERIFICATION_TOKEN_INVALID);
        }
    }

    private void consumeTokenOrThrow(long memberSn, String rawToken, Instant now) {
        final boolean consumed;
        try {
            consumed = passwordVerificationTokenRepository.consume(
                memberSn, rawToken, PasswordVerificationPurpose.CHANGE_PASSWORD, now
            );
        } catch (DataAccessException e) {
            log.error("비밀번호 확인 토큰 소비 중 Valkey 오류: memberSn={}", memberSn, e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (!consumed) {
            throw new BusinessException(UserErrorCode.VERIFICATION_TOKEN_INVALID);
        }
    }

    private void validateCurrentSessionOrThrow(long memberSn, String currentSid) {
        final Optional<SessionSnapshot> session;
        try {
            session = memberSessionRepository.findSession(memberSn);
        } catch (DataAccessException e) {
            log.error("비밀번호 변경 세션 조회 중 Valkey 오류: memberSn={}", memberSn, e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (session.isEmpty() || !currentSid.equals(session.get().sid())) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
    }

    private void acquireLifecycleLockOrThrow(long memberSn, String lockToken) {
        final boolean acquired;
        try {
            acquired = memberSessionRepository.acquireMemberLifecycleLock(
                memberSn, lockToken, MEMBER_LIFECYCLE_LOCK_TTL
            );
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (!acquired) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
    }

    private void ensureLifecycleLockHeldOrThrow(long memberSn, String lockToken) {
        final boolean held;
        try {
            held = memberSessionRepository.isMemberLifecycleLockHeldBy(memberSn, lockToken);
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (!held) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
    }

    private void revokePasswordTokensWithRetry(long memberSn) {
        DataAccessException lastError = null;
        for (int attempt = 1; attempt <= REVOKE_MAX_ATTEMPTS; attempt++) {
            try {
                passwordVerificationTokenRepository.revokeAllForMember(memberSn);
                return;
            } catch (DataAccessException e) {
                lastError = e;
                log.warn("비밀번호 변경 후 잔여 확인 토큰 무효화 실패: memberSn={}, attempt={}/{}",
                    memberSn, attempt, REVOKE_MAX_ATTEMPTS);
            }
        }
        log.error("비밀번호 변경 후 잔여 확인 토큰 무효화가 최종 실패했습니다. memberSn={}", memberSn, lastError);
        throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    private void clearFailureCountersSafely(long memberSn, Long credentialSn) {
        try {
            loginFailureRepository.clearFailures("cred:" + credentialSn);
            loginFailureRepository.clearFailures(PasswordVerificationService.failureKey(memberSn));
        } catch (DataAccessException e) {
            log.warn("비밀번호 변경 후 실패 카운터 초기화에 실패했습니다. memberSn={}", memberSn, e);
        }
    }

    private void releaseLifecycleLockSafely(long memberSn, String lockToken) {
        try {
            memberSessionRepository.releaseMemberLifecycleLock(memberSn, lockToken);
        } catch (DataAccessException e) {
            log.warn("회원 생애주기 락 해제 중 Valkey 오류 발생: memberSn={}", memberSn, e);
        }
    }
}
