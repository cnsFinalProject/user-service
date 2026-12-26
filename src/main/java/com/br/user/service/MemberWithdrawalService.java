package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.client.ContractClient;
import com.br.user.dto.ActiveContractsResponse;
import com.br.user.dto.PasswordVerificationPurpose;
import com.br.user.dto.WithdrawMemberRequest;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.MemberSessionRepository.SessionSnapshot;
import com.br.user.repository.PasswordVerificationTokenRepository;
import com.br.user.repository.PinApprovalTokenRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * API-USR-22 회원 탈퇴(POST /api/v1/me/withdrawal) 서비스.
 *
 * <p>실행 순서:
 * <ol>
 *   <li>기록 보관 동의({@code retentionConsent == true}) 확인 — 미동의 시 422 CONSENT_REQUIRED (토큰 미소비)</li>
 *   <li>WITHDRAW 확인 토큰 사전 확인 및 회원·현재 세션 유효성 확인</li>
 *   <li>DB 트랜잭션 밖에서 contract-service INT-CTR-01 호출 — 진행 중 계약 존재 시 409 WITHDRAWAL_BLOCKED
 *       ({@code details.openContracts}), 장애 시 503 UPSTREAM_UNAVAILABLE (토큰 미소비)</li>
 *   <li>회원 생애주기 분산 락 획득 → 회원·세션·토큰 재검증 → 토큰 1회 원자 소비</li>
 *   <li>단일 DB 트랜잭션: ACTIVE → WITHDRAWN 조건부 갱신 + WITHDRAW_RETENTION 동의 저장 + EVT-13 발행 경계</li>
 *   <li>DB 커밋 직후 Valkey 활성 세션·PIN 승인 토큰·비밀번호 확인 토큰 일괄 무효화</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemberWithdrawalService {

    private static final Duration MEMBER_LIFECYCLE_LOCK_TTL = Duration.ofSeconds(15);
    private static final int CLEANUP_MAX_ATTEMPTS = 2;

    private final ContractClient contractClient;
    private final MemberWithdrawalPersistenceService persistenceService;
    private final PasswordVerificationTokenRepository passwordVerificationTokenRepository;
    private final PinApprovalTokenRepository pinApprovalTokenRepository;
    private final MemberSessionRepository memberSessionRepository;
    private final Clock clock;

    public void withdraw(long memberSn, String rawSessionId, WithdrawMemberRequest request) {
        if (memberSn <= 0 || rawSessionId == null || rawSessionId.isBlank()) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
        String currentSid = rawSessionId.strip();

        // 1단계: 서명한 차용증과 기록 보관 동의 필수 확인 (미동의 시 토큰 미소비)
        if (!Boolean.TRUE.equals(request.retentionConsent())) {
            throw new BusinessException(
                UserErrorCode.CONSENT_REQUIRED,
                "서명한 차용증과 기록 보관에 동의해 주세요.",
                Map.of()
            );
        }

        // 2단계: WITHDRAW 확인 토큰 사전 확인 및 회원·세션 유효성 확인
        Instant now = Instant.now(clock);
        validateWithdrawTokenPreviewOrThrow(memberSn, request.verificationToken(), now);
        validateCurrentSessionOrThrow(memberSn, currentSid);
        persistenceService.validateActiveMember(memberSn);

        // 3단계: DB 트랜잭션·락 밖에서 contract-service INT-CTR-01 호출 (진행 중 계약 존재 시 409)
        ActiveContractsResponse activeContracts = contractClient.findActiveContracts(memberSn);
        if (activeContracts == null
            || activeContracts.count() == null
            || activeContracts.contracts() == null
            || activeContracts.count() < 0
            || activeContracts.count() != activeContracts.contracts().size()) {
            log.error("contract-service INT-CTR-01 비정상 응답으로 탈퇴를 차단합니다. memberSn={}", memberSn);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (activeContracts.count() > 0 || !activeContracts.contracts().isEmpty()) {
            throw new BusinessException(
                UserErrorCode.WITHDRAWAL_BLOCKED,
                Map.of("openContracts", activeContracts.contracts())
            );
        }

        // 4단계: 회원 생애주기 분산 락 획득 후 재검증 → 토큰 원자 소비 → 단일 DB 트랜잭션 탈퇴 커밋
        String lockToken = UUID.randomUUID().toString();
        acquireLifecycleLockOrThrow(memberSn, lockToken);

        try {
            validateCurrentSessionOrThrow(memberSn, currentSid);
            persistenceService.validateActiveMember(memberSn);
            ensureLifecycleLockHeldOrThrow(memberSn, lockToken);

            Instant commitNow = Instant.now(clock);
            consumeWithdrawTokenOrThrow(memberSn, request.verificationToken(), commitNow);

            persistenceService.withdrawMemberWithConsent(memberSn, commitNow);

            // 5단계: DB 커밋 후 모든 세션·PIN 승인 토큰·비밀번호 확인 토큰 무효화 (실패 시 재시도 후 503)
            cleanupValkeyStateAfterWithdrawal(memberSn);

            log.info("회원 탈퇴 및 세션·토큰 무효화가 완료되었습니다. memberSn={}", memberSn);
        } finally {
            releaseLifecycleLockSafely(memberSn, lockToken);
        }
    }

    private void validateWithdrawTokenPreviewOrThrow(long memberSn, String rawToken, Instant now) {
        final boolean valid;
        try {
            valid = passwordVerificationTokenRepository.isValid(
                memberSn, rawToken, PasswordVerificationPurpose.WITHDRAW, now
            );
        } catch (DataAccessException e) {
            log.error("탈퇴 확인 토큰 사전 조회 중 Valkey 오류: memberSn={}", memberSn, e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (!valid) {
            throw new BusinessException(UserErrorCode.VERIFICATION_TOKEN_INVALID);
        }
    }

    private void consumeWithdrawTokenOrThrow(long memberSn, String rawToken, Instant now) {
        final boolean consumed;
        try {
            consumed = passwordVerificationTokenRepository.consume(
                memberSn, rawToken, PasswordVerificationPurpose.WITHDRAW, now
            );
        } catch (DataAccessException e) {
            log.error("탈퇴 확인 토큰 소비 중 Valkey 오류: memberSn={}", memberSn, e);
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
            log.error("회원 탈퇴 세션 조회 중 Valkey 오류: memberSn={}", memberSn, e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (session.isEmpty() || !currentSid.equals(session.get().sid())) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }
    }

    private void cleanupValkeyStateAfterWithdrawal(long memberSn) {
        DataAccessException failure = null;
        failure = runWithRetry(memberSn, "세션 삭제", () -> memberSessionRepository.deleteSession(memberSn), failure);
        failure = runWithRetry(memberSn, "PIN 승인 토큰 무효화", () -> pinApprovalTokenRepository.revokeAllForMember(memberSn), failure);
        failure = runWithRetry(memberSn, "비밀번호 확인 토큰 무효화", () -> passwordVerificationTokenRepository.revokeAllForMember(memberSn), failure);
        if (failure != null) {
            log.error("회원 탈퇴 커밋 후 Valkey 정리 중 일부 작업이 최종 실패했습니다. memberSn={}", memberSn, failure);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
    }

    private DataAccessException runWithRetry(
        long memberSn,
        String actionName,
        Runnable action,
        DataAccessException previousFailure
    ) {
        DataAccessException lastError = null;
        for (int attempt = 1; attempt <= CLEANUP_MAX_ATTEMPTS; attempt++) {
            try {
                action.run();
                return previousFailure;
            } catch (DataAccessException e) {
                lastError = e;
                log.warn("회원 탈퇴 후 {} 실패: memberSn={}, attempt={}/{}",
                    actionName, memberSn, attempt, CLEANUP_MAX_ATTEMPTS);
            }
        }
        return previousFailure != null ? previousFailure : lastError;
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

    private void releaseLifecycleLockSafely(long memberSn, String lockToken) {
        try {
            memberSessionRepository.releaseMemberLifecycleLock(memberSn, lockToken);
        } catch (DataAccessException e) {
            log.warn("회원 생애주기 락 해제 중 Valkey 오류 발생: memberSn={}", memberSn, e);
        }
    }
}
