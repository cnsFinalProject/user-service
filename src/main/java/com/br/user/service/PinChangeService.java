package com.br.user.service;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.ChangePinRequest;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.PinApprovalTokenRepository;
import com.br.user.service.PinChangePersistenceService.ActivePinMember;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * API-USR-23 PIN 변경(PATCH /api/v1/me/pin) 서비스.
 *
 * <p>보안 및 동시성 원칙:
 * <ul>
 *   <li>API-USR-09(용도 CHANGE_PIN, targetId=null)로 발급받은 승인 토큰만 허용한다.</li>
 *   <li>입력 오류({@code PIN_POLICY}, {@code PIN_CONFIRM_MISMATCH}, {@code PIN_SAME_AS_BEFORE})로
 *       승인 토큰이 소진되지 않도록 사전 확인({@code isChangePinTokenValid}) 후 모든 검증을 통과한 시점에만
 *       엄격한 1회 원자 소비({@code consumeChangePinToken})를 수행한다.</li>
 *   <li>MariaDB {@code pin_hash} 조건부 업데이트 커밋 직후 {@code revokeAllForMember}로
 *       남아 있던 모든 승인 토큰을 일괄 무효화한다.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PinChangeService {

    private static final Duration MEMBER_LIFECYCLE_LOCK_TTL = Duration.ofSeconds(15);
    private static final int REVOKE_MAX_ATTEMPTS = 2;

    private final PinApprovalTokenRepository pinApprovalTokenRepository;
    private final PinChangePersistenceService persistenceService;
    private final MemberSessionRepository memberSessionRepository;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public void changePin(long memberSn, ChangePinRequest request) {
        if (memberSn <= 0) {
            throw new BusinessException(CommonErrorCode.UNAUTHENTICATED);
        }

        // 1단계: CHANGE_PIN 승인 토큰 사전 확인 (입력 오류 시 토큰 미소비)
        Instant now = Instant.now(clock);
        validateChangePinTokenPreviewOrThrow(memberSn, request.approvalToken(), now);

        // 2단계: 회원 생애주기 분산 락으로 변경 직렬화
        String lockToken = UUID.randomUUID().toString();
        acquireLifecycleLockOrThrow(memberSn, lockToken);

        try {
            // 3단계: 락 내부에서 최신 ACTIVE · 미잠금 회원 조회
            ActivePinMember member = persistenceService.loadActiveMemberForPinChange(memberSn);

            // 4단계: 새 PIN 정책(API-USR-08 동일 규칙) · 확인 일치 · 현재 PIN 동일 금지 검증
            if (!PinPolicyValidator.isValid(request.pin(), member.birthDate())) {
                throw new BusinessException(UserErrorCode.PIN_POLICY);
            }
            if (!request.pin().equals(request.pinConfirm())) {
                throw new BusinessException(UserErrorCode.PIN_CONFIRM_MISMATCH);
            }
            if (passwordEncoder.matches(request.pin(), member.pinHash())) {
                throw new BusinessException(UserErrorCode.PIN_SAME_AS_BEFORE);
            }

            // 5단계: 트랜잭션 밖에서 새 PIN BCrypt 해시 생성
            String newPinHash = passwordEncoder.encode(request.pin());

            // 6단계: 락 소유권 잔존 확인 후 CHANGE_PIN 승인 토큰 1회 엄격 소비
            ensureLifecycleLockHeldOrThrow(memberSn, lockToken);
            Instant commitNow = Instant.now(clock);
            consumeChangePinTokenOrThrow(memberSn, request.approvalToken(), commitNow);

            // 7단계: MariaDB 조건부 pin_hash 업데이트 (커밋 완료 후 세대 무효화 불변식 준수)
            boolean updated = persistenceService.updatePinHashIfMatches(
                memberSn,
                member.pinHash(),
                newPinHash,
                commitNow
            );
            if (!updated) {
                throw new BusinessException(CommonErrorCode.INVALID_STATE);
            }

            // 8단계: DB 커밋 직후 남아 있던 모든 PIN 승인 토큰 일괄 무효화 (실패 시 1회 재시도 후 503)
            revokePinApprovalsWithRetry(memberSn);

            log.info("PIN 변경 및 잔여 승인 토큰 무효화가 완료되었습니다. memberSn={}", memberSn);
        } finally {
            releaseLifecycleLockSafely(memberSn, lockToken);
        }
    }

    private void validateChangePinTokenPreviewOrThrow(long memberSn, String rawToken, Instant now) {
        final boolean valid;
        try {
            valid = pinApprovalTokenRepository.isChangePinTokenValid(memberSn, rawToken, now);
        } catch (DataAccessException e) {
            log.error("PIN 승인 토큰 사전 확인 중 Valkey 오류: memberSn={}", memberSn, e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (!valid) {
            throw new BusinessException(UserErrorCode.PIN_APPROVAL_INVALID);
        }
    }

    private void consumeChangePinTokenOrThrow(long memberSn, String rawToken, Instant now) {
        final boolean consumed;
        try {
            consumed = pinApprovalTokenRepository.consumeChangePinToken(memberSn, rawToken, now);
        } catch (DataAccessException e) {
            log.error("PIN 승인 토큰 소비 중 Valkey 오류: memberSn={}", memberSn, e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (!consumed) {
            throw new BusinessException(UserErrorCode.PIN_APPROVAL_INVALID);
        }
    }

    private void revokePinApprovalsWithRetry(long memberSn) {
        DataAccessException lastError = null;
        for (int attempt = 1; attempt <= REVOKE_MAX_ATTEMPTS; attempt++) {
            try {
                pinApprovalTokenRepository.revokeAllForMember(memberSn);
                return;
            } catch (DataAccessException e) {
                lastError = e;
                log.warn("PIN 변경 후 잔여 승인 토큰 무효화 실패: memberSn={}, attempt={}/{}",
                    memberSn, attempt, REVOKE_MAX_ATTEMPTS);
            }
        }
        log.error("PIN 변경 후 잔여 승인 토큰 무효화가 최종 실패했습니다. memberSn={}", memberSn, lastError);
        throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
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
