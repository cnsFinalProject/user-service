package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.FindLoginIdRequest;
import com.br.user.dto.FindLoginIdResponse;
import com.br.user.dto.PasswordResetRequest;
import com.br.user.entity.IdentityVerificationPurpose;
import com.br.user.event.UserLoggedOutEventPublisher;
import com.br.user.repository.LoginFailureRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.MemberSessionRepository.SessionSnapshot;
import com.br.user.repository.PasswordVerificationTokenRepository;
import com.br.user.repository.VerificationTokenRepository;
import com.br.user.repository.VerificationTokenRepository.VerificationTokenPayload;
import com.br.user.service.AccountRecoveryPersistenceService.ActiveLocalAccount;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * 아이디 찾기(API-USR-17) 및 비밀번호 재설정(API-USR-18) 업무 서비스 (WBS 3.2.4).
 *
 * <p>보안 및 동시성 원칙:
 * <ul>
 *   <li>API-USR-17은 입력 오류 재시도 항목이 없으므로 {@code FIND_LOGIN_ID} 토큰을 즉시 원자 소비하고,
 *       ACTIVE LOCAL 계정이 존재하면 마스킹 아이디·가입일과 5분 1회용 {@code RESET_PASSWORD} 토큰을 반환한다.</li>
 *   <li>API-USR-18은 입력 오류({@code PASSWORD_POLICY}, {@code PASSWORD_CONFIRM_MISMATCH},
 *       {@code PASSWORD_SAME_AS_BEFORE})로 1회용 토큰이 소진되지 않도록 사전 조회({@code find}) 후
 *       모든 검증이 통과한 시점에만 {@code consume}을 수행한다.</li>
 *   <li>비밀번호 변경은 회원 생애주기 분산 락({@code member:lifecycle:lock:{memberSn}})과
 *       조건부 DB 업데이트로 직렬화하고, 성공 시 Valkey 활성 세션을 강제 삭제해 기존 기기를 즉시 차단한다.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountRecoveryService {

    /** 동일 회원 생애주기 직렬화 락 TTL (API-USR-05 · 08 · 11 · 13과 공유). */
    private static final Duration MEMBER_LIFECYCLE_LOCK_TTL = Duration.ofSeconds(15);

    /** DB 커밋 후 Valkey 세션 삭제 일시 장애 대비 재시도 횟수 (최초 1회 + 재시도 1회). */
    private static final int SESSION_DELETE_MAX_ATTEMPTS = 2;

    private final VerificationTokenRepository verificationTokenRepository;
    private final PasswordVerificationTokenRepository passwordVerificationTokenRepository;
    private final AccountRecoveryPersistenceService persistenceService;
    private final MemberSessionRepository memberSessionRepository;
    private final LoginFailureRepository loginFailureRepository;
    private final UserLoggedOutEventPublisher userLoggedOutEventPublisher;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    /**
     * API-USR-17 / F-USR-04-1 아이디 찾기.
     */
    public FindLoginIdResponse findLoginId(FindLoginIdRequest request) {
        VerificationTokenPayload payload = consumeTokenOrThrow(
            request.verificationToken(),
            IdentityVerificationPurpose.FIND_LOGIN_ID
        );

        ActiveLocalAccount account = persistenceService.findActiveLocalAccount(payload.memberSn(), payload.ciHash())
            .orElseThrow(() -> new BusinessException(UserErrorCode.ACCOUNT_NOT_FOUND));

        Instant now = Instant.now(clock);
        final String passwordResetToken;
        try {
            passwordResetToken = verificationTokenRepository.issue(
                IdentityVerificationPurpose.RESET_PASSWORD,
                payload.ciHash(),
                account.memberSn(),
                now,
                IdentityVerificationTokenService.VERIFICATION_TOKEN_TTL
            );
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }

        return new FindLoginIdResponse(
            PersonalInfoMasker.maskLoginId(account.loginId()),
            account.createdAt(),
            passwordResetToken
        );
    }

    /**
     * API-USR-18 / F-USR-04-2 비밀번호 재설정.
     */
    public void resetPassword(PasswordResetRequest request) {
        // 1단계: 토큰 유효성 및 용도 사전 확인 (입력 오류 시 토큰 미소비)
        VerificationTokenPayload preview = findValidResetTokenOrThrow(request.verificationToken());

        // 2단계: 새 비밀번호 형식(8자+, 소문자·숫자·특수문자, 공백 금지, UTF-8 72바이트 이하) 및 확인값 일치 검증
        PasswordPolicyValidator.validate(request.newPassword(), request.newPasswordConfirm());

        // 3단계: 대상 회원 사전 식별
        ActiveLocalAccount initialAccount = persistenceService
            .findActiveLocalAccount(preview.memberSn(), preview.ciHash())
            .orElseThrow(() -> new BusinessException(UserErrorCode.VERIFICATION_TOKEN_INVALID));

        // 4단계: 회원 생애주기 분산 락 획득
        Long memberSn = initialAccount.memberSn();
        String lockToken = UUID.randomUUID().toString();
        acquireLifecycleLockOrThrow(memberSn, lockToken);

        Optional<SessionSnapshot> terminatedSession = Optional.empty();
        Instant now;
        try {
            // 5단계: 락 내부에서 최신 회원·자격증명 재검증
            ActiveLocalAccount account = persistenceService
                .findActiveLocalAccount(memberSn, preview.ciHash())
                .orElseThrow(() -> new BusinessException(UserErrorCode.VERIFICATION_TOKEN_INVALID));

            // 6단계: 현재 비밀번호와 동일 여부 확인 (동일하면 토큰을 유지해 재시도 허용)
            if (passwordEncoder.matches(request.newPassword(), account.passwordHash())) {
                throw new BusinessException(UserErrorCode.PASSWORD_SAME_AS_BEFORE);
            }

            // 7단계: DB 트랜잭션 밖에서 BCrypt 해시 생성
            String newPasswordHash = passwordEncoder.encode(request.newPassword());

            // 8단계: 모든 검증 통과 후 락 소유권 잔존 확인 뒤 확인 토큰 1회 원자 소비 및 바인딩 재확인
            ensureLifecycleLockHeldOrThrow(memberSn, lockToken);
            VerificationTokenPayload consumed = consumeTokenOrThrow(
                request.verificationToken(),
                IdentityVerificationPurpose.RESET_PASSWORD
            );
            if (!preview.ciHash().equals(consumed.ciHash())
                || !Objects.equals(preview.memberSn(), consumed.memberSn())
                || (consumed.memberSn() != null && !Objects.equals(memberSn, consumed.memberSn()))) {
                throw new BusinessException(UserErrorCode.VERIFICATION_TOKEN_INVALID);
            }

            // 9단계: 조건부 DB 비밀번호 해시 업데이트 (동시 변경 경합 차단)
            now = Instant.now(clock);
            boolean updated = persistenceService.updatePasswordHashIfMatches(
                account.credentialSn(),
                account.passwordHash(),
                newPasswordHash,
                now
            );
            if (!updated) {
                throw new BusinessException(CommonErrorCode.INVALID_STATE);
            }

            // 10단계: 기존 로그인 실패 카운터 초기화 및 잔여 비밀번호 확인 토큰 무효화
            clearLoginFailuresSafely(account.credentialSn());
            revokePasswordVerificationTokensSafely(memberSn);

            // 11단계: 해당 회원의 Valkey 활성 세션 전체 강제 삭제 (실패 시 1회 재시도 후 503)
            terminatedSession = deleteMemberSessionWithRetry(memberSn);

            log.info("비밀번호 재설정이 완료되었습니다. memberSn={}, sessionTerminated={}",
                memberSn, terminatedSession.isPresent());
        } finally {
            releaseMemberLifecycleLockSafely(memberSn, lockToken);
        }

        // 12단계: 기존 활성 세션이 삭제된 경우 로그아웃 이벤트 경계 호출 (락 밖)
        if (terminatedSession.isPresent()) {
            SessionSnapshot prev = terminatedSession.get();
            try {
                userLoggedOutEventPublisher.publishUserLoggedOut(memberSn, prev.sid(), prev.deviceId(), now);
            } catch (RuntimeException e) {
                log.warn("비밀번호 재설정 후 세션 종료 이벤트 발행에 실패했습니다. memberSn={}, 예외 유형={}",
                    memberSn, e.getClass().getSimpleName());
            }
        }
    }

    private VerificationTokenPayload findValidResetTokenOrThrow(String rawToken) {
        final Optional<VerificationTokenPayload> found;
        try {
            found = verificationTokenRepository.find(rawToken);
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        VerificationTokenPayload payload = found
            .orElseThrow(() -> new BusinessException(UserErrorCode.VERIFICATION_TOKEN_INVALID));
        if (payload.purpose() != IdentityVerificationPurpose.RESET_PASSWORD) {
            throw new BusinessException(UserErrorCode.VERIFICATION_TOKEN_INVALID);
        }
        return payload;
    }

    private VerificationTokenPayload consumeTokenOrThrow(
        String rawToken,
        IdentityVerificationPurpose expectedPurpose
    ) {
        final Optional<VerificationTokenPayload> consumed;
        try {
            consumed = verificationTokenRepository.consume(rawToken, expectedPurpose);
        } catch (DataAccessException e) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        return consumed.orElseThrow(() -> new BusinessException(UserErrorCode.VERIFICATION_TOKEN_INVALID));
    }

    private void acquireLifecycleLockOrThrow(Long memberSn, String lockToken) {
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

    private void ensureLifecycleLockHeldOrThrow(Long memberSn, String lockToken) {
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

    private Optional<SessionSnapshot> deleteMemberSessionWithRetry(Long memberSn) {
        DataAccessException lastError = null;
        for (int attempt = 1; attempt <= SESSION_DELETE_MAX_ATTEMPTS; attempt++) {
            try {
                return memberSessionRepository.deleteSession(memberSn);
            } catch (DataAccessException e) {
                lastError = e;
                log.warn("비밀번호 재설정 후 Valkey 세션 삭제에 실패했습니다. memberSn={}, attempt={}/{}",
                    memberSn, attempt, SESSION_DELETE_MAX_ATTEMPTS);
            }
        }
        log.error("비밀번호 재설정 후 Valkey 세션 삭제가 최종 실패했습니다. memberSn={}", memberSn, lastError);
        throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    private void clearLoginFailuresSafely(Long credentialSn) {
        try {
            loginFailureRepository.clearFailures("cred:" + credentialSn);
        } catch (DataAccessException e) {
            log.warn("비밀번호 재설정 후 로그인 실패 카운터 초기화에 실패했습니다. credentialSn={}", credentialSn, e);
        }
    }

    private void revokePasswordVerificationTokensSafely(Long memberSn) {
        try {
            passwordVerificationTokenRepository.revokeAllForMember(memberSn);
        } catch (DataAccessException e) {
            log.warn("비밀번호 재설정 후 잔여 비밀번호 확인 토큰 무효화에 실패했습니다. memberSn={}", memberSn, e);
        }
    }

    private void releaseMemberLifecycleLockSafely(Long memberSn, String lockToken) {
        try {
            memberSessionRepository.releaseMemberLifecycleLock(memberSn, lockToken);
        } catch (DataAccessException e) {
            log.warn("회원 생애주기 락 해제 중 Valkey 오류 발생 (TTL 만료로 자동 해제 예정): memberSn={}", memberSn, e);
        }
    }
}
